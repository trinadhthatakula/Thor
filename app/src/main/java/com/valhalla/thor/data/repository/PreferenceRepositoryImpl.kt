// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.valhalla.thor.data.repository.PreferenceRepositoryImpl.Keys
import com.valhalla.thor.data.repository.PreferenceRepositoryImpl.LocalKeys
import com.valhalla.thor.domain.model.ALL_FILTER
import com.valhalla.thor.domain.model.AnimationIntensity
import com.valhalla.thor.domain.model.AppFilterPreferences
import com.valhalla.thor.domain.model.AppGridDensity
import com.valhalla.thor.domain.model.AppInfoActionId
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.Installers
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
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.util.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import org.koin.core.annotation.Single
import java.io.IOException

private const val TAG = "PreferenceRepository"

/** The two store names, used by both the read guard and the write guard. */
private const val SETTINGS_STORE = "thor_preferences"
private const val LOCAL_STORE = "thor_local_state"

/**
 * Latches — for the life of the process — once the settings file has been thrown away and replaced.
 *
 * File-scoped rather than a field on [PreferenceRepositoryImpl] because the handler below is
 * captured by the `preferencesDataStore` delegate, which is a property of `Context` and has no way
 * to reach the repository instance. Nothing resets it: the replacement has already happened, and
 * every read afterwards succeeds, so the fact that the values are not the user's is only knowable
 * from here.
 */
private val settingsFileReplaced = MutableStateFlow(false)

/**
 * Latches once a preference write has failed *and its caller had no way to say so* — see
 * [guardedWrite]. Surfaced on [PreferenceRepository.settingsWriteFailed].
 *
 * File-scoped to sit beside [settingsFileReplaced], which it deliberately mirrors: both mean "what
 * is on screen is not what is on disk". It is separate from that flag rather than folded into it
 * because the two are not the same event and do not deserve the same sentence — a replaced file has
 * already lost the user's settings, whereas a failed write has merely failed to add one.
 *
 * Unlike that one it is not one-way: [PreferenceRepositoryImpl.acknowledgeSettingsWriteFailure]
 * lowers it once the user has been told, so the notice does not replay to the next ViewModel that
 * collects it in the same process.
 *
 * Not on [UserPreferences]. A failed write does not change what the store holds, so the preference
 * flow does not re-emit, and a field on that snapshot would go unread until something *else*
 * changed — which on a full disk is exactly the thing that cannot happen.
 */
private val writeFailureLatch = MutableStateFlow(false)

/**
 * The settings store — the one in the Auto Backup allowlist.
 *
 * [ReplaceFileCorruptionHandler] rather than the default handler, which is `NoOpCorruptionHandler`
 * and *rethrows*. Nothing ever rewrites the file after that, so an unreadable
 * `thor_preferences.preferences_pb` rethrows on every read for the life of the install — and since
 * this file is the one that travels in cloud backup and device transfer, a partial restore can put
 * a brand-new device into that state before the user has opened Thor once. Replacing the bad file
 * with an empty one costs the user their settings; not replacing it costs them the app.
 *
 * What makes that trade acceptable rather than merely cheaper is [settingsFileReplaced]: one of the
 * settings in this file is the app lock, and a replacement drops it to `false`. Dropping a lock the
 * user deliberately armed *silently* is precisely what `SecurityViewModel` is written not to do, so
 * the loss is recorded here, carried on [UserPreferences.settingsLost], and said out loud.
 */
// internal, not private — reached from another class here; see SyntheticAccessor in app/lint.xml.
internal val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = SETTINGS_STORE,
    corruptionHandler = ReplaceFileCorruptionHandler {
        Logger.e(TAG, "$SETTINGS_STORE was unreadable; replacing it with an empty file", it)
        settingsFileReplaced.value = true
        emptyPreferences()
    }
)

/**
 * The second store, for state that describes **this install** rather than what the user chose.
 *
 * Thor's backup ruleset is an allowlist naming exactly one path, `datastore/thor_preferences
 * .preferences_pb` — so a store with any other name is excluded from Auto Backup by construction,
 * with no ruleset change and no `BackupAgent`. That is the entire point of it: a value in here
 * cannot arrive on a device that never produced it.
 *
 * What belongs here is a fact *about* something that is itself excluded from backup — the Room
 * database, principally. `has_shown_disabled_apps_prompt` is the case that forced this: it means
 * "we have already offered to import the frozen apps we found", which is a statement about the
 * freezer watchlist, and the watchlist does not travel. Restored into an install whose watchlist is
 * empty, it switched off the one affordance built to rebuild that watchlist, silently. See
 * `docs/follow-ups/restored-prompt-flag-suppresses-watchlist-recovery.md`.
 *
 * The system-app removal fallback preference is device-local because ROM restrictions differ.
 * An absent key uses the product default; an explicit false remains false across app updates.
 * The selected root-manager shortcut is also local: a hidden manager's randomized package name
 * identifies an app on this device and must not follow settings onto another one.
 *
 * Corruption-handled for the same reason as [dataStore]: this file cannot arrive corrupted from a
 * restore, but an interrupted write or a bad block can still leave it unreadable, and the default
 * handler would then rethrow forever. Recovery disables removal persistently because the lost
 * choice may have been an opt-out, and re-offers the recovery prompt.
 */
