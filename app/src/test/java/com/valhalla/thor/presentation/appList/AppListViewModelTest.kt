// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.appList

import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState

import com.valhalla.thor.R
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.data.privilege.DefaultPackageOperationCoordinator
import com.valhalla.thor.domain.model.AnimationIntensity
import com.valhalla.thor.domain.model.AppFilterPreferences
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.FilterType
import com.valhalla.thor.domain.model.InstalledAppsPermission
import com.valhalla.thor.domain.model.MultiAppAction
import com.valhalla.thor.domain.model.PermissionIndex
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchRejection
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchResult
import com.valhalla.thor.domain.model.PrivilegeSweepOperation
import com.valhalla.thor.domain.model.PrivilegeSweepSource
import com.valhalla.thor.domain.model.SortBy
import com.valhalla.thor.domain.model.TaskQueueKind
import com.valhalla.thor.domain.model.SortOrder
import com.valhalla.thor.domain.model.UserPreferences
import com.valhalla.thor.domain.usecase.ExportAppListUseCase
import com.valhalla.thor.domain.usecase.ExportAppUseCase
import com.valhalla.thor.domain.usecase.FreezeAppUseCase
import com.valhalla.thor.domain.usecase.GetAppDetailsUseCase
import com.valhalla.thor.domain.usecase.GetInstalledAppsUseCase
import com.valhalla.thor.domain.usecase.ManageAppUseCase
import com.valhalla.thor.presentation.FakeAppBundleBuilder
import com.valhalla.thor.presentation.FakeAppBundleFileStore
import com.valhalla.thor.presentation.FakeAppRepository
import com.valhalla.thor.presentation.FakeAppShortcutController
import com.valhalla.thor.presentation.FakeFreezerRepository
import com.valhalla.thor.presentation.FakeInstalledAppsPermissionGate
import com.valhalla.thor.presentation.FakeInstallerLabelResolver
import com.valhalla.thor.presentation.FakePermissionRepository
import com.valhalla.thor.presentation.FakePreferenceRepository
import com.valhalla.thor.presentation.FakePrivilegeStateProvider
import com.valhalla.thor.presentation.FakePrivilegeSweepController
import com.valhalla.thor.presentation.FakeStorageStatsProvider
import com.valhalla.thor.presentation.FakeSystemRepository
import com.valhalla.thor.presentation.FakeUsageAccessGate
import com.valhalla.thor.presentation.MainDispatcherRule
import com.valhalla.thor.presentation.blockedSystemApp
import com.valhalla.thor.presentation.freezer.FreezerPrompt
import com.valhalla.thor.presentation.navigation.TaskNavigationRequest
import com.valhalla.thor.presentation.navigation.TaskNavigationTargets
import com.valhalla.thor.presentation.queue.ProvisionalTaskIdentityRegistry
import com.valhalla.thor.presentation.privilegeSweepResolver
import com.valhalla.thor.presentation.userApp
import com.valhalla.thor.util.UiText
import com.valhalla.thor.util.UiTextException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/**
 * Behaviour tests for [AppListViewModel]'s **temporal** contract — the three rules from PR #278 that
 * `TransitionSettleDelayTest` cannot reach, because that suite pins the constants and these are
 * about who pays them and when.
 *
 * The rules under test:
 *
 * - a deliberate pull-to-refresh starts the package scan **immediately**; only navigation entry
 *   pays `settleDelayFor(intensity)`, and it pays exactly that;
 * - the pull-to-refresh indicator stays up for the whole `REFRESH_INDICATOR_MIN_VISIBLE` window;
 * - a refresh arriving mid-hold **extends** the indicator rather than letting the cancelled hold
 *   clear it at the original deadline — the subtlest line in that change;
 * - relaunching the scan tears the previous collector down first, so two refreshes can never leave
 *   two package scans running over each other.
 *
 * *How "the scan started" is observed:* `FakeAppRepository` hands out a `MutableStateFlow`, and its
 * `subscriptionCount` goes to 1 exactly when the view model's `combine` reaches the repository and
 * back to 0 when that collector is torn down. That is the real boundary — the point at which the
 * production flow would register its package receivers and call `pm.getInstalledPackages` — rather
 * than a flag the view model sets about itself.
 *
 * The dispatcher is **standard**, not unconfined (the rule's default): every assertion here is about
 * an intermediate state at a known instant, so work must queue on the virtual clock rather than run
 * eagerly at the call site. The same dispatcher is passed in for the view model's `default` and `io`
 * dispatchers, which puts the sort/filter pipeline behind `uiState` on the same scheduler as the
 * test body — otherwise it would run on a real thread pool and no `runCurrent()` would order it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppListViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    private lateinit var appRepository: FakeAppRepository
    private lateinit var system: FakeSystemRepository
    private lateinit var freezer: FakeFreezerRepository
    private lateinit var privilege: FakePrivilegeStateProvider
    private lateinit var fileStore: FakeAppBundleFileStore

    /**
     * Hoisted out of [viewModel] so the watchlist tests at the bottom can rig it to raise and read
     * back what it was asked to do. It was built inline while nothing needed either.
     */
    private lateinit var shortcuts: FakeAppShortcutController

    /**
     * The three fakes' calls in one ordered list, as `FreezerViewModelTest` keeps one.
     *
     * `system.calls`, `freezer.removed` and `shortcuts.disabled` each say what happened to them;
     * none of them says what happened *first*, and the membership toggle's contract is almost entirely
     * ordering — restore before the row goes, the shortcut retired before the row it belongs to. On
     * the happy path the per-fake lists are identical whichever way round those ran.
     */
    private lateinit var trace: MutableList<String>

    @Before
    fun setUp() {
        trace = mutableListOf()
        appRepository = FakeAppRepository()
        system = FakeSystemRepository(trace)
        freezer = FakeFreezerRepository(trace = trace)
        shortcuts = FakeAppShortcutController(trace = trace)
        privilege = FakePrivilegeStateProvider()
        fileStore = FakeAppBundleFileStore()
    }

    /** Live collectors on the app list — 1 while a scan is running, 0 once it has been torn down. */
    private fun scanCollectors(): Int = appRepository.apps.subscriptionCount.value

    /**
     * Builds the view model at [intensity] and keeps [AppListViewModel.uiState] hot.
     *
     * `uiState` is `stateIn(WhileSubscribed(5000))`: with no collector it stays pinned to the
     * initial `AppListUiState()` and every indicator assertion below would pass for the wrong
     * reason. Note the view model's `init` already fires `loadApps(deferForTransition = true)`, so
     * every test starts with an entry load in flight — which is exactly the state a pull-to-refresh
     * arrives in.
     */
    private fun TestScope.viewModel(
        intensity: AnimationIntensity = AnimationIntensity.MEDIUM,
        filterType: FilterType = FilterType.Source,
        permissions: FakePermissionRepository = FakePermissionRepository(),
        installedApps: FakeInstalledAppsPermissionGate = FakeInstalledAppsPermissionGate(),
        // Overridable so one test can inject a dispatcher that is *not* the main one and check that
        // a Room write reached it. Defaults to the main one, as every other test wants.
        ioDispatcher: CoroutineDispatcher = mainDispatcherRule.dispatcher,
        sweepController: FakePrivilegeSweepController = FakePrivilegeSweepController(),
        taskNavigationTargets: TaskNavigationTargets = TaskNavigationTargets(
            ProvisionalTaskIdentityRegistry()
        ),
        preferences: FakePreferenceRepository? = null,
    ): AppListViewModel {
        val prefs = preferences ?: FakePreferenceRepository(
            UserPreferences(animationIntensity = intensity, userAppFilter = AppFilterPreferences(filterType))
        )
        val manageAppUseCase = ManageAppUseCase(system, DefaultPackageOperationCoordinator())
        val exportAppUseCase = ExportAppUseCase(
            FakeAppBundleBuilder(),
            prefs,
            fileStore,
            mainDispatcherRule.dispatcher
        )
        val vm = AppListViewModel(
            getInstalledAppsUseCase = GetInstalledAppsUseCase(appRepository),
            getAppDetailsUseCase = GetAppDetailsUseCase(appRepository),
            privilege = privilege,
            manageAppUseCase = manageAppUseCase,
            freezeAppUseCase = FreezeAppUseCase(appRepository, manageAppUseCase),
            preferenceRepository = prefs,
            freezerRepository = freezer,
            appShortcuts = shortcuts,
            appRepository = appRepository,
            permissionRepository = permissions,
            storageStats = FakeStorageStatsProvider(),
            usageAccess = FakeUsageAccessGate(),
            installedAppsPermission = installedApps,
            installerLabelResolver = FakeInstallerLabelResolver(),
            exportAppListUseCase = ExportAppListUseCase(
                exportAppUseCase,
                fileStore,
                mainDispatcherRule.dispatcher
            ),
            sweepResolver = privilegeSweepResolver(
                freezerRepository = freezer,
                preferenceRepository = prefs,
            ),
            sweepController = sweepController,
            taskNavigationTargets = taskNavigationTargets,
            defaultDispatcher = mainDispatcherRule.dispatcher,
            ioDispatcher = ioDispatcher
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        return vm
    }

    @Test
    fun `suspended view combines user and system apps and stays live without changing normal filters`() = runTest {
        appRepository.apps.value = listOf(
            userApp("user.paused", isSuspended = true),
            userApp("system.paused", isSuspended = true).copy(isSystem = true),
            userApp("disabled", enabled = false),
            userApp("active"),
        )
        val prefs = FakePreferenceRepository(UserPreferences(
            userAppFilter = AppFilterPreferences(FilterType.State, "Frozen"),
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Recommended"),
        ))
        val normal = viewModel(preferences = prefs)
        normal.updateListType(AppListType.USER)
        val suspended = viewModel(preferences = prefs)
        suspended.showSuspendedApps()
        normal.loadApps()
        suspended.loadApps()
        runCurrent()
        assertEquals(setOf("user.paused", "system.paused"),
            suspended.uiState.value.displayedApps.map { it.packageName }.toSet())
        assertEquals(FilterType.State, normal.uiState.value.filterType)
        assertEquals("Frozen", normal.uiState.value.selectedFilter)
        suspended.updateFilterType(FilterType.Source)
        suspended.updateFilter("All")
        runCurrent()
        assertEquals(AppFilterPreferences(FilterType.Uad, "Recommended"),
            prefs.userPreferences.first().systemAppFilter)
        assertEquals("Frozen", prefs.userPreferences.first().userAppFilter.selectedFilter)
        appRepository.apps.value = appRepository.apps.value.map { it.copy(isSuspended = false) }
        runCurrent()
        assertTrue(suspended.uiState.value.displayedApps.isEmpty())
    }

    @Test
    fun `combined list includes both sources and UAD filters never classify user apps`() = runTest {
        appRepository.apps.value = listOf(
            userApp("user.notes").copy(bloatRecommendation = "Recommended", isUadLoaded = true),
            userApp("system.tips").copy(isSystem = true, bloatRecommendation = "Recommended", isUadLoaded = true),
            userApp("system.unknown").copy(isSystem = true, isUadLoaded = true),
            userApp("system.pending").copy(isSystem = true, isUadLoaded = false),
            userApp("system.failed").copy(isSystem = true, isUadLoadFailed = true),
        )
        val prefs = FakePreferenceRepository(UserPreferences(animationIntensity = AnimationIntensity.LOW))
        val vm = viewModel(preferences = prefs)
        runCurrent()
        assertEquals(AppListType.USER, vm.uiState.value.appListType)
        prefs.setCombinedAppListsEnabled(true)
        runCurrent()
        vm.updateListType(AppListType.ALL)
        runCurrent()
        assertEquals(AppListType.ALL, vm.uiState.value.appListType)
        assertEquals(5, vm.uiState.value.displayedApps.size)

        vm.updateFilterType(FilterType.Uad)
        runCurrent()
        vm.updateFilter("Recommended")
        runCurrent()
        assertEquals(listOf("system.tips"), vm.uiState.value.displayedApps.map { it.packageName })
        vm.updateFilter("Unknown")
        runCurrent()
        assertEquals(listOf("system.unknown"), vm.uiState.value.displayedApps.map { it.packageName })
        vm.updateFilter("All")
        runCurrent()
        assertEquals(5, vm.uiState.value.displayedApps.size)

        vm.updateSearchQuery("notes")
        runCurrent()
        assertEquals(listOf("user.notes"), vm.uiState.value.displayedApps.map { it.packageName })
        vm.updateSearchQuery("")
        vm.updateListType(AppListType.USER)
        runCurrent()
        assertEquals(FilterType.Source, vm.uiState.value.filterType)
        assertEquals(listOf("user.notes"), vm.uiState.value.displayedApps.map { it.packageName })
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(4, vm.uiState.value.displayedApps.size)
        assertTrue(vm.uiState.value.displayedApps.all { it.isSystem })
    }

    @Test
    fun `combined sources require opt in and disabling preserves independent filters`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            userAppFilter = AppFilterPreferences(FilterType.State, "Active"),
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Recommended"),
            combinedAppFilter = AppFilterPreferences(FilterType.State, "Frozen"),
        ))
        appRepository.apps.value = listOf(userApp("notes"), userApp("system").copy(isSystem = true))
        val vm = viewModel(preferences = prefs)
        runCurrent()
        assertEquals(AppListType.USER, vm.uiState.value.appListType)
        assertEquals(listOf("notes"), vm.uiState.value.displayedApps.map { it.packageName })
        vm.updateListType(AppListType.ALL)
        runCurrent()
        assertEquals(AppListType.USER, vm.uiState.value.appListType)
        prefs.setCombinedAppListsEnabled(true)
        runCurrent()
        assertEquals(AppListType.USER, vm.uiState.value.appListType)
        vm.updateListType(AppListType.ALL)
        runCurrent()
        assertEquals("Frozen", vm.uiState.value.selectedFilter)
        prefs.setCombinedAppListsEnabled(false)
        runCurrent()
        assertEquals(AppListType.USER, vm.uiState.value.appListType)
        assertEquals("Active", vm.uiState.value.selectedFilter)
        assertEquals("Frozen", prefs.userPreferences.first().combinedAppFilter.selectedFilter)
        vm.updateListType(AppListType.SYSTEM)
        prefs.setCombinedAppListsEnabled(true)
        runCurrent()
        prefs.setCombinedAppListsEnabled(false)
        runCurrent()
        assertEquals(AppListType.SYSTEM, vm.uiState.value.appListType)
        assertEquals("Recommended", vm.uiState.value.selectedFilter)
    }

    // --- Who pays the settle delay ---------------------------------------------------------

    @Test
    fun `source selections and recreated view model restore independent filter profiles`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(combinedAppListsEnabled = true))
        val vm = viewModel(preferences = prefs)
        runCurrent()
        vm.updateListType(AppListType.ALL)
        runCurrent()
        vm.updateFilterType(FilterType.State)
        runCurrent()
        vm.updateFilter("Frozen")
        // Do not drain the queued write before switching tabs.
        vm.updateListType(AppListType.SYSTEM)
        vm.updateFilterType(FilterType.Uad)
        runCurrent()
        vm.updateFilter("Recommended")
        vm.updateListType(AppListType.ALL)
        runCurrent()
        assertEquals(FilterType.State, vm.uiState.value.filterType)
        assertEquals("Frozen", vm.uiState.value.selectedFilter)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(FilterType.Uad, vm.uiState.value.filterType)
        assertEquals("Recommended", vm.uiState.value.selectedFilter)

        val recreated = viewModel(preferences = prefs)
        runCurrent()
        assertEquals(AppListType.USER, recreated.uiState.value.appListType)
        assertEquals("All", recreated.uiState.value.selectedFilter)
        recreated.updateListType(AppListType.ALL)
        runCurrent()
        assertEquals("Frozen", recreated.uiState.value.selectedFilter)
        recreated.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(FilterType.Uad, recreated.uiState.value.filterType)
        assertEquals("Recommended", recreated.uiState.value.selectedFilter)
    }

    @Test
    fun `missing installer uses a localized label and still filters by the stored key`() = runTest {
        appRepository.apps.value = listOf(
            userApp("missing").copy(installerPackageName = null),
            userApp("store").copy(installerPackageName = Installers.PLAY_STORE),
        )
        val vm = viewModel(intensity = AnimationIntensity.LOW)
        vm.showAppsFromInstaller(AppListType.USER, Installers.UNKNOWN)
        runCurrent()
        val state = vm.uiState.value
        assertEquals(UiText.StringResource(R.string.fix_store_installer_none), state.installerNameMap[Installers.UNKNOWN])
        assertEquals(listOf("missing"), state.displayedApps.map { it.packageName })
    }

    @Test
    fun `opening an installer source clears the previous search and permits a new one`() = runTest {
        appRepository.apps.value = listOf(
            userApp("alpha").copy(installerPackageName = Installers.PLAY_STORE),
            userApp("beta").copy(installerPackageName = Installers.PLAY_STORE),
            userApp("other").copy(installerPackageName = Installers.F_DROID),
        )
        val vm = viewModel(intensity = AnimationIntensity.LOW)
        vm.updateSearchQuery("other")
        runCurrent()
        assertEquals(listOf("other"), vm.uiState.value.displayedApps.map { it.packageName })

        vm.showAppsFromInstaller(AppListType.USER, Installers.PLAY_STORE)
        runCurrent()
        assertEquals("", vm.uiState.value.searchQuery)
        assertEquals(setOf("alpha", "beta"), vm.uiState.value.displayedApps.map { it.packageName }.toSet())

        vm.updateSearchQuery("beta")
        runCurrent()
        assertEquals(listOf("beta"), vm.uiState.value.displayedApps.map { it.packageName })
    }

    @Test
    fun `installer shortcut only changes its destination profile`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            userAppFilter = AppFilterPreferences(FilterType.State, "Frozen"),
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Recommended"),
        ))
        val vm = viewModel(preferences = prefs)
        vm.showAppsFromInstaller(AppListType.SYSTEM, "com.example.installer")
        vm.updateListType(AppListType.USER)
        runCurrent()
        assertEquals("Frozen", vm.uiState.value.selectedFilter)
        assertEquals(AppFilterPreferences(FilterType.Source, "com.example.installer"),
            prefs.userPreferences.first().systemAppFilter)
    }

    @Test
    fun `permission indexing follows the active profile rather than the inactive tab`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            systemAppFilter = AppFilterPreferences(FilterType.Permission),
        ))
        val permissions = FakePermissionRepository()
        appRepository.apps.value = listOf(userApp("first"))
        val vm = viewModel(preferences = prefs, permissions = permissions)
        runCurrent()
        assertEquals(0, permissions.indexBuilds)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(1, permissions.indexBuilds)
        vm.updateListType(AppListType.USER)
        runCurrent()
        appRepository.apps.value += userApp("second")
        runCurrent()
        assertEquals(1, permissions.indexBuilds)
        assertFalse(vm.uiState.value.isLoadingPermissions)
    }

    @Test
    fun `unknown UAD filter waits for enrichment and excludes failed metadata`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Unknown"),
        ))
        val cached = userApp("system.unlisted").copy(isSystem = true)
        appRepository.apps.value = listOf(cached)
        val vm = viewModel(preferences = prefs)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertTrue(vm.uiState.value.isLoadingUad)
        assertTrue(vm.uiState.value.displayedApps.isEmpty())

        appRepository.apps.value = listOf(cached.copy(isUadLoaded = true))
        runCurrent()
        assertFalse(vm.uiState.value.isLoadingUad)
        assertEquals(listOf("system.unlisted"), vm.uiState.value.displayedApps.map { it.packageName })

        appRepository.apps.value = listOf(cached.copy(isUadLoaded = true, isUadLoadFailed = true))
        runCurrent()
        assertTrue(vm.uiState.value.uadLoadFailed)
        assertFalse(vm.uiState.value.isLoadingUad)
        assertTrue(vm.uiState.value.displayedApps.isEmpty())

        vm.updateFilter("All")
        runCurrent()
        assertEquals(1, vm.uiState.value.displayedApps.size)
        vm.updateListType(AppListType.USER)
        runCurrent()
        assertFalse(vm.uiState.value.uadLoadFailed)
    }

    @Test
    fun `recommendation changes update filtered results without reselecting the chip`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Recommended"),
        ))
        val app = userApp("system.test").copy(
            isSystem = true, isUadLoaded = true, bloatRecommendation = "Recommended")
        appRepository.apps.value = listOf(app)
        val vm = viewModel(preferences = prefs)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(1, vm.uiState.value.displayedApps.size)
        appRepository.apps.value = listOf(app.copy(bloatRecommendation = "Unsafe"))
        runCurrent()
        assertTrue(vm.uiState.value.displayedApps.isEmpty())
    }

    @Test
    fun `upstream failure after cached rows terminates UAD loading without classifying Unknown`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Unknown"),
        ))
        appRepository.appFlowOverride = flow {
            emit(listOf(userApp("cached.system").copy(isSystem = true)))
            delay(1)
            throw IllegalStateException("receiver registration failed")
        }
        val vm = viewModel(preferences = prefs)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertTrue(vm.uiState.value.isLoadingUad)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(vm.uiState.value.isLoadingUad)
        assertTrue(vm.uiState.value.uadLoadFailed)
        assertTrue(vm.uiState.value.displayedApps.isEmpty())
        vm.updateFilter("All")
        runCurrent()
        assertEquals("cached.system", vm.uiState.value.displayedApps.single().packageName)
    }

    @Test
    fun `switching profile or opening suspended view cancels a running permission index`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            userAppFilter = AppFilterPreferences(FilterType.Permission),
        ))
        var cancelled = 0
        val permissions = FakePermissionRepository().apply {
            beforeIndexBuild = {
                try { awaitCancellation() } finally { cancelled++ }
            }
        }
        appRepository.apps.value = listOf(userApp("installed"))
        val vm = viewModel(preferences = prefs, permissions = permissions)
        vm.updateListType(AppListType.USER)
        runCurrent()
        assertTrue(vm.uiState.value.isLoadingPermissions)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertEquals(1, cancelled)
        assertFalse(vm.uiState.value.isLoadingPermissions)
        assertFalse(vm.uiState.value.permissionIndexFailed)
        vm.updateListType(AppListType.USER)
        runCurrent()
        assertTrue(vm.uiState.value.isLoadingPermissions)
        vm.showSuspendedApps()
        runCurrent()
        assertEquals(2, cancelled)
        assertFalse(vm.uiState.value.isLoadingPermissions)
        assertFalse(vm.uiState.value.permissionIndexFailed)
        assertEquals(FilterType.Permission, prefs.userPreferences.first().userAppFilter.filterType)
    }

    @Test
    fun `failed initial app load reports UAD unavailable even without cached rows and can recover`() = runTest {
        val prefs = FakePreferenceRepository(UserPreferences(
            animationIntensity = AnimationIntensity.LOW,
            systemAppFilter = AppFilterPreferences(FilterType.Uad, "Recommended"),
        ))
        appRepository.appFlowOverride = flow { throw IllegalStateException("package manager unavailable") }
        val vm = viewModel(preferences = prefs)
        vm.updateListType(AppListType.SYSTEM)
        runCurrent()
        assertFalse(vm.uiState.value.isLoadingUad)
        assertTrue(vm.uiState.value.uadLoadFailed)
        appRepository.appFlowOverride = null
        appRepository.apps.value = listOf(userApp("system.recovered").copy(
            isSystem = true, isUadLoaded = true, bloatRecommendation = "Recommended"))
        vm.loadApps()
        runCurrent()
        assertFalse(vm.uiState.value.isLoadingUad)
        assertFalse(vm.uiState.value.uadLoadFailed)
        assertEquals("system.recovered", vm.uiState.value.displayedApps.single().packageName)
    }

    @Test
    fun `a manual refresh starts the scan without advancing the clock`() = runTest {
        // HIGH, so the entry load in `init` is parked on the longest delay there is. If the manual
        // path paid any part of it, the scan below could not have started at t = 0.
        val vm = viewModel(AnimationIntensity.HIGH)
        runCurrent()
        assertEquals(
            "the entry load must still be waiting out its settle delay",
            0,
            scanCollectors()
        )

        vm.loadApps()
        runCurrent()

        assertEquals("a pull-to-refresh must reach the scan at once", 1, scanCollectors())
        assertEquals("no virtual time may have passed", 0L, currentTime)
    }

    @Test
    fun `screen entry at LOW starts the scan immediately`() = runTest {
        // LOW maps to Duration.ZERO, which delay() returns from without suspending, so the entry
        // load behaves like the manual one: no wait at all.
        viewModel(AnimationIntensity.LOW)
        runCurrent()

        assertEquals(1, scanCollectors())
        assertEquals(0L, currentTime)
    }

    @Test
    fun `screen entry at MEDIUM waits exactly 400ms before scanning`() = runTest {
        viewModel(AnimationIntensity.MEDIUM)
        runCurrent()
        assertEquals(0, scanCollectors())

        advanceTimeBy(399)
        runCurrent()
        assertEquals("the scan must not start early", 0, scanCollectors())

        advanceTimeBy(1)
        runCurrent()
        assertEquals("the scan must start as soon as the delay is paid", 1, scanCollectors())
    }

    @Test
    fun `screen entry at HIGH waits exactly 800ms before scanning`() = runTest {
        viewModel(AnimationIntensity.HIGH)
        runCurrent()
        assertEquals(0, scanCollectors())

        advanceTimeBy(799)
        runCurrent()
        assertEquals("the scan must not start early", 0, scanCollectors())

        advanceTimeBy(1)
        runCurrent()
        assertEquals("the scan must start as soon as the delay is paid", 1, scanCollectors())
    }

    // --- The pull-to-refresh indicator -----------------------------------------------------

    @Test
    fun `the indicator stays up for the whole minimum-visible window`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()

        vm.loadApps()
        runCurrent()
        assertTrue(
            "the flag is raised by the call, not by the timer",
            vm.uiState.value.isManualRefreshing
        )

        advanceTimeBy(599)
        runCurrent()
        assertTrue("the indicator must not blink out early", vm.uiState.value.isManualRefreshing)

        advanceTimeBy(1)
        runCurrent()
        assertFalse(
            "the indicator must clear once the window is paid",
            vm.uiState.value.isManualRefreshing
        )
    }

    @Test
    fun `a refresh mid-hold extends the indicator instead of clearing at the first deadline`() =
        runTest {
            val vm = viewModel(AnimationIntensity.LOW)
            runCurrent()

            vm.loadApps()
            runCurrent()

            advanceTimeBy(300)
            runCurrent()
            vm.loadApps() // second pull, 300 ms into the first hold
            runCurrent()

            advanceTimeBy(300)
            runCurrent()
            assertTrue(
                "the first hold's deadline is now; a cancelled hold must never lower the flag",
                vm.uiState.value.isManualRefreshing
            )

            advanceTimeBy(299)
            runCurrent()
            assertTrue("the second hold owns the window now", vm.uiState.value.isManualRefreshing)

            advanceTimeBy(1)
            runCurrent()
            assertFalse(
                "600 ms after the second pull, the indicator clears",
                vm.uiState.value.isManualRefreshing
            )
            assertEquals(900L, currentTime)
        }

    @Test
    fun `screen entry never raises the pull-to-refresh indicator`() = runTest {
        // The indicator belongs to direct manipulation. Entry has its own loader (`isLoading`), and
        // showing a pull-to-refresh spinner for a navigation the user did not pull would be a lie.
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()

        assertFalse(vm.uiState.value.isManualRefreshing)

        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(vm.uiState.value.isManualRefreshing)
    }

    // --- Teardown ---------------------------------------------------------------------------

    @Test
    fun `a second load tears the previous scan down before starting the next`() = runTest {
        // The view model half of the prompt-cancellation rule: `AppRepositoryImpl`'s per-package
        // `ensureActive()` only helps if the collector is actually cancelled, and two live
        // collectors would mean two package scans mutating the same cache at once.
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        assertEquals(1, scanCollectors())

        vm.loadApps()
        runCurrent()

        assertEquals("two live collectors means two overlapping package scans", 1, scanCollectors())
    }

    // --- The permission index ----------------------------------------------------------------

    /**
     * The chip row shows one of three sentences while the index is empty, and this is the state that
     * used to pick the wrong one: a returning user who left the filter on Permission was told "no
     * permission groups found on this device" — a claim about their *hardware* — for as long as the
     * package scan took, right beside the spinner that explained the real reason.
     */
    @Test
    fun `a persisted permission filter reads as loading until the app list arrives`() = runTest {
        val permissions = FakePermissionRepository()
        val vm = viewModel(AnimationIntensity.LOW, FilterType.Permission, permissions)
        runCurrent()

        assertTrue(
            "an empty index with no apps yet is 'not there yet', not 'not there at all'",
            vm.uiState.value.isLoadingPermissions
        )
        assertFalse(
            "nothing was attempted, so nothing failed",
            vm.uiState.value.permissionIndexFailed
        )
        assertEquals("there is nothing to index yet", 0, permissions.indexBuilds)
    }

    /**
     * The sweep costs a `getInstalledPackages(GET_PERMISSIONS)` over every app, so *when* it reruns
     * is the whole design. It follows the app set — install, uninstall, update — and nothing else;
     * a search keystroke or a sort change must not touch it, or typing into the search box would
     * rebuild the index once per character.
     */
    @Test
    fun `the index is built once per app-set change and never for a sort or a search`() = runTest {
        val permissions = FakePermissionRepository(
            Result.success(PermissionIndex(packagesByGroup = mapOf("CAMERA" to setOf("a"))))
        )
        val vm = viewModel(AnimationIntensity.LOW, FilterType.Permission, permissions)
        runCurrent()

        appRepository.apps.value = listOf(userApp("a"))
        runCurrent()
        assertEquals("the first real app load builds it", 1, permissions.indexBuilds)
        assertFalse("and the wait is over", vm.uiState.value.isLoadingPermissions)

        vm.updateSearchQuery("cam")
        vm.updateSort(SortBy.NAME)
        vm.updateSortOrder(SortOrder.DESCENDING)
        runCurrent()
        assertEquals(
            "neither the query nor the sort changes what any app declares",
            1,
            permissions.indexBuilds
        )

        // The same package, updated. The key is `packageName@lastUpdateTime` precisely so this
        // counts and a freeze or a size arriving does not.
        appRepository.apps.value = listOf(userApp("a", lastUpdateTime = 1))
        runCurrent()
        assertEquals(
            "an update can add or drop a permission, so it invalidates",
            2,
            permissions.indexBuilds
        )
    }

    /**
     * A failed sweep drops the previous index rather than keeping it: a stale index filters silently
     * and wrongly. That leaves the chip row empty, so the failure has to be *stated* — both in the
     * moment, as a toast, and afterwards in the row itself, since the toast is long gone by the time
     * the user looks down at it.
     */
    @Test
    fun `a failed index is announced and then admitted to in the chip row`() = runTest {
        val permissions = FakePermissionRepository(Result.failure(IllegalStateException("no pm")))
        val vm = viewModel(AnimationIntensity.LOW, FilterType.Permission, permissions)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()

        appRepository.apps.value = listOf(userApp("a"))
        runCurrent()

        assertEquals(
            listOf(AppListEvent.ShowMessage(UiText.StringResource(R.string.permission_filter_failed))),
            events
        )
        assertTrue(vm.uiState.value.permissionIndexFailed)
        assertFalse("a failure ends the wait too", vm.uiState.value.isLoadingPermissions)
        assertTrue("the stale index is dropped, not kept", vm.uiState.value.permissionIndex.isEmpty)
    }

    // --- Leaving the watchlist ------------------------------------------------------------------

    /**
     * Taking an app off the watchlist has to restore it. It is the asymmetric half of the toggle —
     * adding never freezes — and the reason is that this surface is the *only* one that can drop an
     * app the freezer screen then stops listing. Leave it frozen and the app is stranded: invisible
     * in the launcher, absent from the freezer, recoverable only through import-already-disabled.
     *
     * Asserted against the recorded privilege calls rather than the resulting state, because the
     * bug this pins was that no privileged call happened at all.
     */
    @Test
    fun `removing a suspended app from the watchlist unsuspends and enables it`() = runTest {
        freezer.add("a")
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        appRepository.apps.value = listOf(userApp("a", enabled = false, isSuspended = true))
        runCurrent()
        system.calls.clear()

        vm.toggleFreezerMembership("a")
        runCurrent()

        assertEquals(
            "both halves of the mixed disabled+suspended state have to be undone",
            listOf("setAppDisabled:a:false", "setAppSuspended:a:false"),
            system.calls
        )
        assertFalse("and it leaves the watchlist", freezer.contains("a"))
    }

    /**
     * The optimistic patch matters as much as the privileged call: without it the row keeps reading
     * as frozen until the next full rescan, which is exactly long enough for someone to tap it again.
     */
    @Test
    fun `the row stops reading as frozen without waiting for a rescan`() = runTest {
        freezer.add("a")
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        appRepository.apps.value = listOf(userApp("a", enabled = false, isSuspended = true))
        runCurrent()

        vm.toggleFreezerMembership("a")
        runCurrent()

        val app = vm.uiState.value.allUserApps.first { it.packageName == "a" }
        assertTrue("enabled again", app.enabled)
        assertFalse("and not suspended", app.isSuspended)
    }

    /**
     * A failed restore must not read as success, and must not half-apply. The app is still frozen at
     * this point, so a "removed from freezer" toast would be a lie — and dropping the watchlist entry
     * anyway would make it an expensive one, since the freezer screen is what offers the way back.
     * Removal is all-or-nothing: restore first, drop the row only once it worked.
     */
    @Test
    fun `watchlist removal preserves localized Dhizuku failure and membership`() = runTest {
        freezer.add("a")
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        runCurrent()
        events.clear()
        val reason = UiText.StringResource(R.string.dhizuku_unfreeze_failed)
        system.failWith("setAppDisabled:a:false", UiTextException(reason))

        vm.toggleFreezerMembership("a")
        runCurrent()

        assertEquals(listOf(AppListEvent.ShowMessage(reason)), events)
        assertTrue(freezer.contains("a"))
    }

    @Test
    fun `a failed restore is reported instead of the removal message`() = runTest {
        freezer.add("a")
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        runCurrent()
        events.clear()
        system.failWith("setAppDisabled:a:false", IllegalStateException("no privilege"))

        vm.toggleFreezerMembership("a")
        runCurrent()

        assertEquals(
            listOf(
                AppListEvent.ShowMessage(
                    UiText.StringResource(R.string.error_format, "no privilege")
                )
            ),
            events
        )
        assertTrue(
            "the watchlist entry is the only route back to a still-frozen app",
            freezer.contains("a")
        )
    }

    // --- Durable selection sweeps -------------------------------------------------------------

    @Test
    fun `confirmed freezer tracking choice is persisted without eagerly adding selected packages`() = runTest {
        val controller = FakePrivilegeSweepController()
        val vm = viewModel(AnimationIntensity.LOW, sweepController = controller)
        runCurrent()

        val action = MultiAppAction.Freeze(listOf(userApp("a"), blockedSystemApp("blocked")))
        vm.performMultiAction(action, addToFreezer = true)
        runCurrent()
        vm.performMultiAction(action, addToFreezer = false)
        runCurrent()

        assertEquals(listOf(true, false), controller.launched.map { it.addToFreezer })
        assertTrue(controller.launched.all { it.packageNames == listOf("a") })
        assertTrue(freezer.added.isEmpty())
        assertTrue(system.calls.isEmpty())
    }

    @Test
    fun `suspend and unsuspend selections have distinct durable operations without tracking`() = runTest {
        val controller = FakePrivilegeSweepController()
        val vm = viewModel(AnimationIntensity.LOW, sweepController = controller)
        runCurrent()

        vm.performMultiAction(MultiAppAction.Suspend(listOf(userApp("a"))))
        runCurrent()
        vm.performMultiAction(MultiAppAction.UnSuspend(listOf(userApp("a"))))
        runCurrent()

        assertEquals(
            listOf(PrivilegeSweepOperation.SUSPEND, PrivilegeSweepOperation.UNSUSPEND),
            controller.launched.map { it.operation },
        )
        assertTrue(controller.launched.all { it.source == PrivilegeSweepSource.APP_LIST })
        assertTrue(controller.launched.all { it.freezerMode == null && !it.addToFreezer })
        assertTrue(freezer.added.isEmpty())
        assertTrue(system.calls.isEmpty())
    }

    @Test
    fun `selection opens provisional task before accepting the exact candidate`() = runTest {
        val controller = FakePrivilegeSweepController()
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val requests = mutableListOf<TaskNavigationRequest>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) {
            targets.requests.collect(requests::add)
        }
        val vm = viewModel(
            AnimationIntensity.LOW,
            sweepController = controller,
            taskNavigationTargets = targets,
        )
        runCurrent()

        vm.performMultiAction(
            MultiAppAction.Freeze(
                listOf(userApp("z"), userApp("a"), userApp("z"))
            )
        )
        runCurrent()

        assertEquals(2, requests.size)
        val opened = requests[0] as TaskNavigationRequest.OpenProvisional
        assertEquals(TaskQueueKind.PRIVILEGE, opened.identity.queueKind)
        assertEquals(PrivilegeSweepOperation.FREEZE.name, opened.identity.operationId)
        assertEquals(listOf(opened.taskId), controller.launchedRequestIds)
        assertEquals(
            TaskNavigationRequest.Accepted(opened.taskId, opened.taskId),
            requests[1],
        )
        assertEquals(listOf("a", "z"), controller.launched.single().packageNames)
        assertEquals(PrivilegeSweepOperation.FREEZE, controller.launched.single().operation)
        assertEquals(PrivilegeSweepSource.APP_LIST, controller.launched.single().source)
        assertFalse(controller.launched.single().addToFreezer)
        assertTrue(system.calls.none { it.startsWith("setAppDisabled") })
    }

    @Test
    fun `cache clear launches sweep and reinstall forwards to shared routing`() = runTest {
        val controller = FakePrivilegeSweepController()
        val vm = viewModel(AnimationIntensity.LOW, sweepController = controller)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()

        vm.performMultiAction(MultiAppAction.ClearCache(listOf(userApp("cache"))))
        runCurrent()
        vm.performMultiAction(MultiAppAction.ReInstall(listOf(userApp("reinstall"))))
        runCurrent()

        assertEquals(
            listOf(PrivilegeSweepOperation.CLEAR_CACHE),
            controller.launched.map { it.operation },
        )
        assertEquals(listOf("cache"), controller.launched[0].packageNames)
        assertEquals(listOf(AppListEvent.RequestReinstall(listOf(userApp("reinstall")))), events)
        assertTrue(system.calls.isEmpty())
    }

    @Test
    fun `Dhizuku reinstall reaches shared routing without creating a sweep`() = runTest {
        privilege.emit(PrivilegeState(
            dhizuku = true, active = PrivilegeMode.DHIZUKU, isReady = true,
        ))
        val controller = FakePrivilegeSweepController()
        val vm = viewModel(AnimationIntensity.LOW, sweepController = controller)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()

        vm.performMultiAction(MultiAppAction.ReInstall(listOf(userApp("reinstall"))))
        runCurrent()

        assertEquals(listOf(AppListEvent.RequestReinstall(listOf(userApp("reinstall")))), events)
        assertTrue(controller.launched.isEmpty())
        assertTrue(system.calls.isEmpty())
    }

    @Test
    fun `launch rejection rejects the provisional task`() = runTest {
        val controller = FakePrivilegeSweepController().apply {
            nextLaunchResult = PrivilegeSweepLaunchResult.Rejected(
                PrivilegeSweepLaunchRejection.NotificationsRequired
            )
        }
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val requests = mutableListOf<TaskNavigationRequest>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) {
            targets.requests.collect(requests::add)
        }
        val vm = viewModel(
            AnimationIntensity.LOW,
            sweepController = controller,
            taskNavigationTargets = targets,
        )
        runCurrent()

        vm.performMultiAction(MultiAppAction.Freeze(listOf(userApp("a"))))
        runCurrent()

        assertEquals(2, requests.size)
        val opened = requests[0] as TaskNavigationRequest.OpenProvisional
        assertEquals(listOf(opened.taskId), controller.launchedRequestIds)
        assertEquals(TaskNavigationRequest.Rejected(opened.taskId), requests[1])
    }

    @Test
    fun `launch exception rejects the exact provisional task`() = runTest {
        val controller = FakePrivilegeSweepController().apply {
            launchFailure = IllegalStateException("acceptance failed")
        }
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val requests = mutableListOf<TaskNavigationRequest>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) {
            targets.requests.collect(requests::add)
        }
        val vm = viewModel(
            AnimationIntensity.LOW,
            sweepController = controller,
            taskNavigationTargets = targets,
        )
        runCurrent()

        vm.performMultiAction(MultiAppAction.Freeze(listOf(userApp("a"))))
        runCurrent()

        assertEquals(2, requests.size)
        val opened = requests[0] as TaskNavigationRequest.OpenProvisional
        assertEquals(TaskNavigationRequest.Rejected(opened.taskId), requests[1])
    }

    @Test
    fun `coalesced launch resolves to canonical task without optimistic row patching`() = runTest {
        val controller = FakePrivilegeSweepController()
        val canonicalRequestId = UUID(0L, 73L)
        controller.nextLaunchResult = PrivilegeSweepLaunchResult.Accepted(
            canonicalRequestId,
            UUID(1L, 73L),
            coalesced = true,
        )
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val requests = mutableListOf<TaskNavigationRequest>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) {
            targets.requests.collect(requests::add)
        }
        appRepository.apps.value = listOf(userApp("a", enabled = false, isSuspended = true))
        val vm = viewModel(
            AnimationIntensity.LOW,
            sweepController = controller,
            taskNavigationTargets = targets,
        )
        runCurrent()

        vm.performMultiAction(MultiAppAction.UnFreeze(listOf(userApp("a", enabled = false))))
        runCurrent()

        assertEquals(2, requests.size)
        val opened = requests[0] as TaskNavigationRequest.OpenProvisional
        assertEquals(PrivilegeSweepOperation.UNFREEZE.name, opened.identity.operationId)
        assertEquals(listOf(opened.taskId), controller.launchedRequestIds)
        assertEquals(
            TaskNavigationRequest.Accepted(opened.taskId, canonicalRequestId),
            requests[1],
        )
        val row = vm.uiState.value.allUserApps.single { it.packageName == "a" }
        assertFalse(row.enabled)
        assertTrue(row.isSuspended)
    }

    // --- GET_INSTALLED_APPS banner ---------------------------------------------------------

    @Test
    fun `a device that does not define the permission never reaches the banner state`() = runTest {
        // The Pixel case, and the one that matters most: GET_INSTALLED_APPS is a Chinese-market
        // permission, so getPermissionInfo throws on the overwhelming majority of devices Thor runs
        // on. Because shouldShowRequestPermissionRationale() also returns a hard false for a
        // permission the ROM has never defined, the textbook "denied && !rationale => send them to
        // Settings" recipe reads this exact state as *permanently denied* and nags forever. Nothing
        // downstream is allowed to see anything but Unsupported here.
        val vm = viewModel(installedApps = FakeInstalledAppsPermissionGate())
        runCurrent()

        assertEquals(
            InstalledAppsPermission.Unsupported,
            vm.uiState.value.installedAppsPermission
        )
    }

    @Test
    fun `a denied grant on a ROM that defines the permission surfaces to the UI`() = runTest {
        val vm = viewModel(
            installedApps = FakeInstalledAppsPermissionGate(InstalledAppsPermission.Denied)
        )
        runCurrent()

        assertEquals(
            InstalledAppsPermission.Denied,
            vm.uiState.value.installedAppsPermission
        )
    }

    @Test
    fun `a re-read after the permission dialog picks up the new answer`() = runTest {
        // The activity-result callback ignores the boolean the launcher hands back and re-reads the
        // device instead, because a "while in use" grant reports true and stops being true the
        // moment Thor is backgrounded. This is that re-read.
        val gate = FakeInstalledAppsPermissionGate(InstalledAppsPermission.Denied)
        val vm = viewModel(installedApps = gate)
        runCurrent()
        assertEquals(InstalledAppsPermission.Denied, vm.uiState.value.installedAppsPermission)

        gate.permission = InstalledAppsPermission.Granted
        vm.refreshInstalledAppsPermission()
        runCurrent()

        assertEquals(
            InstalledAppsPermission.Granted,
            vm.uiState.value.installedAppsPermission
        )
    }

    @Test
    fun `a superseded permission read is dropped rather than published late`() = runTest {
        // The result callback and ON_RESUME both fire within milliseconds when the user answers the
        // dialog, so two reads are genuinely in flight at once. The stale one must not win: landing
        // an older Denied after the newer Granted puts the banner back over a permission the user
        // just granted, and it would stay there until the next resume.
        //
        // What is asserted is the supersede itself — the older read is cancelled before it ever
        // reaches the package manager, so it has nothing to publish. The narrower interleaving,
        // where the older read already got its answer and is descheduled just short of the state
        // write, is what ensureActive() covers; it needs two real threads to stage and cannot be
        // provoked on a single-threaded test dispatcher, where each job runs to completion.
        val gate = FakeInstalledAppsPermissionGate(InstalledAppsPermission.Denied)
        val vm = viewModel(installedApps = gate)
        runCurrent()
        val callsAfterInit = gate.stateCalls

        // Both queued before the dispatcher runs either — the in-flight case, not a sequential one.
        vm.refreshInstalledAppsPermission()
        gate.permission = InstalledAppsPermission.Granted
        vm.refreshInstalledAppsPermission()
        runCurrent()

        assertEquals(
            "the superseded read should never have reached the package manager",
            callsAfterInit + 1,
            gate.stateCalls
        )
        assertEquals(
            InstalledAppsPermission.Granted,
            vm.uiState.value.installedAppsPermission
        )
    }

    // --- Exporting the list ---------------------------------------------------------------------

    /**
     * The export writes what is on screen, not what is installed.
     *
     * This is the whole promise of the feature and the one place it could quietly go wrong: reading
     * `allUserApps` instead of `displayedApps` would still produce a valid-looking CSV, just of the
     * wrong list — and a user who filtered to "sideloaded" before exporting would have no way to
     * tell from the file that the filter had been ignored.
     */
    @Test
    fun `the export writes the displayed list, not the whole scan`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        appRepository.apps.value = listOf(userApp("com.a"), userApp("com.b"), userApp("com.c"))
        runCurrent()
        vm.updateSearchQuery("com.b")
        runCurrent()

        vm.exportList()
        runCurrent()

        val csv = fileStore.written.values.single()
        assertEquals(
            listOf("com.b"),
            csv.trimEnd('\n').lines().drop(1).map { it.split(",")[1] }
        )
    }

    @Test
    fun `export writes the full base APK checksum and leaves an unreadable row blank`() = runTest {
        val base = java.io.File.createTempFile("thor-csv-", ".apk")
        try {
            base.writeText("abc")
            val vm = viewModel(AnimationIntensity.LOW)
            runCurrent()
            appRepository.apps.value = listOf(
                userApp("com.a").copy(sourceDir = base.path),
                userApp("com.b").copy(sourceDir = base.path + ".missing"),
            )
            runCurrent()
            vm.exportList()
            runCurrent()

            val rows = fileStore.written.values.single().trimEnd('\n').lines().drop(1)
            val digests = rows.associate { row -> row.split(',')[1] to row.substringAfterLast(',') }
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digests["com.a"])
            assertEquals("", digests["com.b"])
        } finally {
            base.delete()
        }
    }

    @Test
    fun `a successful export names where it landed`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("com.a"))
        runCurrent()
        events.clear()

        vm.exportList()
        runCurrent()

        assertEquals(
            listOf(
                AppListEvent.ShowMessage(
                    UiText.StringResource(R.string.export_saved, "Downloads/Thor"), isSuccess = true
                )
            ),
            events
        )
        assertEquals(listOf("text/csv"), fileStore.mimes)
    }

    /**
     * An empty list is not a failure, and must not be reported as one.
     *
     * The two states are reached the same way — a tap on Export — but they mean opposite things:
     * one says the filter is too narrow, the other says the write broke. Collapsing them into
     * "Couldn't save the list" sends a user looking for a storage problem that isn't there.
     */
    @Test
    fun `exporting an empty list says so instead of writing a header-only file`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("com.a"))
        runCurrent()
        vm.updateSearchQuery("nothing matches this")
        runCurrent()
        events.clear()

        vm.exportList()
        runCurrent()

        assertEquals(
            listOf(AppListEvent.ShowMessage(UiText.StringResource(R.string.export_list_empty))),
            events
        )
        assertTrue("nothing should have been written", fileStore.written.isEmpty())
    }

    @Test
    fun `a failed write is reported as a failure`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("com.a"))
        runCurrent()
        events.clear()
        fileStore.writeFailure = java.io.IOException("no space left on device")

        vm.exportList()
        runCurrent()

        assertEquals(
            listOf(AppListEvent.ShowMessage(UiText.StringResource(R.string.export_list_failed))),
            events
        )
    }

    /**
     * Share stages a copy and hands over a URI; it does **not** write to the export destination.
     *
     * A share is not a save. The user picked a messaging app, not a folder, and leaving a file in
     * Downloads on the way there is a side effect nobody asked for — and one they would only find
     * later, with no idea what put it there.
     */
    @Test
    fun `sharing hands over a uri without writing to the export folder`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        appRepository.apps.value = listOf(userApp("com.a"))
        runCurrent()
        events.clear()

        vm.shareList()
        runCurrent()

        val shared = events.single() as AppListEvent.ShareList
        assertTrue(shared.uri.startsWith("content://fake/thor-apps-"))
        assertEquals("text/csv", shared.mime)
        assertTrue("share must not write to the export folder", fileStore.targets.isEmpty())
    }

    @Test
    fun `sharing an empty list says so rather than sending a header`() = runTest {
        val vm = viewModel(AnimationIntensity.LOW)
        val events = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { events += it } }
        runCurrent()
        events.clear()

        vm.shareList()
        runCurrent()

        assertEquals(
            listOf(AppListEvent.ShowMessage(UiText.StringResource(R.string.export_list_empty))),
            events
        )
    }

    // --- The watchlist writes that used to be process death (fix/freezer-bookkeeping-crashes) ---
    //
    // Five of this view model's six watchlist calls sat in bare `viewModelScope.launch`es. Room
    // reports a full or failing disk by throwing, `FreezerRepositoryImpl` does not catch, and `:app`
    // installs no `CoroutineExceptionHandler`, so one freeze on a bad disk ended the process. Only
    // `observeFreezerMembership` was covered, by a `Flow.catch`.
    //
    // Without their guards these do not fail an assertion, they kill the test's coroutine — which is
    // the right way for a crash pin to read.

    /** Collects one-off events for the duration of the test, as the screen does. */
    private fun TestScope.freezerEvents(vm: AppListViewModel): List<AppListEvent> {
        val seen = mutableListOf<AppListEvent>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.events.collect { seen += it } }
        return seen
    }

    /**
     * The read inside `Result.onSuccess`, which is where this file's sharpest instance lived:
     * `onSuccess`'s lambda is a plain inline lambda and catches nothing, so a throw from the freezer
     * read walked straight out of it and out of the launch.
     *
     * It degrades to "not tracked" rather than aborting, and the reason is the freeze that already
     * succeeded: abandoning the block would drop the report the user is owed for it. Guessing the
     * other way would hide a frozen app off the watchlist, and `FreezerDao.insert` is
     * `OnConflictStrategy.IGNORE`, so the prompt costs a no-op at worst.
     */
    @Test
    fun `a freeze whose membership read raises still finishes and offers to track the app`() =
        runTest {
            appRepository.apps.value = listOf(userApp("a", enabled = true))
            freezer.failContainsWith("a", IllegalStateException("disk I O error"))
            val vm = viewModel()
            runCurrent()
            val seen = freezerEvents(vm)

            vm.freezeApp("a", appName = "App A", freeze = true)
            runCurrent()

            assertEquals(
                "the freeze itself went through — the read is a passenger on it",
                listOf("setAppDisabled:a:true"),
                system.calls.filter { it.startsWith("setAppDisabled") }
            )
            assertEquals(
                "and the run finishes with the prompt rather than a crash",
                listOf(AppListEvent.ShowFreezerPrompt(FreezerPrompt("a", "App A"))),
                seen
            )
        }

    /** The prompt's own confirmation, on the disk that would not take the row. */
    @Test
    fun `an add that raises is reported rather than killing the process`() = runTest {
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        freezer.failAddWith("a", IllegalStateException("disk is full"))
        val vm = viewModel()
        runCurrent()
        val seen = freezerEvents(vm)

        vm.addToFreezer("a")
        runCurrent()

        assertEquals(
            listOf(
                AppListEvent.ShowMessage(
                    UiText.StringResource(R.string.error_format, "disk is full")
                )
            ),
            seen
        )
    }

    /**
     * The delete that lands *after* the restore, which is the bookkeeping inversion this branch is
     * named for: the app really is thawed and only Thor's record of it failed.
     *
     * Reporting that as a bare "Error: …" would tell a user whose app just came back that the unfreeze
     * failed, so the guard leads with the true half. It does not stop there: the failure follows, in
     * its own message, because the row surviving is a state the user can see on the freezer screen and
     * would otherwise have no account of. Two messages rather than one is the point — the tap did two
     * things and they did not agree, and either message alone is a half-truth.
     *
     * The same pair, in the same order, as `AppInfoDetailsViewModel.addOrRemoveFromFreezer`; the two
     * surfaces are reachable from the same app row and must not describe one outcome two ways.
     */
    @Test
    fun `a delete that raises after the restore reports the unfreeze and then the failure`() =
        runTest {
            // A distinct appName, not the default null: `unfrozenLabel` is `app?.appName ?: packageName`,
            // so with the default the two branches of that elvis both produce "a" and collapsing it to
            // bare `packageName` would ship green — putting com.google.android.gm in the toast where
            // Gmail belongs.
            appRepository.apps.value = listOf(userApp("a", enabled = false, appName = "App A"))
            freezer.add("a")
            freezer.failRemoveWith("a", IllegalStateException("disk is full"))
            // LOW, so the settle delay is ZERO and the scan lands under `runCurrent` — the app has to be
            // resolvable in `_rawState` for this test to be about the patch rather than about the
            // unresolvable-package fallback.
            val vm = viewModel(AnimationIntensity.LOW)
            runCurrent()
            val seen = freezerEvents(vm)

            vm.toggleFreezerMembership("a")
            runCurrent()

            assertEquals(
                listOf(
                    AppListEvent.ShowMessage(
                        UiText.StringResource(
                            R.string.unfrozen_success,
                            "App A"
                        )
                    ),
                    AppListEvent.ShowMessage(
                        UiText.StringResource(
                            R.string.error_format,
                            "disk is full"
                        )
                    )
                ),
                seen
            )
            assertTrue("the row is still there for the next tap to retry", freezer.contains("a"))
            assertTrue(
                "and the list agrees with the toast rather than still drawing the app as frozen",
                vm.uiState.value.allUserApps.single { it.packageName == "a" }.enabled
            )
        }

    /**
     * The ordering the two steps after the restore have to keep, which no per-fake list can show.
     *
     * The shortcut is retired *before* the row goes. Both steps can throw and the question is only
     * which residue the user can act on: greying first keeps the row, so the app stays listed in the
     * freezer and the same toggle retries the pair, whereas dropping the row first and then failing to
     * grey leaves an orphaned live shortcut for an app that is no longer listed anywhere that could
     * retry the disable.
     */
    @Test
    fun `the shortcut is retired before the row it belongs to`() = runTest {
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        freezer.add("a")
        // LOW for the same reason as above: the resolved path runs `restoreApp`, the fallback runs
        // `forceUnfreeze`, and the order under test is only interesting on the one the screen takes.
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        trace.clear() // the scaffolding above is not part of the run

        vm.toggleFreezerMembership("a")
        runCurrent()

        assertEquals(listOf("a"), freezer.removed)
        assertEquals(listOf("a"), shortcuts.disabled)
        assertTrue(
            "the restore comes first — the row is the handle it would be retried from: $trace",
            trace.indexOfFirst { it.startsWith("setAppDisabled") } <
                    trace.indexOf("shortcut.disable:a")
        )
        assertTrue(
            "and the shortcut goes before the row, not after it: $trace",
            trace.indexOf("shortcut.disable:a") < trace.indexOf("freezer.remove:a")
        )
    }

    /**
     * The guard's other arm — a throw *before* the irreversible step, where `unfrozenLabel` is still
     * null and there is no success to lead with.
     *
     * The membership read is the seam and it is the first thing the body does, so nothing has been
     * asked of the app when it raises. Both halves matter. One plain error, because prefixing it with
     * `unfrozen_success` here would announce a thaw that never happened; and no privileged call at
     * all, because the read is what picks between restoring and adding — a caller that degraded it to
     * "not tracked" would answer this tap by freezing the app instead.
     */
    @Test
    fun `a membership read that raises reports plainly and touches nothing`() = runTest {
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        freezer.add("a")
        freezer.failContainsWith("a", IllegalStateException("database is locked"))
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()
        val seen = freezerEvents(vm)

        vm.toggleFreezerMembership("a")
        runCurrent()

        assertEquals(
            "no unfrozen_success in front of it — the app was never touched",
            listOf(
                AppListEvent.ShowMessage(
                    UiText.StringResource(R.string.error_format, "database is locked")
                )
            ),
            seen
        )
        // Filtered rather than `isEmpty`: the initial load leaves its privilege probes in `calls`.
        assertTrue(
            "and nothing was asked of the app, in either direction",
            system.calls.none { it.startsWith("setAppDisabled") || it.startsWith("setAppSuspended") }
        )
        // `getAllPackageNames`, not `contains`: the read under test is the one that is rigged to
        // throw, so asking it would fail the test from the assertion rather than from the code.
        assertTrue("the row is untouched", freezer.getAllPackageNames().contains("a"))
        assertTrue(freezer.removed.isEmpty())
        assertTrue(shortcuts.disabled.isEmpty())
    }

    /**
     * That the watchlist writes reach the injected `ioDispatcher` and not the main thread.
     *
     * Every other test in the suite passes `mainDispatcherRule.dispatcher` in as both dispatchers, so
     * a `launchGuarded` that dropped its `context =` argument would be invisible to all of them —
     * and the production comments at those call sites say why it would also be invisible on device:
     * Room's suspend DAO functions dispatch internally, so a write left on
     * `Dispatchers.Main.immediate` keeps working and nothing fails to say so. A distinct dispatcher
     * is the only thing that can tell the two apart.
     *
     * Sharing `testScheduler` keeps `runCurrent()` in charge of both, so this stays a statement about
     * which dispatcher the body ran on rather than about timing.
     */
    @Test
    fun `the watchlist write runs on the io dispatcher, not on main`() = runTest {
        val io = StandardTestDispatcher(testScheduler, name = "io")
        appRepository.apps.value = listOf(userApp("a", enabled = false))
        val vm = viewModel(AnimationIntensity.LOW, ioDispatcher = io)
        runCurrent()

        vm.addToFreezer("a")
        runCurrent()

        assertEquals(listOf("a"), freezer.added)
        assertEquals(
            "the insert woke up on the injected dispatcher: ${freezer.ranOn}",
            io,
            freezer.ranOn["freezer.add:a"]
        )
    }

    @Test
    fun `search query with trailing spaces still matches app name and package`() = runTest {
        appRepository.apps.value = listOf(
            userApp("com.example.thor", appName = "Thor"),
            userApp("com.example.other", appName = "Other"),
        )
        val vm = viewModel(AnimationIntensity.LOW)
        runCurrent()

        vm.updateSearchQuery("Thor ")
        runCurrent()
        assertEquals(listOf("com.example.thor"), vm.uiState.value.displayedApps.map { it.packageName })

        vm.updateSearchQuery("  example.other  ")
        runCurrent()
        assertEquals(listOf("com.example.other"), vm.uiState.value.displayedApps.map { it.packageName })
    }
}
