// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.settings

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.valhalla.thor.R
import com.valhalla.thor.data.freezer.PrivilegeSweepTargetResolver
import com.valhalla.thor.domain.model.AnimationIntensity
import com.valhalla.thor.domain.model.AppGridDensity
import com.valhalla.thor.domain.model.BulkOp
import com.valhalla.thor.domain.model.BulkRequest
import com.valhalla.thor.domain.model.BulkScope
import com.valhalla.thor.domain.model.DefaultTab
import com.valhalla.thor.domain.model.NavigationBarPreferences
import com.valhalla.thor.domain.model.FontPreset
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.MultiAppActionId
import com.valhalla.thor.domain.model.MultiAppActionLayout
import com.valhalla.thor.domain.model.FixStoreRoute
import com.valhalla.thor.domain.model.fixStoreRoute
import com.valhalla.thor.domain.model.resolvePrivilegeMode
import com.valhalla.thor.domain.model.supportsInstallTimePermissionGrants
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchResult
import com.valhalla.thor.domain.model.PrivilegeSweepOperation
import com.valhalla.thor.domain.model.PrivilegeSweepSource
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.RootRefreshStatus
import com.valhalla.thor.domain.model.TaskQueueKind
import com.valhalla.thor.domain.model.ThemeMode
import com.valhalla.thor.domain.model.UserPreferences
import com.valhalla.thor.domain.repository.AnyFileOpenerController
import com.valhalla.thor.domain.repository.AppShortcutController
import com.valhalla.thor.domain.repository.AuthCapability
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeSweepController
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.presentation.navigation.TaskNavigationTargets
import com.valhalla.thor.presentation.queue.ProvisionalTaskIdentity
import com.valhalla.thor.presentation.security.biometricRefusalMessage
import com.valhalla.thor.util.LocaleManager
import com.valhalla.thor.util.Logger
import com.valhalla.thor.util.UiText
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.annotation.KoinViewModel
import org.koin.core.annotation.Named