// internal, not private — reached from another class here; see SyntheticAccessor in app/lint.xml.
internal val Context.localState: DataStore<Preferences> by preferencesDataStore(
    name = LOCAL_STORE,
    corruptionHandler = ReplaceFileCorruptionHandler {
        Logger.e(TAG, "$LOCAL_STORE was unreadable; resetting with removal disabled", it)
        recoveredLocalPreferences()
    }
)

/** Persist a safe choice after corruption so a later process cannot re-enable removal. */
internal fun recoveredLocalPreferences(): Preferences =
    preferencesOf(LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK to false)

@Single(binds = [PreferenceRepository::class])
class PreferenceRepositoryImpl(
    private val context: Context
) : PreferenceRepository {

    internal object Keys {
        // App List
        val SORT_BY = stringPreferencesKey("sort_by")
        val SORT_ORDER = stringPreferencesKey("sort_order")
        // Read-only fallback for installs predating per-tab filters. Never update these keys:
        // an untouched tab must not inherit later edits made to the other tab.
        val FILTER_TYPE = stringPreferencesKey("filter_type")
        val SELECTED_FILTER = stringPreferencesKey("selected_filter")
        val USER_FILTER_TYPE = stringPreferencesKey("user_app_filter_type")
        val USER_SELECTED_FILTER = stringPreferencesKey("user_app_selected_filter")
        val SYSTEM_FILTER_TYPE = stringPreferencesKey("system_app_filter_type")
        val SYSTEM_SELECTED_FILTER = stringPreferencesKey("system_app_selected_filter")
        val SHOW_APP_FINGERPRINTS = booleanPreferencesKey("show_app_fingerprints")
        val COMBINED_APP_LISTS_ENABLED = booleanPreferencesKey("combined_app_lists_enabled")
        val COMBINED_FILTER_TYPE = stringPreferencesKey("combined_app_filter_type")
        val COMBINED_SELECTED_FILTER = stringPreferencesKey("combined_app_selected_filter")
        val SHOW_REINSTALL_ALL = booleanPreferencesKey("show_reinstall_all")

        // Navigation
        val DEFAULT_TAB = stringPreferencesKey("default_tab")
        val NAVIGATION_BAR = stringPreferencesKey("navigation_bar")

        // Home tiles
        val SHOW_INSTALLER_TILE = booleanPreferencesKey("show_installer_tile")
        val SHOW_EXTENSIONS_TILE = booleanPreferencesKey("show_extensions_tile")

        // Theme
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val FONT_PRESET = stringPreferencesKey("font_preset")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        val USE_AMOLED = booleanPreferencesKey("use_amoled")

        // Security
        val BIOMETRIC_LOCK = booleanPreferencesKey("biometric_lock")
        val INSTALLER_APP_LOCK = booleanPreferencesKey("installer_app_lock")

        // Work Mode
        val PRIVILEGE_MODE = stringPreferencesKey("privilege_mode")

        // Localization
        val LANGUAGE = stringPreferencesKey("language")

        // Export
        val EXPORT_DIR_URI = stringPreferencesKey("export_dir_uri")

        // Auto Freeze
        val BULK_FREEZER_BOTH_APP_TYPES = booleanPreferencesKey("bulk_freezer_both_app_types")
        val AUTO_FREEZE = booleanPreferencesKey("auto_freeze")
        val DISABLE_SHORTCUTS = booleanPreferencesKey("disable_shortcuts")
        // Legacy positive setting; only an explicitly saved false remains an opt out.
        val ADD_FREEZER_TO_LAUNCHER = booleanPreferencesKey("add_freezer_to_launcher")
        val FREEZER_MODE = stringPreferencesKey("freezer_mode")
        val SKIP_ROUTINE_FREEZE_CONFIRMATION =
            booleanPreferencesKey("skip_routine_freeze_confirmation")

        // Freezer Prompts
        //
        // Write-to-delete only. This key lived here until 1.93; it now lives in [LocalKeys], and
        // the copy left behind in a shipped install is removed the next time the flag is written.
        // Reading it again would undo the fix — a restored `true` here is exactly the stale value
        // that suppressed the watchlist recovery prompt.
        val LEGACY_DISABLED_APPS_PROMPT = booleanPreferencesKey("has_shown_disabled_apps_prompt")

        // Support Developer Prompt
        val HAS_SHOWN_SUPPORT_DEVELOPER_PROMPT = booleanPreferencesKey("has_shown_support_developer_prompt")
        val ALREADY_SUPPORTS_THOR = booleanPreferencesKey("already_supports_thor")

        // Animations
        val ANIMATION_INTENSITY = stringPreferencesKey("animation_intensity")

        // Grid/List View
        val APP_LIST_IS_GRID = booleanPreferencesKey("app_list_is_grid")
        val FREEZER_IS_GRID = booleanPreferencesKey("freezer_is_grid")
        val APP_GRID_DENSITY = stringPreferencesKey("app_grid_density")

        // Extensions
        val EXTENSIONS_UNLOCKED = booleanPreferencesKey("extensions_unlocked")
        val EXTENSION_CONSENT_ACCEPTED = booleanPreferencesKey("extension_consent_accepted")

        // Auto Reinstall
        val PREFERRED_INSTALLER_PACKAGE = stringPreferencesKey("preferred_installer_package")
        val AUTO_REINSTALL_ENABLED = booleanPreferencesKey("auto_reinstall_enabled")
        val AUTO_REINSTALL_INSTALLER_PACKAGE = stringPreferencesKey("auto_reinstall_installer_package")

        // Installing
        val GRANT_ALL_PERMISSIONS_ON_INSTALL =
            booleanPreferencesKey("grant_all_permissions_on_install")
        val ALLOW_LEGACY_APK_INSTALL = booleanPreferencesKey("allow_legacy_apk_install")

        // Customization
        val APP_INFO_ACTIONS_ORDER = stringPreferencesKey("app_info_actions_order")
        val HIDDEN_APP_INFO_ACTIONS = stringSetPreferencesKey("hidden_app_info_actions")
        val APP_LIST_MULTI_ACTIONS_ORDER = stringPreferencesKey("app_list_multi_actions_order")
        val HIDDEN_APP_LIST_MULTI_ACTIONS = stringSetPreferencesKey("hidden_app_list_multi_actions")
        val FREEZER_MULTI_ACTIONS_ORDER = stringPreferencesKey("freezer_multi_actions_order")
        val HIDDEN_FREEZER_MULTI_ACTIONS = stringSetPreferencesKey("hidden_freezer_multi_actions")
    }

    /** Keys in [localState] — see that store's doc for what earns a place here. */
    internal object LocalKeys {
        val ALLOW_SYSTEM_APP_REMOVAL_FALLBACK = booleanPreferencesKey("allow_system_app_removal_fallback")
        val SELECTED_ROOT_MANAGER_PACKAGE = stringPreferencesKey("selected_root_manager_package")
        /** "We have already offered to import the frozen apps we found." A fact about the watchlist. */
        val HAS_SHOWN_DISABLED_APPS_PROMPT = booleanPreferencesKey("has_shown_disabled_apps_prompt")
    }

    override val userPreferences: Flow<UserPreferences> =
        userPreferencesFlow(context.dataStore.data, context.localState.data)

    override val settingsWriteFailed: Flow<Boolean> = writeFailureLatch

    override fun acknowledgeSettingsWriteFailure() {
        writeFailureLatch.value = false
    }

    // --- App List ---

    override suspend fun updateAppSort(sortBy: SortBy) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SORT_BY] = sortBy.name }
    }

    override suspend fun updateAppSortOrder(sortOrder: SortOrder) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SORT_ORDER] = sortOrder.name }
    }

    override suspend fun updateAppFilter(
        appListType: AppListType,
        filterType: FilterType,
        selectedFilter: String,
    ) {
        context.dataStore.writeAppFilter(appListType, filterType, selectedFilter)
    }

    override suspend fun setReinstallAllCardVisibility(isVisible: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SHOW_REINSTALL_ALL] = isVisible }
    }

    override suspend fun setShowAppFingerprints(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SHOW_APP_FINGERPRINTS] = enabled }
    }

    /** Persists the multiselect opt-in without changing the saved source-specific filters. */
    override suspend fun setCombinedAppListsEnabled(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.COMBINED_APP_LISTS_ENABLED] = enabled }
    }

    override suspend fun setDefaultTab(tab: DefaultTab) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.DEFAULT_TAB] = tab.name }
    }

    /** Saves the normalized style atomically and reports whether the guarded write succeeded. */
    override suspend fun setNavigationBarPreferences(preferences: NavigationBarPreferences): Boolean =
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.NAVIGATION_BAR] = NavigationPreferencesCodec.encode(preferences)
        }

    override suspend fun setInstallerTileVisibility(isVisible: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SHOW_INSTALLER_TILE] = isVisible }
    }

    override suspend fun setExtensionsTileVisibility(isVisible: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.SHOW_EXTENSIONS_TILE] = isVisible }
    }

    // --- Theme ---

    override suspend fun setThemeMode(themeMode: ThemeMode) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.THEME_MODE] = themeMode.name }
    }

    override suspend fun setFontPreset(fontPreset: FontPreset) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.FONT_PRESET] = fontPreset.storageValue
        }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }

    override suspend fun setUseAmoled(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.USE_AMOLED] = enabled }
    }

    // --- Security ---

    /**
     * `announce = false`: the caller is told directly and says something more useful than the
     * generic notice. See [PreferenceRepository.setBiometricLock].
     */
    override suspend fun setBiometricLock(enabled: Boolean, extendToInstaller: Boolean?): Boolean =
        context.dataStore.guardedWrite(SETTINGS_STORE, announce = false) {
            it[Keys.BIOMETRIC_LOCK] = enabled
            extendToInstaller?.let { extend -> it[Keys.INSTALLER_APP_LOCK] = extend }
        }

    override suspend fun setInstallerAppLock(enabled: Boolean): Boolean =
        context.dataStore.guardedWrite(SETTINGS_STORE, announce = false) {
            it[Keys.INSTALLER_APP_LOCK] = enabled
        }

    // --- Work Mode ---

    override suspend fun setPrivilegeMode(mode: PrivilegeMode?) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            if (mode == null) it.remove(Keys.PRIVILEGE_MODE)
            else it[Keys.PRIVILEGE_MODE] = mode.name
        }
    }

    override suspend fun setSelectedRootManagerPackage(packageName: String?) {
        context.localState.guardedWrite(LOCAL_STORE) {
            if (packageName == null) it.remove(LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE)
            else it[LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE] = packageName
        }
    }

    /**
     * `announce = false` for the same reason as [setBiometricLock]: the caller has a second action
     * to gate on the answer, and reports the failure itself.
     */
    override suspend fun setLanguage(language: String?): Boolean =
        context.dataStore.guardedWrite(SETTINGS_STORE, announce = false) {
            if (language == null) it.remove(Keys.LANGUAGE)
            else it[Keys.LANGUAGE] = language
        }

    override suspend fun setExportDirUri(uri: String?): Boolean =
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            if (uri == null) it.remove(Keys.EXPORT_DIR_URI)
            else it[Keys.EXPORT_DIR_URI] = uri
        }

    override suspend fun setBulkFreezerBothAppTypes(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.BULK_FREEZER_BOTH_APP_TYPES] = enabled }
    }

    override suspend fun setAutoFreezeEnabled(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.AUTO_FREEZE] = enabled
        }
    }

    override suspend fun setFreezerMode(mode: FreezerMode) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.FREEZER_MODE] = mode.name
        }
    }

    override suspend fun setDisableShortcuts(disabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.DISABLE_SHORTCUTS] = disabled
            it.remove(Keys.ADD_FREEZER_TO_LAUNCHER)
        }
    }

    override suspend fun setAllowSystemAppRemovalFallback(enabled: Boolean) {
        context.localState.guardedWrite(LOCAL_STORE) {
            it[LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK] = enabled
        }
    }

    override suspend fun setSkipRoutineFreezeConfirmation(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.SKIP_ROUTINE_FREEZE_CONFIRMATION] = enabled
        }
    }

    override suspend fun setHasShownDisabledAppsPrompt(hasShown: Boolean) {
        context.localState.guardedWrite(LOCAL_STORE) {
            it[LocalKeys.HAS_SHOWN_DISABLED_APPS_PROMPT] = hasShown
        }
        // Sweep up the pre-1.93 copy on the way past. Nothing reads it any more, so this is tidiness
        // rather than correctness — but leaving it in the backed-up file leaves a loaded gun for
        // whoever next adds a read of that key. This path runs at most a handful of times per
        // install, so the extra write is not worth guarding against.
        //
        // `announce = false` because a user told "Thor couldn't save a setting" for a housekeeping
        // delete of a key nothing reads would be told about a failure that costs them nothing. The
        // write above is the one that means something, and it announces.
        context.dataStore.guardedWrite(SETTINGS_STORE, announce = false) {
            it.remove(Keys.LEGACY_DISABLED_APPS_PROMPT)
        }
    }

    override suspend fun setHasShownSupportDeveloperPrompt(hasShown: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.HAS_SHOWN_SUPPORT_DEVELOPER_PROMPT] = hasShown
        }
    }

    override suspend fun setAlreadySupportsThor(alreadySupports: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.ALREADY_SUPPORTS_THOR] = alreadySupports
        }
    }

    override suspend fun setAnimationIntensity(intensity: AnimationIntensity) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.ANIMATION_INTENSITY] = intensity.name
        }
    }

    override suspend fun setAppListIsGrid(isGrid: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.APP_LIST_IS_GRID] = isGrid
        }
    }

    override suspend fun setFreezerIsGrid(isGrid: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.FREEZER_IS_GRID] = isGrid
        }
    }

    override suspend fun toggleAppListIsGrid() {
        context.dataStore.guardedWrite(SETTINGS_STORE) { prefs ->
            val current = prefs[Keys.APP_LIST_IS_GRID] ?: true
            prefs[Keys.APP_LIST_IS_GRID] = !current
        }
    }

    override suspend fun toggleFreezerIsGrid() {
        context.dataStore.guardedWrite(SETTINGS_STORE) { prefs ->
            val current = prefs[Keys.FREEZER_IS_GRID] ?: true
            prefs[Keys.FREEZER_IS_GRID] = !current
        }
    }

    override suspend fun setAppGridDensity(density: AppGridDensity) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.APP_GRID_DENSITY] = density.name
        }
    }

    // --- Extensions ---

    override suspend fun setExtensionsUnlocked(unlocked: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.EXTENSIONS_UNLOCKED] = unlocked }
    }

    override suspend fun setExtensionConsentAccepted(accepted: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.EXTENSION_CONSENT_ACCEPTED] = accepted
        }
    }

    override suspend fun setPreferredInstallerPackage(packageName: String?) {
        require(packageName == null || isUsablePackageName(packageName))
        context.dataStore.guardedWrite(SETTINGS_STORE) { prefs ->
            if (packageName == null) prefs.remove(Keys.PREFERRED_INSTALLER_PACKAGE)
            else prefs[Keys.PREFERRED_INSTALLER_PACKAGE] = packageName
        }
    }

    override suspend fun setAutoReinstallEnabled(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) { it[Keys.AUTO_REINSTALL_ENABLED] = enabled }
    }

    override suspend fun setAutoReinstallInstallerPackage(packageName: String?) {
        require(packageName == null || isUsablePackageName(packageName))
        val stored = packageName?.takeUnless { it == Installers.PLAY_STORE }
        context.dataStore.guardedWrite(SETTINGS_STORE) { prefs ->
            if (stored == null) prefs.remove(Keys.AUTO_REINSTALL_INSTALLER_PACKAGE)
            else prefs[Keys.AUTO_REINSTALL_INSTALLER_PACKAGE] = stored
        }
    }

    override suspend fun getInstallerArg(): String = installerArgFor(userPreferences.first())

    override suspend fun setGrantAllPermissionsOnInstall(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.GRANT_ALL_PERMISSIONS_ON_INSTALL] = enabled
        }
    }

    override suspend fun shouldGrantAllPermissionsOnInstall(): Boolean =
        userPreferences.first().grantAllPermissionsOnInstall

    override suspend fun setAllowLegacyApkInstall(enabled: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.ALLOW_LEGACY_APK_INSTALL] = enabled
        }
    }

    override suspend fun shouldAllowLegacyApkInstall(): Boolean =
        userPreferences.first().allowLegacyApkInstall

    // --- Customization ---

    override suspend fun setAppInfoActionsOrder(order: List<AppInfoActionId>) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it[Keys.APP_INFO_ACTIONS_ORDER] = order.joinToString(",") { action -> action.name }
        }
    }

    override suspend fun setAppInfoActionVisibility(actionId: AppInfoActionId, isVisible: Boolean) {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            val currentHidden = it[Keys.HIDDEN_APP_INFO_ACTIONS]?.toMutableSet() ?: mutableSetOf()
            if (isVisible) {
                currentHidden.remove(actionId.name)
            } else {
                currentHidden.add(actionId.name)
            }
            it[Keys.HIDDEN_APP_INFO_ACTIONS] = currentHidden
        }
    }

    override suspend fun resetAppInfoActionsCustomization() {
        context.dataStore.guardedWrite(SETTINGS_STORE) {
            it.remove(Keys.APP_INFO_ACTIONS_ORDER)
            it.remove(Keys.HIDDEN_APP_INFO_ACTIONS)
        }
    }

    override suspend fun setMultiAppActionsOrder(
        layout: MultiAppActionLayout,
        order: List<MultiAppActionId>,
    ) {
        context.dataStore.writeMultiAppActionsOrder(layout, order)
    }

    override suspend fun setMultiAppActionVisibility(
        layout: MultiAppActionLayout,
        actionId: MultiAppActionId,
        isVisible: Boolean,
    ) {
        context.dataStore.writeMultiAppActionVisibility(layout, actionId, isVisible)
    }

    override suspend fun resetMultiAppActionsCustomization(layout: MultiAppActionLayout) {
        context.dataStore.clearMultiAppActionsCustomization(layout)
    }
}

