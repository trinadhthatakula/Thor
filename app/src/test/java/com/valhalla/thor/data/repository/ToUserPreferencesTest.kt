// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.valhalla.thor.data.repository.PreferenceRepositoryImpl.Keys
import com.valhalla.thor.data.repository.PreferenceRepositoryImpl.LocalKeys
import com.valhalla.thor.domain.model.AppFilterPreferences
import com.valhalla.thor.domain.model.DefaultTab
import com.valhalla.thor.domain.model.FilterType
import com.valhalla.thor.domain.model.FontPreset
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.SortBy
import com.valhalla.thor.domain.model.SortOrder
import com.valhalla.thor.domain.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `Preferences` -> `UserPreferences` mapping, and specifically **which file each value is
 * allowed to come out of**.
 *
 * Thor keeps two Preferences stores because exactly one of them is in the Auto Backup allowlist.
 * Settings restore; facts about the un-backed-up database must not, or they arrive describing state
 * that did not come with them. That distinction is invisible at the call site — both sides are just
 * a `Preferences` — so it is pinned here.
 */
class ToUserPreferencesTest {

    @Test
    fun `shortcuts default on while explicit legacy opt out survives upgrade`() {
        assertFalse(com.valhalla.thor.domain.model.UserPreferences().disableShortcuts)
        assertFalse(emptyPreferences().toUserPreferences().disableShortcuts)
        assertFalse(preferencesOf(Keys.ADD_FREEZER_TO_LAUNCHER to true).toUserPreferences().disableShortcuts)
        assertTrue(preferencesOf(Keys.ADD_FREEZER_TO_LAUNCHER to false).toUserPreferences().disableShortcuts)

        // Once the new switch is saved, its value wins over the retired positive setting.
        assertTrue(preferencesOf(
            Keys.ADD_FREEZER_TO_LAUNCHER to true,
            Keys.DISABLE_SHORTCUTS to true,
        ).toUserPreferences().disableShortcuts)
        assertFalse(preferencesOf(
            Keys.ADD_FREEZER_TO_LAUNCHER to false,
            Keys.DISABLE_SHORTCUTS to false,
        ).toUserPreferences().disableShortcuts)
    }

    @Test
    fun `no root manager shortcut is selected by default`() {
        assertNull(com.valhalla.thor.domain.model.UserPreferences().selectedRootManagerPackage)
        assertNull(emptyPreferences().toUserPreferences().selectedRootManagerPackage)
    }

    @Test
    fun `root manager shortcut comes from local state without selecting root mode`() {
        val local = preferencesOf(LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE to "random.manager.package")
        val settings = preferencesOf(Keys.PRIVILEGE_MODE to PrivilegeMode.SHIZUKU.name)

        val prefs = settings.toUserPreferences(local)

        assertEquals("random.manager.package", prefs.selectedRootManagerPackage)
        assertEquals(PrivilegeMode.SHIZUKU, prefs.preferredPrivilegeMode)
    }

    @Test
    fun `restored settings cannot supply or replace a root manager shortcut`() {
        val restored = preferencesOf(LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE to "other.device.manager")
        val local = preferencesOf(LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE to "this.device.manager")

        assertNull(restored.toUserPreferences().selectedRootManagerPackage)
        assertEquals("this.device.manager", restored.toUserPreferences(local).selectedRootManagerPackage)
    }

    @Test
    fun `degraded and recovered local state cannot retain a root manager shortcut`() {
        val local = preferencesOf(LocalKeys.SELECTED_ROOT_MANAGER_PACKAGE to "random.manager.package")

        assertNull(
            emptyPreferences().toUserPreferences(local, localStateDegraded = true)
                .selectedRootManagerPackage,
        )
        assertNull(
            emptyPreferences().toUserPreferences(recoveredLocalPreferences())
                .selectedRootManagerPackage,
        )
    }

    @Test
    fun `system app removal fallback defaults on for existing and new installs without a saved choice`() {
        assertTrue(emptyPreferences().toUserPreferences().allowSystemAppRemovalFallback)
        assertTrue(com.valhalla.thor.domain.model.UserPreferences().allowSystemAppRemovalFallback)
        val existingSettings = preferencesOf(Keys.LEGACY_DISABLED_APPS_PROMPT to true)
        assertTrue(existingSettings.toUserPreferences().allowSystemAppRemovalFallback)
    }

    @Test
    fun `explicit system app removal opt out remains off on subsequent reads`() {
        val savedOff = preferencesOf(LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK to false)
        repeat(3) {
            assertFalse(emptyPreferences().toUserPreferences(savedOff).allowSystemAppRemovalFallback)
        }
        val savedOn = preferencesOf(LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK to true)
        assertTrue(emptyPreferences().toUserPreferences(savedOn).allowSystemAppRemovalFallback)
    }

