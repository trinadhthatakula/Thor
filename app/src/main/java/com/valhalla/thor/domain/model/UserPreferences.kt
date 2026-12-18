// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.model

data class UserPreferences(
    // App List Sorting & Filtering
    val appSortBy: SortBy = SortBy.NAME,
    val appSortOrder: SortOrder = SortOrder.ASCENDING,
    val userAppFilter: AppFilterPreferences = AppFilterPreferences(),
    val systemAppFilter: AppFilterPreferences = AppFilterPreferences(),
    val combinedAppListsEnabled: Boolean = false,
    val showAppFingerprints: Boolean = true,
    val combinedAppFilter: AppFilterPreferences = AppFilterPreferences(),

    // Navigation — the tab Thor opens on at launch
    val defaultTab: DefaultTab = DefaultTab.HOME,
    val navigationBar: NavigationBarPreferences = NavigationBarPreferences(),

    // Home Screen Config
    val showReinstallAllCard: Boolean = true,

    // Which of the two always-available Home tiles the user wants there. Both default to shown —
    // hiding a tile only removes the shortcut, never the feature: Installer still handles APK
    // intents and Extensions keeps its Settings entry.
    val showInstallerTile: Boolean = true,
    val showExtensionsTile: Boolean = true,

    // Theme
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val fontPreset: FontPreset = FontPreset.ASGARD,
    val useDynamicColor: Boolean = false,
    val useAmoled: Boolean = false,

    // Security
    val biometricLockEnabled: Boolean = false,
    /** Opt-in coverage for external package installation and Bolt. */
    val installerAppLockEnabled: Boolean = false,

    // Work Mode
    val preferredPrivilegeMode: PrivilegeMode? = null,

    /** Device-local shortcut selected by the user; it does not establish root access. */
    val selectedRootManagerPackage: String? = null,

    // Localization
    val language: String? = null, // null means System Default

    // Auto Freeze
    val bulkFreezerBothAppTypes: Boolean = false,
    val autoFreezeEnabled: Boolean = false,

    // Freezer action mode: FREEZE = pm disable, SUSPEND = pm suspend
    val freezerMode: FreezerMode = FreezerMode.FREEZE,

    // Launcher shortcuts are available unless the user explicitly disables them.
    val disableShortcuts: Boolean = false,

    // Skip the freeze confirmation for system apps at FreezeTier.NORMAL — the dialog someone
    // debloating a fresh device answers forty times in a row. Reaches nothing else: EXPERT still
    // warns and BLOCKED is still refused. See `freezeNeedsConfirmation`.
    val skipRoutineFreezeConfirmation: Boolean = false,
    /** Device-local preference for removal after a refused Shizuku system-app disable. */
    val allowSystemAppRemovalFallback: Boolean = true,

    // Freezer Prompts
    val hasShownDisabledAppsPrompt: Boolean = false,

    // Support Developer Prompt
    val hasShownSupportDeveloperPrompt: Boolean = false,
    val alreadySupportsThor: Boolean = false,

    // Animation Intensity
    val animationIntensity: AnimationIntensity = AnimationIntensity.MEDIUM,

    // Grid/List View modes
    val appListIsGrid: Boolean = true,
    val freezerIsGrid: Boolean = true,

    // How tightly the grids pack. DEFAULT is today's rendering to the dp — see AppGridDensity.
    val appGridDensity: AppGridDensity = AppGridDensity.DEFAULT,

    // Extensions (the Settings entry is shown only with an active privilege; the manager itself is
    // gated behind a one-time liability-consent sheet on first open).
    val extensionsUnlocked: Boolean = false,
    val extensionConsentAccepted: Boolean = false,

    // Auto Reinstall Config
    val autoReinstallEnabled: Boolean = false,
    val autoReinstallInstallerPackage: String? = null,
    val preferredInstallerPackage: String? = null,

    /**
     * Whether a privileged install hands the package every runtime permission it declares, without
     * asking — `pm install-create -g`, the same thing `adb install -g` does.
     *
     * Off, and off is the only safe default: `-g` was unconditional until GH#445, so an app
     * installed through Thor started with location, contacts, microphone and the rest already
     * granted, in a build whose whole selling point is that the user decides what an app may do. The
     * platform's own installer never does this, so the grant was invisible — nothing in the UI said
     * it had happened, and the only place it showed up was the app's own permission screen after the
     * fact.
     *
     * Turning it on is a convenience for the person restoring a hundred apps at once and re-granting
     * each by hand. It reaches only the shell rung; see `installViaSessionCommand`.
     *
     * This is the *default*, not the last word. The portable installer shows a checkbox seeded from
     * this value that the user may flip for one install, and that answer never comes back here — a
     * decision about one APK must not quietly become the rule for every install after it. Which way
     * round matters: an install with no answer of its own reads this field, so a caller that has
     * nobody to ask passes `null` rather than `false`. See
     * `InstallerRepository.installPackage`'s `grantAllPermissions`.
     */
    val grantAllPermissionsOnInstall: Boolean = false,

    /**
     * Standing consent to bypass Android's low-target-SDK block in the interactive installer,
     * without its extra confirmation. Off means ask before each eligible Root/Shizuku install.
     * Background restore and reinstall paths keep their own explicit consent boundary and must
     * not infer permission from this saved preference.
     */
    val allowLegacyApkInstall: Boolean = false,

    // Export destination (persisted SAF tree URI; null = default Downloads/Thor)
    val exportDirUri: String? = null,

    // AppInfo Sheet Actions Customization (reordered action list and hidden action set)
    val appInfoActionsOrder: List<AppInfoActionId> = AppInfoActionId.DEFAULT_ORDER,
    val hiddenAppInfoActions: Set<AppInfoActionId> = emptySet(),

    // Multi-app toolbars have separate layouts; availability is resolved at render time.
    val appListMultiActionsOrder: List<MultiAppActionId> = MultiAppActionLayout.APP_LIST.defaultOrder,
    val hiddenAppListMultiActions: Set<MultiAppActionId> = emptySet(),
    val freezerMultiActionsOrder: List<MultiAppActionId> = MultiAppActionLayout.FREEZER.defaultOrder,
    val hiddenFreezerMultiActions: Set<MultiAppActionId> = emptySet(),

    /**
     * True when the values above are Thor's defaults rather than the user's, because the settings
     * store could not be read or had to be thrown away and replaced after corruption.
     *
     * Not a preference — nothing writes it and it is never persisted — but it belongs on the
     * snapshot rather than beside it, because it is the only thing that distinguishes "the user
     * turned everything off" from "we could not find out what the user chose". [biometricLockEnabled]
     * is why that distinction has to travel: `false` there is both the common case and, after a
     * failed read, a silently disarmed app lock.
     */
    val settingsLost: Boolean = false
) {
    /** Returns the selected source's independent profile with unsupported categories reset. */
    fun appFilterFor(type: AppListType): AppFilterPreferences = when (type) {
        AppListType.USER -> userAppFilter
        AppListType.SYSTEM -> systemAppFilter
        AppListType.ALL -> combinedAppFilter
    }.normalizedFor(type)

    fun multiAppActionsOrder(layout: MultiAppActionLayout): List<MultiAppActionId> = when (layout) {
        MultiAppActionLayout.APP_LIST -> appListMultiActionsOrder
        MultiAppActionLayout.FREEZER -> freezerMultiActionsOrder
    }

    fun hiddenMultiAppActions(layout: MultiAppActionLayout): Set<MultiAppActionId> = when (layout) {
        MultiAppActionLayout.APP_LIST -> hiddenAppListMultiActions
        MultiAppActionLayout.FREEZER -> hiddenFreezerMultiActions
    }
}