/** Selects the category key belonging to the User, System or combined filter profile. */
private fun appFilterTypeKey(type: AppListType): Preferences.Key<String> = when (type) {
    AppListType.USER -> Keys.USER_FILTER_TYPE
    AppListType.SYSTEM -> Keys.SYSTEM_FILTER_TYPE
    AppListType.ALL -> Keys.COMBINED_FILTER_TYPE
}

/** Selects the chip key belonging to the User, System or combined filter profile. */
private fun appSelectedFilterKey(type: AppListType): Preferences.Key<String> = when (type) {
    AppListType.USER -> Keys.USER_SELECTED_FILTER
    AppListType.SYSTEM -> Keys.SYSTEM_SELECTED_FILTER
    AppListType.ALL -> Keys.COMBINED_SELECTED_FILTER
}

/** Write the selected tab's complete pair in one edit, leaving the legacy fallback untouched. */
internal suspend fun DataStore<Preferences>.writeAppFilter(
    appListType: AppListType,
    filterType: FilterType,
    selectedFilter: String,
) {
    val filter = AppFilterPreferences(filterType, selectedFilter).normalizedFor(appListType)
    val typeKey = appFilterTypeKey(appListType)
    val selectionKey = appSelectedFilterKey(appListType)
    val typeToken = when (filter.filterType) {
        FilterType.Source -> "SOURCE"
        FilterType.State -> "STATE"
        FilterType.Permission -> "PERMISSION"
        FilterType.Uad -> "UAD"
    }
    guardedWrite(SETTINGS_STORE) {
        it[typeKey] = typeToken
        it[selectionKey] = filter.selectedFilter
    }
}