    @Test
    fun `restored settings cannot overwrite the device local removal choice`() {
        val restoredOn = preferencesOf(LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK to true)
        val savedOff = preferencesOf(LocalKeys.ALLOW_SYSTEM_APP_REMOVAL_FALLBACK to false)
        assertFalse(restoredOn.toUserPreferences(savedOff).allowSystemAppRemovalFallback)
    }

    /**
     * The bug this split exists for.
     *
     * `has_shown_disabled_apps_prompt` means "we already offered to import the frozen apps we
     * found", which is a claim about the freezer watchlist. The watchlist lives in the Room
     * database and is deliberately excluded from backup; the settings file is not. Reinstall Thor
     * onto the same device — where `pm disable` survived the uninstall, so apps really are still
     * frozen — and the restored flag switched off the one prompt built to rebuild the watchlist,
     * with nothing said. A value in the settings snapshot must therefore never reach this field,
     * whether it got there by restore or by predating the move.
     */
    @Test
    fun `a restored prompt flag in the settings file is not read`() {
        val restored = preferencesOf(Keys.LEGACY_DISABLED_APPS_PROMPT to true)

        assertFalse(
            "the settings file is the backed-up one — its copy is exactly the stale value",
            restored.toUserPreferences().hasShownDisabledAppsPrompt
        )
        assertFalse(
            "and an empty local store does not change that",
            restored.toUserPreferences(emptyPreferences()).hasShownDisabledAppsPrompt
        )
    }

    @Test
    fun `the prompt flag is read from the per-install store`() {
        val local = preferencesOf(LocalKeys.HAS_SHOWN_DISABLED_APPS_PROMPT to true)

        assertTrue(emptyPreferences().toUserPreferences(local).hasShownDisabledAppsPrompt)
    }

    /**
     * The two stores use the *same* key name, since only the file changed. That makes a
     * copy-paste between them silent rather than a compile error, so the fact that each side reads
     * only its own file is worth stating both ways round.
     */
    @Test
    fun `neither store can answer for the other`() {
        val settingsOnly = preferencesOf(Keys.LEGACY_DISABLED_APPS_PROMPT to true)
        val localOnly = preferencesOf(LocalKeys.HAS_SHOWN_DISABLED_APPS_PROMPT to true)

        assertFalse(settingsOnly.toUserPreferences(emptyPreferences()).hasShownDisabledAppsPrompt)
        assertTrue(settingsOnly.toUserPreferences(localOnly).hasShownDisabledAppsPrompt)
    }

    /** Everything else still comes from the settings file, and an absent local store is not fatal. */
    @Test
    fun `settings are unaffected by the split`() {
        val settings = preferencesOf(
            Keys.SORT_BY to SortBy.SIZE.name,
            Keys.SORT_ORDER to SortOrder.DESCENDING.name,
            Keys.FILTER_TYPE to "STATE",
            Keys.THEME_MODE to ThemeMode.DARK.name,
            Keys.BIOMETRIC_LOCK to true,
            Keys.HAS_SHOWN_SUPPORT_DEVELOPER_PROMPT to true
        )

        val prefs = settings.toUserPreferences()

        assertEquals(SortBy.SIZE, prefs.appSortBy)
        assertEquals(SortOrder.DESCENDING, prefs.appSortOrder)
        assertEquals(AppFilterPreferences(FilterType.State), prefs.userAppFilter)
        assertEquals(AppFilterPreferences(FilterType.State), prefs.systemAppFilter)
        assertEquals(ThemeMode.DARK, prefs.themeMode)
        assertTrue(prefs.biometricLockEnabled)
        // The other "have we asked?" flag stays put on purpose: it describes the *user*, not the
        // database, so restoring it onto a new install is the correct behaviour.
        assertTrue(prefs.hasShownSupportDeveloperPrompt)
    }

    /** An install that has written nothing yet must read as the documented defaults, not crash. */
    @Test
    fun `an empty pair of stores gives the defaults`() {
        val prefs = emptyPreferences().toUserPreferences(emptyPreferences())

        assertEquals(SortBy.NAME, prefs.appSortBy)
        assertEquals(SortOrder.ASCENDING, prefs.appSortOrder)
        assertEquals(AppFilterPreferences(), prefs.userAppFilter)
        assertEquals(AppFilterPreferences(), prefs.systemAppFilter)
        assertEquals(ThemeMode.SYSTEM, prefs.themeMode)
        assertEquals(FontPreset.ASGARD, prefs.fontPreset)
        assertEquals(DefaultTab.HOME, prefs.defaultTab)
        assertFalse(prefs.hasShownDisabledAppsPrompt)
        assertFalse(prefs.biometricLockEnabled)
        assertFalse(prefs.allowLegacyApkInstall)
    }

    @Test
    fun `font presets restore from stable tokens in the settings store`() {
        for ((token, preset) in mapOf("asgard" to FontPreset.ASGARD, "system" to FontPreset.SYSTEM)) {
            assertEquals(token, preset.storageValue)
            assertEquals(
                preset,
                preferencesOf(Keys.FONT_PRESET to token).toUserPreferences().fontPreset,
            )
        }
        // Appearance is a user setting: a value in the per-install store must not override it.
        assertEquals(
            FontPreset.ASGARD,
            emptyPreferences().toUserPreferences(
                preferencesOf(Keys.FONT_PRESET to "system"),
            ).fontPreset,
        )
    }

