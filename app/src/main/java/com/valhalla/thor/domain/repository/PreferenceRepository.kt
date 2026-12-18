// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.repository

import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.AnimationIntensity
import com.valhalla.thor.domain.model.AppGridDensity
import com.valhalla.thor.domain.model.AppInfoActionId
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.DefaultTab
import com.valhalla.thor.domain.model.NavigationBarPreferences
import com.valhalla.thor.domain.model.FilterType
import com.valhalla.thor.domain.model.FontPreset
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.MultiAppActionId
import com.valhalla.thor.domain.model.MultiAppActionLayout
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.SortBy
import com.valhalla.thor.domain.model.SortOrder
import com.valhalla.thor.domain.model.ThemeMode
import com.valhalla.thor.domain.model.UserPreferences
import kotlinx.coroutines.flow.Flow

interface PreferenceRepository {

    /**
     * Observe all preferences as a single stream.
     *
     * Never fails on a read: an unreadable store is retried and then degrades to the defaults
     * instead of throwing, so a collector does not need its own `catch`. That is a promise of this
     * interface, not an accident of the implementation — around twenty call sites collect this,
     * several of them during startup, and a throw from any of them is an unrecoverable crash loop.
     *
     * When it does degrade it says so, on [UserPreferences.settingsLost]. Read that before treating
     * a `false` as the user's answer: after a failed read every boolean here is `false`, and one of
     * them arms the app lock.
     */
    val userPreferences: Flow<UserPreferences>

    /**
     * Latches `true` the first time a write to either store is dropped, and stays there.
     *
     * The mirror image of [UserPreferences.settingsLost], which reports the same disk being
     * unreadable. It is deliberately *not* a field on [UserPreferences]: that flow re-emits when a
     * preference changes, and a write that failed changed nothing, so there would be nothing to
     * carry it.
     *
     * A latch rather than an event because there is no useful second sentence. Once the store is
     * refusing writes every subsequent toggle fails too, and one honest notice beats a queue of
     * identical ones. It is cleared only by [acknowledgeSettingsWriteFailure], never by a
     * successful write — a store that has started failing does not recover within a process.
     *
     * The two setters that report their own outcome ([setBiometricLock], [setLanguage]) do not
     * raise it, so their callers can say something specific instead of being talked over.
     */
    val settingsWriteFailed: Flow<Boolean>

    /**
     * Lowers [settingsWriteFailed] once the user has been told.
     *
     * The latch outlives every ViewModel that reads it — it belongs to the repository, which is a
     * singleton — so without this a notice already delivered replays to the next collector. Thor
     * clears its ViewModels without ending its process (Exit finishes the activity), so the next
     * launch would open on "some settings could not be saved" with nothing having failed since.
     *
     * Clearing it does not claim the disk recovered. The next failed write raises it again, which
     * is the point: the latch tracks *an unreported failure*, not *a broken store*.
     */
    fun acknowledgeSettingsWriteFailure()

    // --- App List ---
    /** Enables combined source selection without replacing any saved filter profile. */
    suspend fun setCombinedAppListsEnabled(enabled: Boolean)
    suspend fun setShowAppFingerprints(enabled: Boolean)
    suspend fun updateAppSort(sortBy: SortBy)
    suspend fun updateAppSortOrder(sortOrder: SortOrder)
    suspend fun updateAppFilter(
        appListType: AppListType,
        filterType: FilterType,
        selectedFilter: String,
    )
    suspend fun setReinstallAllCardVisibility(isVisible: Boolean)

    // --- Navigation ---
    suspend fun setDefaultTab(tab: DefaultTab)
    /** Atomically saves the whole style; false leaves the draft open for retry. */
    suspend fun setNavigationBarPreferences(preferences: NavigationBarPreferences): Boolean

    // --- Home tiles ---
    suspend fun setInstallerTileVisibility(isVisible: Boolean)
    suspend fun setExtensionsTileVisibility(isVisible: Boolean)

    // --- Theme ---
    suspend fun setThemeMode(themeMode: ThemeMode)
    suspend fun setFontPreset(fontPreset: FontPreset)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setUseAmoled(enabled: Boolean)

    // --- Security ---
    /**
     * @return `true` if the new value reached disk.
     *
     * Reported rather than latched onto [settingsWriteFailed], because this is the one preference
     * whose failure the user must hear about in its own words: a dropped `false` leaves the app
     * still locked after Thor has said it turned the lock off, and a dropped `true` leaves it
     * unlocked after Thor has said it armed it. "Some settings could not be saved" does not tell
     * anyone which way their front door is facing.
     */
    suspend fun setBiometricLock(enabled: Boolean, extendToInstaller: Boolean? = null): Boolean

    suspend fun setInstallerAppLock(enabled: Boolean): Boolean