@KoinViewModel
class SettingsViewModel(
    private val preferenceRepository: PreferenceRepository,
    private val privilegeState: PrivilegeStateProvider,
    private val biometricHelper: AuthCapability,
    private val localeManager: LocaleManager,
    private val sweepResolver: PrivilegeSweepTargetResolver,
    private val sweepController: PrivilegeSweepController,
    private val taskNavigationTargets: TaskNavigationTargets,
    private val appShortcuts: AppShortcutController,
    private val anyFileOpenerController: AnyFileOpenerController,
    @Named("io") private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    data class SettingsUiState(
        val prefs: UserPreferences = UserPreferences(),
        val isRootAvailable: Boolean = false,
        val rootRefreshStatus: RootRefreshStatus = RootRefreshStatus.IDLE,
        val isShizukuAvailable: Boolean = false,
        val isWandaAvailable: Boolean = false,
        val isDhizukuAvailable: Boolean = false,
        val canUseBiometric: Boolean = false,
        val hasBiometricHardware: Boolean = false,
        /**
         * Not from [prefs] — this one lives in PackageManager's component state. See
         * [AnyFileOpenerController] for why it is not mirrored into DataStore.
         */
        val anyFileOpenerEnabled: Boolean = false
    ) {
        private val activePrivilegeMode: PrivilegeMode
            get() = resolvePrivilegeMode(
                prefs.preferredPrivilegeMode,
                isRootAvailable,
                isShizukuAvailable,
                isDhizukuAvailable,
                isWandaAvailable,
            )

        val canFixStore: Boolean
            get() = fixStoreRoute(activePrivilegeMode) == FixStoreRoute.PRIVILEGED

        val canGrantPermissionsOnInstall: Boolean
            get() = supportsInstallTimePermissionGrants(activePrivilegeMode)
    }

    /**
     * One-off UI feedback (Toasts) that must fire exactly once — kept off the UiState StateFlow so it
     * isn't re-delivered on recomposition/config change. Collected in SettingsScreen via ObserveAsEvents.
     */
    // Buffered Channel (not a replay=0 SharedFlow): an event emitted before the screen's collector
    // reaches STARTED (early lifecycle / config change) is buffered and delivered on (re)subscribe
    // instead of being silently dropped.
    private val _events = Channel<UiText>(Channel.BUFFERED)
    val events: Flow<UiText> = _events.receiveAsFlow()

    /**
     * Live component state of the any-file alias, re-read rather than remembered.
     *
     * Updated after every toggle and seeded off the main thread by [refreshAnyFileOpener].
     */
    private val anyFileOpenerEnabled = MutableStateFlow(false)

    /**
     * Serialises write-then-read-back on the alias, so a fast double-tap cannot land out of order.
     *
     * Both halves suspend on binder IPC, and `viewModelScope.launch` starts a fresh coroutine per
     * tap, so two toggles genuinely overlap. Unserialised, off-then-on can apply as on-then-off:
     * the component ends up in the *earlier* tap's state, and the read-back of the later one sees a
     * value it did not write, so it fires "Android refused to change this setting" when nothing
     * refused — the exact false report the read-back exists to prevent.
     */
    private val anyFileOpenerMutex = Mutex()

    init {
        refreshAnyFileOpener()
    }

    private val _systemStatus = combine(
        preferenceRepository.userPreferences,
        anyFileOpenerEnabled,
        privilegeState.state,
    ) { prefs, anyFileOpener, status ->
        SettingsUiState(
            prefs = prefs,
            isRootAvailable = status.isReady && status.root,
            rootRefreshStatus = status.rootAvailability.refreshStatus,
            isShizukuAvailable = status.isReady && status.shizuku,
            isWandaAvailable = status.wanda,
            isDhizukuAvailable = status.isReady && status.dhizuku,
            canUseBiometric = biometricHelper.canAuthenticate(),
            hasBiometricHardware = biometricHelper.hasHardware(),
            anyFileOpenerEnabled = anyFileOpener
        )
    }

    val uiState: StateFlow<SettingsUiState> = _systemStatus
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            SettingsUiState()
        )

    /** True only if the device has enrolled biometrics or a device credential. */
    val canUseBiometric: Boolean get() = biometricHelper.canAuthenticate()

    /** True if the device has biometric hardware at all (even if not enrolled). */
    val hasBiometricHardware: Boolean get() = biometricHelper.hasHardware()

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferenceRepository.setThemeMode(mode) }
    }

    fun setFontPreset(preset: FontPreset) {
        viewModelScope.launch { preferenceRepository.setFontPreset(preset) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setDynamicColor(enabled) }
    }

    fun setAmoledMode(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setUseAmoled(enabled) }
    }

    /**
     * Arms or disarms the app lock, refusing to arm one that could never open.
     *
     * The refusal is deliberately wider than the self-heal in `SecurityViewModel`: *any* device that
     * cannot authenticate right now is refused, not only the unrecoverable API 28 case. Turning a
     * lock **on** costs nothing to refuse — the user is standing in Settings, the toast names what is
     * missing, and they can go enrol it and come back. Turning one **off** on their behalf is a
     * security downgrade, so that stays confined to the case where enrolling cannot help.
     *
     * Asks [AuthCapability] fresh rather than reading `uiState.canUseBiometric`: that snapshot is
     * recomputed only when the preferences flow emits, so a user who enrols a fingerprint and returns
     * to a still-composed Settings screen would otherwise be refused on a stale `false`.
     *
     * The message is chosen by [biometricRefusalMessage], not fixed: a refusal that tells an
     * Android 9 user to "set up a screen lock" sends them to do something their prompt cannot accept,
     * which is the same mistake `BiometricUnavailableScreen` exists to avoid making.
     *
     * A dropped write is reported here rather than through the store-wide notice, which
     * `setBiometricLock` deliberately does not raise. This is the one preference where "some
     * settings could not be saved" is not enough: the user needs to know which way their front door
     * is facing, so the message names the state the lock is *actually* in — the opposite of the one
     * they just asked for.
     */
    fun setBiometricLock(enabled: Boolean, extendToInstaller: Boolean? = null) {
        viewModelScope.launch {
            if (enabled && !biometricHelper.canAuthenticate()) {
                _events.send(
                    UiText.StringResource(
                        biometricRefusalMessage(
                            Build.VERSION.SDK_INT,
                            biometricHelper.hasHardware()
                        )
                    )
                )
                return@launch
            }
            if (!preferenceRepository.setBiometricLock(enabled, extendToInstaller)) {
                _events.send(
                    UiText.StringResource(
                        if (enabled) R.string.biometric_lock_not_saved_still_off
                        else R.string.biometric_lock_not_saved_still_on
                    )
                )
            }
        }
    }

    fun setInstallerAppLock(enabled: Boolean) {
        viewModelScope.launch {
            if (!preferenceRepository.setInstallerAppLock(enabled)) {
                _events.send(UiText.StringResource(R.string.installer_lock_not_saved))
            }
        }
    }

    fun setPrivilegeMode(mode: PrivilegeMode?) {
        viewModelScope.launch { preferenceRepository.setPrivilegeMode(mode) }
    }

    fun setShowAppFingerprints(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setShowAppFingerprints(enabled) }
    }

    /** Saves the combined-list opt-in asynchronously through the preference repository. */
    fun setCombinedAppListsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setCombinedAppListsEnabled(enabled) }
    }

    fun setDefaultTab(tab: DefaultTab) {
        viewModelScope.launch { preferenceRepository.setDefaultTab(tab) }
    }

    /** Reports the style write result so the editor can retain a failed draft for retry. */
    suspend fun applyNavigationBarPreferences(preferences: NavigationBarPreferences): Boolean =
        preferenceRepository.setNavigationBarPreferences(preferences)

    fun setReinstallAllCardVisibility(visible: Boolean) {
        viewModelScope.launch { preferenceRepository.setReinstallAllCardVisibility(visible) }
    }

    fun setInstallerTileVisibility(visible: Boolean) {
        viewModelScope.launch { preferenceRepository.setInstallerTileVisibility(visible) }
    }

    fun setExtensionsTileVisibility(visible: Boolean) {
        viewModelScope.launch { preferenceRepository.setExtensionsTileVisibility(visible) }
    }

    fun setPreferredInstallerPackage(packageName: String?) {
        viewModelScope.launch { preferenceRepository.setPreferredInstallerPackage(packageName) }
    }

    fun setAutoReinstallEnabled(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setAutoReinstallEnabled(enabled) }
    }

    fun setAutoReinstallInstallerPackage(packageName: String?) {
        viewModelScope.launch { preferenceRepository.setAutoReinstallInstallerPackage(packageName) }
    }

    fun setGrantAllPermissionsOnInstall(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setGrantAllPermissionsOnInstall(enabled) }
    }

    fun setAllowLegacyApkInstall(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setAllowLegacyApkInstall(enabled) }
    }

    /**
     * Applying the locale is conditional on the write, because these two steps disagree about how
     * long they last: `applyLocale` changes the running process now, the preference is what brings
     * the choice back next launch. Applying after a dropped write hands the user an app that
     * speaks the new language until they close it and then quietly reverts — a setting that looks
     * like it worked, then un-chooses itself, with nothing on screen ever having said otherwise.
     *
     * Leaving the UI in the old language instead makes the failure visible in the plainest way
     * available: the thing the user asked for did not happen. The message names the setting, since
     * the store-wide notice is suppressed for this call.
     */
    fun setLanguage(language: String?) {
        viewModelScope.launch {
            if (preferenceRepository.setLanguage(language)) {
                localeManager.applyLocale(language)
            } else {
                _events.send(UiText.StringResource(R.string.language_not_saved))
            }
        }
    }

    fun setBulkFreezerBothAppTypes(enabled: Boolean) {
        viewModelScope.launch { preferenceRepository.setBulkFreezerBothAppTypes(enabled) }
    }

    fun setAutoFreezeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferenceRepository.setAutoFreezeEnabled(enabled)
        }
    }

    fun setFreezerMode(mode: FreezerMode) {
        viewModelScope.launch {
            preferenceRepository.setFreezerMode(mode)
        }
    }

    fun setAllowSystemAppRemovalFallback(enabled: Boolean) {
        viewModelScope.launch {
            preferenceRepository.setAllowSystemAppRemovalFallback(enabled)
        }
    }

    fun setSkipRoutineFreezeConfirmation(enabled: Boolean) {
        viewModelScope.launch {
            preferenceRepository.setSkipRoutineFreezeConfirmation(enabled)
        }
    }

    fun setDisableShortcuts(disabled: Boolean) {
        viewModelScope.launch {
            preferenceRepository.setDisableShortcuts(disabled)
            val prefs = preferenceRepository.userPreferences.first()
            appShortcuts.syncShortcuts(!prefs.settingsLost && !prefs.disableShortcuts)
        }
    }

    /** Restores frozen apps in the Freezer list or any profile for Thor's current user. */
    fun unfreezeAll() {
        val requestId = UUID.randomUUID()
        taskNavigationTargets.requestOpenProvisional(
            requestId,
            ProvisionalTaskIdentity(
                queueKind = TaskQueueKind.PRIVILEGE,
                operationId = PrivilegeSweepOperation.UNFREEZE.name,
            ),
        )
        viewModelScope.launch {
            try {
                val spec = sweepResolver.resolve(
                    BulkRequest(BulkOp.UNFREEZE, BulkScope.ManagedApps),
                    PrivilegeSweepSource.SETTINGS,
                )
                when (val launch = sweepController.launch(requestId, spec)) {
                    is PrivilegeSweepLaunchResult.Accepted -> taskNavigationTargets.requestAccepted(
                        provisionalTaskId = requestId,
                        canonicalTaskId = launch.requestId,
                    )

                    is PrivilegeSweepLaunchResult.Rejected ->
                        taskNavigationTargets.requestRejected(requestId)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Logger.e("SettingsViewModel", "restore-all sweep launch failed", exception)
                taskNavigationTargets.requestRejected(requestId)
            }
        }
    }

    /**
     * Turn "show Thor when opening any file" on or off.
     *
     * Reads the state back instead of assuming the write landed: `setComponentEnabledSetting`
     * returns nothing and the platform can refuse it. A switch that flips optimistically would show
     * "on" for a filter that is still off, and the user's evidence for that is a file manager that
     * silently keeps not offering Thor — the exact symptom they enabled this to fix.
     */
    fun setAnyFileOpenerEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val actual = anyFileOpenerMutex.withLock {
                anyFileOpenerController.setEnabled(enabled)
                anyFileOpenerController.isEnabled().also { anyFileOpenerEnabled.value = it }
            }
            // Reported outside the lock: _events is a BUFFERED Channel, so send() can suspend once
            // the buffer fills, and suspending there with the mutex held would stall every later
            // toggle behind a Toast nobody has collected yet.
            if (actual != enabled) {
                _events.send(UiText.StringResource(R.string.any_file_opener_failed))
            }
        }
    }

    /**
     * Re-read the alias state from PackageManager.
     *
     * Called on init and whenever Settings is resumed: the component can be changed from outside
     * Thor (`pm enable`, a ROM's own app manager), and PackageManager is the only source of truth,
     * so a value cached from last composition can be stale by the time it is shown.
     */
    fun refreshAnyFileOpener() {
        viewModelScope.launch {
            // Same lock as the writer: a resume that lands between a toggle's write and its
            // read-back would otherwise observe the half-applied state and publish it as the answer.
            anyFileOpenerMutex.withLock {
                anyFileOpenerEnabled.value = anyFileOpenerController.isEnabled()
            }
        }
    }

    fun setAnimationIntensity(intensity: AnimationIntensity) {
        viewModelScope.launch {
            preferenceRepository.setAnimationIntensity(intensity)
        }
    }

    fun setAppGridDensity(density: AppGridDensity) {
        viewModelScope.launch {
            preferenceRepository.setAppGridDensity(density)
        }
    }

    fun setAppInfoActionsOrder(order: List<com.valhalla.thor.domain.model.AppInfoActionId>) {
        viewModelScope.launch {
            preferenceRepository.setAppInfoActionsOrder(order)
        }
    }

    fun setAppInfoActionVisibility(
        actionId: com.valhalla.thor.domain.model.AppInfoActionId,
        isVisible: Boolean
    ) {
        viewModelScope.launch {
            preferenceRepository.setAppInfoActionVisibility(actionId, isVisible)
        }
    }

    fun resetAppInfoActionsCustomization() {
        viewModelScope.launch {
            preferenceRepository.resetAppInfoActionsCustomization()
        }
    }

    fun setMultiAppActionsOrder(layout: MultiAppActionLayout, order: List<MultiAppActionId>) {
        viewModelScope.launch {
            preferenceRepository.setMultiAppActionsOrder(layout, order)
        }
    }

    fun setMultiAppActionVisibility(
        layout: MultiAppActionLayout,
        actionId: MultiAppActionId,
        isVisible: Boolean,
    ) {
        viewModelScope.launch {
            preferenceRepository.setMultiAppActionVisibility(layout, actionId, isVisible)
        }
    }

    fun resetMultiAppActionsCustomization(layout: MultiAppActionLayout) {
        viewModelScope.launch {
            preferenceRepository.resetMultiAppActionsCustomization(layout)
        }
    }
}