    @Test
    fun `unknown font preset preserves the existing appearance`() {
        for (token in listOf("", "future-preset")) {
            assertEquals(
                FontPreset.ASGARD,
                preferencesOf(Keys.FONT_PRESET to token).toUserPreferences().fontPreset,
            )
        }
    }

    @Test
    fun `legacy APK install consent is restored from settings and defaults closed`() {
        assertFalse(emptyPreferences().toUserPreferences().allowLegacyApkInstall)

        val settings = preferencesOf(Keys.ALLOW_LEGACY_APK_INSTALL to true)

        assertTrue(settings.toUserPreferences().allowLegacyApkInstall)
    }

    @Test
    fun `support declaration restores from user settings rather than per-install state`() {
        val supporter = preferencesOf(Keys.ALREADY_SUPPORTS_THOR to true)

        assertFalse(emptyPreferences().toUserPreferences().alreadySupportsThor)
        assertTrue(supporter.toUserPreferences().alreadySupportsThor)
        assertFalse(emptyPreferences().toUserPreferences(supporter).alreadySupportsThor)
    }

    /** Every entry round-trips, so a rename of one is caught here rather than on a user's device. */
    @Test
    fun `each default tab survives the write-read round trip`() {
        for (tab in DefaultTab.entries) {
            val settings = preferencesOf(Keys.DEFAULT_TAB to tab.name)

            assertEquals(tab, settings.toUserPreferences().defaultTab)
        }
    }

    /**
     * Downgrade safety, and worth more here than for the other enums in this file.
     *
     * This value is read once, before the first frame, and decides which screen the app opens on: a
     * settings file written by a newer Thor — or restored from one by Auto Backup — must degrade to
     * Home rather than throw, because a throw on this path is a launch crash, not a wrong-looking
     * setting.
     */
    @Test
    fun `an unknown default tab degrades to Home`() {
        val fromTheFuture = preferencesOf(Keys.DEFAULT_TAB to "EXTENSIONS")

        assertEquals(DefaultTab.HOME, fromTheFuture.toUserPreferences().defaultTab)
    }

    @Test
    fun `default action order and visibility are present on empty stores`() {
        val prefs = emptyPreferences().toUserPreferences()

        assertEquals(com.valhalla.thor.domain.model.AppInfoActionId.DEFAULT_ORDER, prefs.appInfoActionsOrder)
        assertTrue(prefs.hiddenAppInfoActions.isEmpty())
    }

    @Test
    fun `custom action order and hidden set are correctly parsed`() {
        val settings = preferencesOf(
            Keys.APP_INFO_ACTIONS_ORDER to "SETTINGS,OPEN,CLEAR_CACHE",
            Keys.HIDDEN_APP_INFO_ACTIONS to setOf("CLEAR_DATA", "UNINSTALL")
        )

        val prefs = settings.toUserPreferences()

        // First 3 should match custom order, rest appended in default order
        assertEquals(com.valhalla.thor.domain.model.AppInfoActionId.SETTINGS, prefs.appInfoActionsOrder[0])
        assertEquals(com.valhalla.thor.domain.model.AppInfoActionId.OPEN, prefs.appInfoActionsOrder[1])
        assertEquals(com.valhalla.thor.domain.model.AppInfoActionId.CLEAR_CACHE, prefs.appInfoActionsOrder[2])
        assertEquals(com.valhalla.thor.domain.model.AppInfoActionId.entries.size, prefs.appInfoActionsOrder.size)

        assertEquals(
            setOf(
                com.valhalla.thor.domain.model.AppInfoActionId.CLEAR_DATA,
                com.valhalla.thor.domain.model.AppInfoActionId.UNINSTALL
            ),
            prefs.hiddenAppInfoActions
        )
    }

    @Test
    fun `autoReinstallInstallerPackage maps valid stores and canonicalizes Play Store or invalid values to null`() {
        assertNull(emptyPreferences().toUserPreferences().autoReinstallInstallerPackage)
        assertNull(
            preferencesOf(Keys.AUTO_REINSTALL_INSTALLER_PACKAGE to "com.android.vending")
                .toUserPreferences()
                .autoReinstallInstallerPackage
        )
        assertNull(
            preferencesOf(Keys.AUTO_REINSTALL_INSTALLER_PACKAGE to "bad package;id")
                .toUserPreferences()
                .autoReinstallInstallerPackage
        )
        assertEquals(
            "org.fdroid.fdroid",
            preferencesOf(Keys.AUTO_REINSTALL_INSTALLER_PACKAGE to "org.fdroid.fdroid")
                .toUserPreferences()
                .autoReinstallInstallerPackage
        )
    }
}