/** Restores a normalized profile; only wholly absent individual profiles inherit legacy filters. */
private fun Preferences.appFilterFor(type: AppListType): AppFilterPreferences {
    val savedType = this[appFilterTypeKey(type)]
    val savedSelection = this[appSelectedFilterKey(type)]
    // Only a wholly absent profile inherits the old pair. A partial profile must never combine a
    // new category with a legacy chip, or vice versa, because those values may mean different things.
    // The new combined view starts unfiltered instead of inheriting an old single-source filter.
    val useLegacy = type != AppListType.ALL && savedType == null && savedSelection == null
    val typeToken = if (useLegacy) this[Keys.FILTER_TYPE] else savedType
    val selection = if (useLegacy) this[Keys.SELECTED_FILTER] else savedSelection
    val filterType = when (typeToken) {
        "SOURCE" -> FilterType.Source
        "STATE" -> FilterType.State
        "PERMISSION" -> FilterType.Permission
        "UAD" -> FilterType.Uad
        // Reset the chip with an unknown/missing category, rather than treating e.g. a UAD token
        // from a newer version as the name of an installer.
        else -> return AppFilterPreferences()
    }
    return AppFilterPreferences(filterType, selection ?: ALL_FILTER).normalizedFor(type)
}

private fun multiAppActionsOrderKey(layout: MultiAppActionLayout): Preferences.Key<String> =
    when (layout) {
        MultiAppActionLayout.APP_LIST -> Keys.APP_LIST_MULTI_ACTIONS_ORDER
        MultiAppActionLayout.FREEZER -> Keys.FREEZER_MULTI_ACTIONS_ORDER
    }