    // --- Work Mode ---
    suspend fun setPrivilegeMode(mode: PrivilegeMode?)

    /** Saves a device-local manager shortcut without changing privilege mode; null clears it. */
    suspend fun setSelectedRootManagerPackage(packageName: String?)

    // --- Localization ---
    /**
     * @return `true` if the new value reached disk.
     *
     * Reported rather than latched for the same reason as [setBiometricLock], plus one of its own:
     * the caller applies the locale to the running process straight afterwards. Applying it on a
     * write that never landed gives the user an app that speaks the new language now and reverts on
     * the next launch, which reads as the setting silently un-choosing itself.
     */
    suspend fun setLanguage(language: String?): Boolean

    // --- Export ---
    suspend fun setExportDirUri(uri: String?): Boolean

    // --- Auto Freeze ---
    suspend fun setBulkFreezerBothAppTypes(enabled: Boolean)
    suspend fun setAutoFreezeEnabled(enabled: Boolean)
    suspend fun setDisableShortcuts(disabled: Boolean)
    suspend fun setFreezerMode(mode: FreezerMode)
    suspend fun setSkipRoutineFreezeConfirmation(enabled: Boolean)
    suspend fun setAllowSystemAppRemovalFallback(enabled: Boolean)

    // --- Freezer Prompts ---
    suspend fun setHasShownDisabledAppsPrompt(hasShown: Boolean)

    // --- Support Developer Prompt ---
    suspend fun setHasShownSupportDeveloperPrompt(hasShown: Boolean)
    suspend fun setAlreadySupportsThor(alreadySupports: Boolean)

    // --- Animations ---
    suspend fun setAnimationIntensity(intensity: AnimationIntensity)

    // --- Grid/List View ---
    suspend fun setAppListIsGrid(isGrid: Boolean)
    suspend fun setFreezerIsGrid(isGrid: Boolean)
    suspend fun toggleAppListIsGrid()
    suspend fun toggleFreezerIsGrid()
    suspend fun setAppGridDensity(density: AppGridDensity)

    // --- Extensions ---
    suspend fun setExtensionsUnlocked(unlocked: Boolean)
    suspend fun setExtensionConsentAccepted(accepted: Boolean)

    // --- Auto Reinstall ---
    suspend fun setPreferredInstallerPackage(packageName: String?)

    suspend fun setAutoReinstallEnabled(enabled: Boolean)
    suspend fun setAutoReinstallInstallerPackage(packageName: String?)
    suspend fun getInstallerArg(): String

    // --- Installing ---
    suspend fun setGrantAllPermissionsOnInstall(enabled: Boolean)

    /**
     * One-shot read of [UserPreferences.grantAllPermissionsOnInstall], for the install path.
     *
     * A read rather than a collect, and a separate method rather than `userPreferences.first()` at
     * each call site, for the same reason [getInstallerArg] is one: the rungs that build an install
     * command are not composables and must not hold a subscription, and a default that differs
     * between them is the failure mode this is guarding — `false` here has to mean "the user did not
     * ask for this", never "this caller forgot to look".
     *
     * The five callers each resolve a *nullable* per-install answer against this, and none of them
     * may shortcut that to `== true`: `null` means nobody was asked (a bulk restore, a background
     * job), which is not the same as the user declining. The portable installer is the one place
     * with a real answer — its checkbox, seeded from this value and never written back.
     * `InstallGrantCallSitesTest` is what keeps that true across all six call sites, one of which is
     * only reachable from a future caller and would otherwise have gone on defaulting quietly.
     */
    suspend fun shouldGrantAllPermissionsOnInstall(): Boolean

    /** Persists the interactive installer's default for low-target-SDK bypass consent. */
    suspend fun setAllowLegacyApkInstall(enabled: Boolean)

    /**
     * One-shot, fail-closed read of [UserPreferences.allowLegacyApkInstall] for the interactive
     * installer only. Background installers must keep their explicit default of `false`.
     */
    suspend fun shouldAllowLegacyApkInstall(): Boolean

    // --- Customization ---
    suspend fun setAppInfoActionsOrder(order: List<AppInfoActionId>)
    suspend fun setAppInfoActionVisibility(actionId: AppInfoActionId, isVisible: Boolean)
    suspend fun resetAppInfoActionsCustomization()
    suspend fun setMultiAppActionsOrder(layout: MultiAppActionLayout, order: List<MultiAppActionId>)
    suspend fun setMultiAppActionVisibility(
        layout: MultiAppActionLayout,
        actionId: MultiAppActionId,
        isVisible: Boolean,
    )
    suspend fun resetMultiAppActionsCustomization(layout: MultiAppActionLayout)
}

internal suspend fun PreferenceRepository.getInstallerArg(installer: InstallerSource?): String =
    installer?.let { " -i ${it.packageName}" } ?: getInstallerArg()
