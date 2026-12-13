// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.valhalla.thor.BuildConfig
import com.valhalla.thor.data.manager.PrivilegeManager
import com.valhalla.thor.data.source.local.dhizuku.DhizukuHelper
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.InstalledManagerInfo
import com.valhalla.thor.domain.model.PrivilegeManagerApp
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.RootAvailabilityState
import com.valhalla.thor.domain.model.RootManagerShortcut
import com.valhalla.thor.domain.model.RootManagerShortcuts
import com.valhalla.thor.domain.model.fixStoreCandidates
import com.valhalla.thor.domain.repository.InstallerLabelResolver
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.usecase.GetInstalledAppsUseCase
import com.valhalla.thor.util.AppScanRevision
import com.valhalla.thor.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.annotation.KoinViewModel
import org.koin.core.annotation.Named
import rikka.shizuku.Shizuku

data class HomeUiState(
    val isLoading: Boolean = true,
    val selectedType: AppListType = AppListType.USER,
    // Stats
    val activeAppCount: Int = 0,
    val frozenAppCount: Int = 0,
    val suspendedAppCount: Int = 0,
    val unknownInstallerCount: Int = 0,
    val distribution: List<InstallerSlice> = emptyList(),
    // Status
    val isRootAvailable: Boolean = false,
    val rootAvailability: RootAvailabilityState = RootAvailabilityState(),
    val isShizukuAvailable: Boolean = false,
    val isShizukuBinderAlive: Boolean = false,
    val isDhizukuAvailable: Boolean = false,
    val preferredMode: PrivilegeMode? = null,
    val activePrivilegeMode: PrivilegeMode? = null,
    // False until the first privilege probe completes — lets the status icon show a
    // neutral "detecting" state instead of flashing the red "no privilege" icon on cold start.
    val isPrivilegeReady: Boolean = false,
    val installedManagers: List<InstalledManagerInfo> = emptyList(),
    val selectedRootManager: RootManagerShortcut? = null,
    val hasSelectedRootManager: Boolean = false,

    // Preferences
    val showReinstallCard: Boolean = true, // <--- Controlled by DataStore
    // GH#344: which of the two optional Home tiles the user kept. Not a capability check —
    // [activePrivilegeMode] still decides whether Extensions is eligible at all.
    val showInstallerTile: Boolean = true,
    val showExtensionsTile: Boolean = true,
    val extensionsUnlocked: Boolean = false
)

data class RootManagerPickerState(
    val isLoading: Boolean = true,
    val apps: List<RootManagerShortcut> = emptyList(),
    val loadFailed: Boolean = false
)