private fun hiddenMultiAppActionsKey(layout: MultiAppActionLayout): Preferences.Key<Set<String>> =
    when (layout) {
        MultiAppActionLayout.APP_LIST -> Keys.HIDDEN_APP_LIST_MULTI_ACTIONS
        MultiAppActionLayout.FREEZER -> Keys.HIDDEN_FREEZER_MULTI_ACTIONS
    }

// Keep the actual DataStore transforms reachable from JVM tests without creating an Android Context.
internal suspend fun DataStore<Preferences>.writeMultiAppActionsOrder(
    layout: MultiAppActionLayout,
    order: List<MultiAppActionId>,
) {
    val reconciled = layout.fromSavedNamesOrDefault(order.map { it.name })
    val key = multiAppActionsOrderKey(layout)
    guardedWrite(SETTINGS_STORE) {
        it[key] = reconciled.joinToString(",") { action -> action.name }
    }
}

internal suspend fun DataStore<Preferences>.writeMultiAppActionVisibility(
    layout: MultiAppActionLayout,
    actionId: MultiAppActionId,
    isVisible: Boolean,
) {
    if (actionId !in layout.defaultOrder) return
    val key = hiddenMultiAppActionsKey(layout)
    guardedWrite(SETTINGS_STORE) {
        val hidden = layout.fromSavedHiddenNames(it[key]).toMutableSet()
        if (isVisible) hidden.remove(actionId) else hidden.add(actionId)
        it[key] = hidden.mapTo(mutableSetOf()) { action -> action.name }
    }
}

internal suspend fun DataStore<Preferences>.clearMultiAppActionsCustomization(
    layout: MultiAppActionLayout,
) {
    val orderKey = multiAppActionsOrderKey(layout)
    val hiddenKey = hiddenMultiAppActionsKey(layout)
    guardedWrite(SETTINGS_STORE) {
        it.remove(orderKey)
        it.remove(hiddenKey)
    }
}

/**
 * The [PreferenceRepository.userPreferences] stream, with the two store flows passed in so the
 * composition is reachable from a plain JVM test.
 *
 * Each side is guarded **before** the [combine], not after: a `catch` downstream of the combine
 * would end the whole stream on the first failure, taking the healthy store down with the broken
 * one. Guarded individually, an unreadable settings file degrades to defaults while `localState`
 * keeps emitting, and vice versa.
 *
 * [settingsFileReplaced] is read at map time rather than combined in as a third flow. It can only
 * be set by the corruption handler, which runs *while producing* the first `settings` emission, so
 * by the time this transform runs the answer is already final — and combining it would open a race
 * where the first snapshot claims the settings are intact and a second one immediately corrects it.
 */
internal fun userPreferencesFlow(
    settings: Flow<Preferences>,
    local: Flow<Preferences>,
    settingsReplaced: StateFlow<Boolean> = settingsFileReplaced
): Flow<UserPreferences> =
    combine(
        settings.guardedRead("thor_preferences"),
        local.guardedRead("thor_local_state")
    ) { prefs, localPrefs ->
        prefs.preferences.toUserPreferences(
            local = localPrefs.preferences,
            localStateDegraded = localPrefs.degraded
        )
            .copy(settingsLost = prefs.degraded || settingsReplaced.value)
    }

/**
 * One snapshot out of a store, and whether it is the user's or something this file made up.
 *
 * The two cannot be told apart from the [Preferences] alone — an empty store and a store that could
 * not be read look identical — and one of the values in there is the app lock, so "made up" has to
 * survive as far as [UserPreferences.settingsLost].
 */
internal data class StoreRead(val preferences: Preferences, val degraded: Boolean)

/** Retries before a read is written off. Backs off over about half a second in total. */
private const val READ_RETRIES = 3L
private const val READ_RETRY_DELAY_MS = 100L

/**
 * Degrade a store's `.data` to an empty snapshot when the read fails, rather than letting it reach
 * the ~20 places that collect [PreferenceRepository.userPreferences].
 *
 * The `corruptionHandler` on each store above is the primary fix and the one that actually heals
 * the install; this covers what it cannot. It only fires for `CorruptionException` — an
 * unparseable file — so a read that fails for any other IO reason still throws, and a corrupt file
 * the handler could not *replace* (no space, a read-only volume) rethrows the original by design.
 *
 * Retry first, because degrading is **terminal**: `catch` emits once and the upstream is then
 * complete, and none of the collectors re-subscribe — `SecurityViewModel` shares this with
 * `SharingStarted.Eagerly`, which does not restart a finished upstream, and the rest are plain
 * `collect` loops that simply end. So a single transient failure — low storage, an EIO, a read
 * attempted before credential-encrypted storage is unlocked — would pin the whole process to values
 * the user never chose while the file on disk is perfectly intact. Three re-reads cost nothing on a
 * healthy store and are free on a permanently broken one, where the corruption handler has already
 * had its go by the time the first attempt fails.
 *
 * Only [IOException] is swallowed. Anything else, `CancellationException` above all, is rethrown:
 * a cancelled collector must not be handed a fabricated defaults emission on its way out. That
 * distinction is what the tests aim at, which is why this is `internal` rather than private —
 * asserted through [userPreferencesFlow] it would be asserted through `combine`'s own handling of
 * a cancelled child instead.
 */