@KoinViewModel
class HomeViewModel(
    private val getInstalledAppsUseCase: GetInstalledAppsUseCase,
    private val privilegeManager: PrivilegeManager,
    private val preferenceRepository: PreferenceRepository, // Injected
    private val installerLabelResolver: InstallerLabelResolver,
    private val packageManager: PackageManager,
    @Named("io") private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private var dashboardJob: Job? = null

    // Raw app data + view selectors are held as StateFlows so the write from the
    // loadDashboardData collector and the read from the stats derivation share a
    // happens-before edge. The previous plain vars (lastUserApps/lastSystemApps) were
    // written on the collect coroutine and read on the onTypeChanged coroutine — different
    // threads with no synchronization — so a stale read could render zero stats. Deriving
    // the type-filtered stats reactively from these flows removes the race entirely.
    private val _rawAppData = MutableStateFlow<Pair<List<AppInfo>, List<AppInfo>>?>(null)
    private val _selectedType = MutableStateFlow(AppListType.USER)
    private val _isLoading = MutableStateFlow(true)
    private val _managerRefreshRevision = MutableStateFlow(0L)
    private val _rootManagerPicker = MutableStateFlow(RootManagerPickerState())
    val rootManagerPicker = _rootManagerPicker.asStateFlow()
    private var rootManagerPickerJob: Job? = null

    // Package discovery is a shortcut lookup, independent of the live privilege probe.
    private val preferencesWithManagers = preferencesWithManagerShortcuts(
        preferenceRepository.userPreferences,
        _managerRefreshRevision
    ) { selectedPackage ->
        ManagerShortcuts(
            installed = PrivilegeManagerApp.findInstalledManagers(packageManager),
            selected = RootManagerShortcuts.resolve(packageManager, selectedPackage)
        )
    }.flowOn(ioDispatcher)

    // Combine the reactively-derived dashboard stats with user preferences and privilege state.
    val state = combine(
        _rawAppData,
        _selectedType,
        _isLoading,
        preferencesWithManagers,
        privilegeManager.state
    ) { rawData, selectedType, isLoading, preferences, priv ->
        val (prefs, managers) = preferences
        val stats = computeStats(rawData, selectedType)
        HomeUiState(
            isLoading = isLoading,
            selectedType = selectedType,
            activeAppCount = stats.activeCount,
            frozenAppCount = stats.frozenCount,
            suspendedAppCount = stats.suspendedCount,
            unknownInstallerCount = stats.unknownCount,
            distribution = stats.distribution,
            showReinstallCard = prefs.showReinstallAllCard,
            showInstallerTile = prefs.showInstallerTile,
            showExtensionsTile = prefs.showExtensionsTile,
            preferredMode = prefs.preferredPrivilegeMode,
            isRootAvailable = priv.root,
            rootAvailability = priv.rootAvailability,
            isShizukuAvailable = priv.shizuku,
            isShizukuBinderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false),
            isDhizukuAvailable = priv.dhizuku,
            isPrivilegeReady = priv.isReady,
            installedManagers = managers.installed.filterNot {
                it.app.mode == PrivilegeMode.ROOT &&
                    it.installedPackageName == managers.selected?.packageName
            },
            selectedRootManager = managers.selected,
            hasSelectedRootManager = prefs.selectedRootManagerPackage != null,
            // Keep the existing "null = no privilege" contract for the UI. Until the
            // first probe completes (isReady == false), optimistically fall back to the
            // persisted preference so a configured user never sees a "no privilege"
            // flash on cold start (this restores the old one-shot behavior, which read
            // the preference straight from DataStore before any hardware probe).
            activePrivilegeMode = if (priv.isReady) {
                priv.active.takeIf { it != PrivilegeMode.NONE }
            } else {
                prefs.preferredPrivilegeMode?.takeUnless { it == PrivilegeMode.WANDA }
            },
            extensionsUnlocked = prefs.extensionsUnlocked
        )
    }.flowOn(ioDispatcher).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        HomeUiState()
    )

    init {
        loadDashboardData()

        viewModelScope.launch {
            privilegeManager.state
                .map { Triple(it.root, it.shizuku, it.dhizuku) to it.active }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    AppScanRevision.bump()
                    loadDashboardData()
                }
        }
    }

    fun loadDashboardData() {
        // Cancel any existing job to ensure we restart with fresh system status
        dashboardJob?.cancel()

        dashboardJob = viewModelScope.launch(ioDispatcher) {
            _isLoading.value = true
            getInstalledAppsUseCase().catch { e ->
                // getInstalledAppsUseCase() is a callbackFlow that registers package receivers
                // and reads PackageManager; it can throw (e.g. DeadObjectException). Guard the
                // collection so an upstream throw can't propagate out of the collector and crash
                // the app, and clear the loader so the dashboard doesn't spin forever.
                if (e is CancellationException) throw e // preserve structured-concurrency cancellation
                Logger.e("HomeViewModel", "loadDashboardData failed", e)
                _isLoading.value = false
            }.collect { (userApps, systemApps) ->
                // StateFlow assignment publishes with volatile semantics, so the stats
                // derivation reading _rawAppData observes this write without a data race.
                _rawAppData.value = userApps to systemApps
                _isLoading.value = false
            }
        }
    }

    /**
     * What the Privilege Check sheet's **Refresh** does — re-probe the three privilege sources,
     * then reload the dashboard.
     *
     * The dialog says "grant access in your manager app and click Refresh", so the probe is the
     * part that has to re-run; reloading the app list alone leaves the privilege state at whatever
     * the cold-start probe found. Shizuku recovered anyway, which is why this went unnoticed —
     * [PrivilegeManager] owns Shizuku's binder and permission listeners and refreshes itself from
     * them. Root and Dhizuku publish no such callback, so without this a grant made while Thor is
     * running stays invisible until the process is killed and relaunched.
     */
    fun refreshPrivileges() {
        refreshManagerShortcuts()
        privilegeManager.refresh()
    }

    fun refreshManagerShortcuts() {
        _managerRefreshRevision.update { it + 1 }
    }

    fun loadRootManagerCandidates() {
        if (rootManagerPickerJob?.isActive == true) return
        _rootManagerPicker.value = RootManagerPickerState()
        rootManagerPickerJob = viewModelScope.launch(ioDispatcher) {
            try {
                _rootManagerPicker.value = RootManagerPickerState(
                    isLoading = false,
                    apps = RootManagerShortcuts.candidates(packageManager)
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e("HomeViewModel", "Root manager shortcut lookup failed", e)
                _rootManagerPicker.value = RootManagerPickerState(
                    isLoading = false,
                    loadFailed = true
                )
            }
        }
    }

    fun selectRootManager(packageName: String?) {
        viewModelScope.launch {
            preferenceRepository.setSelectedRootManagerPackage(packageName)
        }
    }

    fun requestShizuku() {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            runCatching {
                Shizuku.requestPermission(1001)
            }
        }
    }

    /**
     * Off the main thread, because [DhizukuHelper.requestPermission] opens with `DhizukuAPI.init`
     * and `isPermissionGranted()` — both synchronous binder round-trips to another process.
     * `DhizukuSystemGateway` confines the same helper to [ioDispatcher] for exactly that reason and
     * this call site, reached straight from the Privilege Check sheet's `onClick`, was the one that
     * did not. The bind is normally already latched by `ThorApplication.onCreate`, so the usual cost
     * is a stall rather than an ANR — but "usually already bound" is not a thread policy.
     *
     * The `granted` callback arrives on whichever thread Dhizuku's listener fires on, so the
     * follow-up is posted back through [viewModelScope] rather than run inline — [refreshPrivileges]
     * reads and reassigns `dashboardJob`, and every other caller of it is on the main dispatcher.
     * It is the same three steps this used to inline; sharing them keeps the two grant paths from
     * drifting.
     */
    fun requestDhizuku(context: Context) {
        viewModelScope.launch(ioDispatcher) {
            DhizukuHelper.requestPermission(context) { granted ->
                if (granted) viewModelScope.launch { refreshPrivileges() }
            }
        }
    }

    fun openManagerApp(context: Context, packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }

    fun onTypeChanged(type: AppListType) {
        // The stats derivation (combine over _rawAppData + _selectedType) recomputes reactively;
        // no manual re-processing needed.
        _selectedType.value = type
    }

    fun onPrivilegeModeChanged(mode: PrivilegeMode) {
        // PrivilegeManager observes the preference and recomputes `active` reactively;
        // no dashboard reload needed (app stats don't depend on the privilege mode).
        viewModelScope.launch {
            preferenceRepository.setPrivilegeMode(mode)
        }
    }

    fun dismissReinstallCard() {
        viewModelScope.launch {
            preferenceRepository.setReinstallAllCardVisibility(false)
        }
    }

    /**
     * The tap easter egg reached its cap: mark it "cracked" (persisted via the extensionsUnlocked
     * flag) so it stays cracked until a new egg ships in a future update. A cracked egg no longer
     * counts — it just shakes the logo and opens the Support Developer sheet.
     */
    fun crackEasterEgg() {
        viewModelScope.launch {
            preferenceRepository.setExtensionsUnlocked(true)
        }
    }

    private data class DashboardStats(
        val activeCount: Int = 0,
        val frozenCount: Int = 0,
        val suspendedCount: Int = 0,
        val unknownCount: Int = 0,
        val distribution: List<InstallerSlice> = emptyList()
    )

    /**
     * Pure computation of the type-filtered dashboard stats. Derived reactively from
     * [_rawAppData] + [_selectedType] inside the [state] combine (runs on [ioDispatcher]).
     * Returns empty stats until the first app list has loaded.
     */
    private fun computeStats(
        rawData: Pair<List<AppInfo>, List<AppInfo>>?,
        selectedType: AppListType
    ): DashboardStats {
        if (rawData == null) return DashboardStats()
        val (userApps, systemApps) = rawData

        val filteredApps = if (selectedType == AppListType.USER) userApps else systemApps

        val activeCount = filteredApps.count { it.enabled && !it.isSuspended }
        val frozenCount = filteredApps.count { !it.enabled }
        // Suspended opens a combined list, so its count must include both sources too.
        val suspendedCount = (userApps + systemApps).count { it.isSuspended }

        // The badge on the Fix Store card counts exactly what the picker will list — same predicate,
        // one definition. It had its own copy before, which knew nothing of AOSP's package
        // installer or of Thor itself, so the count and the list disagreed on a de-Googled ROM.
        val unknownCount = if (selectedType == AppListType.USER) {
            fixStoreCandidates(userApps, BuildConfig.APPLICATION_ID).size
        } else 0

        // Bucketing and labelling both live in [installerDistribution] — a pure function taking the
        // label lookup as a parameter, so the naming rules can be unit-tested without a device.
        val distribution = installerDistribution(filteredApps, installerLabelResolver::labelFor)

        return DashboardStats(
            activeCount = activeCount,
            frozenCount = frozenCount,
            suspendedCount = suspendedCount,
            unknownCount = unknownCount,
            distribution = distribution
        )
    }
}