internal fun Flow<Preferences>.guardedRead(storeName: String): Flow<StoreRead> =
    retryWhen { cause, attempt ->
        (cause is IOException && attempt < READ_RETRIES).also { retrying ->
            if (retrying) delay(READ_RETRY_DELAY_MS * (attempt + 1))
        }
    }
        .map { StoreRead(it, degraded = false) }
        .catch { e ->
            if (e !is IOException) throw e
            Logger.e(TAG, "$storeName could not be read; falling back to the defaults", e)
            emit(StoreRead(emptyPreferences(), degraded = true))
        }

/**
 * Run one `edit` and answer whether it landed, instead of throwing out of a setter nobody catches.
 *
 * Every writer in this file was a bare `edit { }`. `DataStore.edit` throws `IOException` on a full
 * disk, a read-only volume or an interrupted write, and all 33 call sites are in `viewModelScope` —
 * a `SupervisorJob` on `Dispatchers.Main.immediate` with no `CoroutineExceptionHandler`. An
 * uncaught throw there does not fail the toggle; it takes the process down. Turning a switch on
 * with no space left on the device crashed Thor.
 *
 * `IOException` alone is the whole net: `CorruptionException` extends it (verified against
 * `datastore-core`, not assumed), and `CancellationException` does not, so structured concurrency
 * keeps working without an explicit rethrow — a cancelled caller must not be told its write
 * succeeded, and it is not.
 *
 * No retry here, unlike [guardedRead]. `edit` already serialises writes and re-reads the current
 * value inside the transform, so a second attempt repeats the same disk operation against the same
 * full disk. A read can succeed on the next try; this cannot.
 *
 * **[announce] is the one subtle parameter.** Most setters cannot report a failure: they return
 * `Unit` to a fire-and-forget `launch`, so the only way the user hears about it is
 * [PreferenceRepository.settingsWriteFailed], which this latches. The two setters that *do* return
 * their outcome pass `announce = false` — their callers say something better-aimed than the generic
 * notice, and latching as well would tell the user twice about one failure.
 *
 * Not a `CoroutineExceptionHandler` on `viewModelScope`: one line against thirty, but it silences
 * every unrelated exception in the app for the life of the process, and it cannot tell an
 * individual caller whether *its* write landed — which is the entire requirement for those two.
 */
internal suspend fun DataStore<Preferences>.guardedWrite(
    storeName: String,
    announce: Boolean = true,
    failureLatch: MutableStateFlow<Boolean> = writeFailureLatch,
    transform: suspend (MutablePreferences) -> Unit
): Boolean =
    try {
        edit(transform)
        true
    } catch (e: IOException) {
        Logger.e(TAG, "$storeName could not be written; the change was not saved", e)
        if (announce) failureLatch.value = true
        false
    }

/**
 * Pure mapping from already-read [Preferences] snapshots to [UserPreferences].
 * Extracted from the [PreferenceRepositoryImpl.userPreferences] Flow so it is unit-testable
 * on plain JVM (no Android / DataStore access). Every field mirrors the prior inline mapping.
 *
 * The receiver is the backed-up settings store; [local] is the per-install one. Two snapshots
 * rather than one because which file a value came out of is the whole distinction — see
 * [PreferenceRepositoryImpl] and the `localState` store above. [local] defaults to empty so a
 * caller that only cares about settings need not conjure one.
 */
internal fun Preferences.toUserPreferences(
    local: Preferences = emptyPreferences(),
    localStateDegraded: Boolean = false
): UserPreferences {
    val prefs = this

    val sortBy = prefs[Keys.SORT_BY]
        ?.let { runCatching { SortBy.valueOf(it) }.getOrNull() }
        ?: SortBy.NAME

    val sortOrder = prefs[Keys.SORT_ORDER]
        ?.let { runCatching { SortOrder.valueOf(it) }.getOrNull() }
        ?: SortOrder.ASCENDING

    val themeMode = prefs[Keys.THEME_MODE]
        ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
        ?: ThemeMode.SYSTEM

    val privilegeMode = prefs[Keys.PRIVILEGE_MODE]
        ?.let { runCatching { PrivilegeMode.valueOf(it) }.getOrNull() }

    val animationIntensity = prefs[Keys.ANIMATION_INTENSITY]
        ?.let { runCatching { AnimationIntensity.valueOf(it) }.getOrNull() }
        ?: AnimationIntensity.MEDIUM

    // Degrades to HOME for an unknown token, like every other enum here. Worth more than the
    // others: this one is read once, before the first frame, and decides which screen the app
    // opens on — a throw here would be a launch crash rather than a wrong-looking setting.
    val defaultTab = prefs[Keys.DEFAULT_TAB]
        ?.let { runCatching { DefaultTab.valueOf(it) }.getOrNull() }
        ?: DefaultTab.HOME

    val appListIsGrid = prefs[Keys.APP_LIST_IS_GRID] ?: true
    val freezerIsGrid = prefs[Keys.FREEZER_IS_GRID] ?: true
    val appGridDensity = prefs[Keys.APP_GRID_DENSITY]
        ?.let { runCatching { AppGridDensity.valueOf(it) }.getOrNull() }
        ?: AppGridDensity.DEFAULT
    val freezerMode = prefs[Keys.FREEZER_MODE]
        ?.let { runCatching { FreezerMode.valueOf(it) }.getOrNull() }
        ?: FreezerMode.FREEZE

    return UserPreferences(
        appSortBy = sortBy,
        appSortOrder = sortOrder,
        userAppFilter = prefs.appFilterFor(AppListType.USER),
        systemAppFilter = prefs.appFilterFor(AppListType.SYSTEM),
        showAppFingerprints = prefs[Keys.SHOW_APP_FINGERPRINTS] ?: true,
        combinedAppListsEnabled = prefs[Keys.COMBINED_APP_LISTS_ENABLED] ?: false,
        combinedAppFilter = prefs.appFilterFor(AppListType.ALL),
        defaultTab = defaultTab,
        navigationBar = NavigationPreferencesCodec.decode(prefs[Keys.NAVIGATION_BAR]),
        showReinstallAllCard = prefs[Keys.SHOW_REINSTALL_ALL] ?: true,
        showInstallerTile = prefs[Keys.SHOW_INSTALLER_TILE] ?: true,
        showExtensionsTile = prefs[Keys.SHOW_EXTENSIONS_TILE] ?: true,
        themeMode = themeMode,
        fontPreset = FontPreset.fromStorageValue(prefs[Keys.FONT_PRESET]),
        useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: false,
        useAmoled = prefs[Keys.USE_AMOLED] ?: false,
        biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK] ?: false,
        installerAppLockEnabled = prefs[Keys.INSTALLER_APP_LOCK] ?: false,
        preferredPrivilegeMode = privilegeMode,
        selectedRootManagerPackage = if (localStateDegraded) null
            else local[LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE],
        language = prefs[Keys.LANGUAGE],
        bulkFreezerBothAppTypes = prefs[Keys.BULK_FREEZER_BOTH_APP_TYPES] ?: false,
        autoFreezeEnabled = prefs[Keys.AUTO_FREEZE] ?: false,
        freezerMode = freezerMode,
        disableShortcuts = prefs[Keys.DISABLE_SHORTCUTS]
            ?: (prefs[Keys.ADD_FREEZER_TO_LAUNCHER] == false),
        // Only a healthy absent key uses the default; an unreadable choice cannot authorize removal.
        allowSystemAppRemovalFallback = !localStateDegraded &&
            (local[LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK] ?: true),
        // Defaults to false: an unreadable settings file must not silently stop asking before a
        // system freeze.
        skipRoutineFreezeConfirmation =
            prefs[Keys.SKIP_ROUTINE_FREEZE_CONFIRMATION] ?: false,
        // From `local`, never from `prefs`: a `true` in the settings file is either a pre-1.93
        // leftover or a restored one, and both describe a watchlist this install may not have.
        hasShownDisabledAppsPrompt =
            local[LocalKeys.HAS_SHOWN_DISABLED_APPS_PROMPT] ?: false,
        hasShownSupportDeveloperPrompt = prefs[Keys.HAS_SHOWN_SUPPORT_DEVELOPER_PROMPT] ?: false,
        alreadySupportsThor = prefs[Keys.ALREADY_SUPPORTS_THOR] ?: false,
        animationIntensity = animationIntensity,
        appListIsGrid = appListIsGrid,
        freezerIsGrid = freezerIsGrid,
        appGridDensity = appGridDensity,
        extensionsUnlocked = prefs[Keys.EXTENSIONS_UNLOCKED] ?: false,
        extensionConsentAccepted = prefs[Keys.EXTENSION_CONSENT_ACCEPTED] ?: false,
        preferredInstallerPackage = prefs[Keys.PREFERRED_INSTALLER_PACKAGE]?.takeIf(::isUsablePackageName),
        autoReinstallEnabled = prefs[Keys.AUTO_REINSTALL_ENABLED] ?: false,
        autoReinstallInstallerPackage = prefs[Keys.AUTO_REINSTALL_INSTALLER_PACKAGE]
            ?.takeIf(::isUsablePackageName)
            ?.takeUnless { it == Installers.PLAY_STORE },
        grantAllPermissionsOnInstall = prefs[Keys.GRANT_ALL_PERMISSIONS_ON_INSTALL] ?: false,
        allowLegacyApkInstall = prefs[Keys.ALLOW_LEGACY_APK_INSTALL] ?: false,
        exportDirUri = prefs[Keys.EXPORT_DIR_URI],
        appInfoActionsOrder = AppInfoActionId.fromSavedNamesOrDefault(
            prefs[Keys.APP_INFO_ACTIONS_ORDER]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
        ),
        hiddenAppInfoActions = AppInfoActionId.fromSavedHiddenNames(prefs[Keys.HIDDEN_APP_INFO_ACTIONS]),
        appListMultiActionsOrder = MultiAppActionLayout.APP_LIST.fromSavedNamesOrDefault(
            prefs[Keys.APP_LIST_MULTI_ACTIONS_ORDER]?.split(",")
        ),
        hiddenAppListMultiActions = MultiAppActionLayout.APP_LIST.fromSavedHiddenNames(
            prefs[Keys.HIDDEN_APP_LIST_MULTI_ACTIONS]
        ),
        freezerMultiActionsOrder = MultiAppActionLayout.FREEZER.fromSavedNamesOrDefault(
            prefs[Keys.FREEZER_MULTI_ACTIONS_ORDER]?.split(",")
        ),
        hiddenFreezerMultiActions = MultiAppActionLayout.FREEZER.fromSavedHiddenNames(
            prefs[Keys.HIDDEN_FREEZER_MULTI_ACTIONS]
        ),
    )
}

internal fun installerArgFor(prefs: UserPreferences): String =
    if (!prefs.autoReinstallEnabled) "" else " -i ${prefs.autoReinstallInstallerPackage ?: Installers.PLAY_STORE}"
