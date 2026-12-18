// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.freezer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.ScopedFreezerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class FreezerDisplayStateTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun deriveFreezerDisplayStateTrimsSearchAndAppliesBulkTypeScope() {
        val activeUser = AppInfo(appName = "Alpha", packageName = "com.example.alpha", enabled = true, isSystem = false)
        val frozenSystem = AppInfo(appName = "Beta", packageName = "com.android.beta", enabled = false, isSystem = true)
        val unwatchlistedDisabled = AppInfo(appName = "Gamma", packageName = "com.example.gamma", enabled = false, isSystem = false)

        val state = FreezerUiState(
            freezerApps = listOf(activeUser, frozenSystem),
            allInstalledApps = listOf(activeUser, frozenSystem, unwatchlistedDisabled),
            freezerPackageNames = setOf("com.example.alpha", "com.android.beta"),
            searchQuery = "  beta ",
            appListType = AppListType.USER,
            bulkFreezerBothAppTypes = true,
            freezerMode = FreezerMode.FREEZE,
        )

        val display = deriveFreezerDisplayState(state)
        assertEquals(listOf("com.android.beta"), display.matchingApps.map { it.packageName })
        assertTrue(display.displayedApps.isEmpty())
        assertEquals(listOf("com.android.beta"), display.appsToUnfreeze.map { it.packageName })
        assertEquals(listOf("com.example.gamma"), display.disabledAppsNotInFreezer.map { it.packageName })
    }

    @Test
    fun overlaySaverRoundTripsProfileEditorStateCleanly() {
        val original = FreezerSheetOverlay.ProfileEditor(
            profileId = 42L,
            seed = setOf("com.a", "com.b"),
            returnsToList = true,
            session = 7,
        )
        val scope = SaverScope { true }
        val saved = with(FreezerSheetOverlaySaver) { scope.save(original) }!!
        val restored = FreezerSheetOverlaySaver.restore(saved)
        assertEquals(original, restored)
    }

    @Test
    fun scopedFreezerAddSheetRevealsPackageNamesAndTrimsSearchQuery() {
        val dupA = ScopedFreezerApp(
            packageName = "com.example.dup.one",
            label = "Authenticator",
            isSystem = false,
            isDisabled = false,
            isSuspended = false,
            canFreeze = true,
            canRestore = true,
        )
        val dupB = ScopedFreezerApp(
            packageName = "com.example.dup.two",
            label = "Authenticator",
            isSystem = false,
            isDisabled = false,
            isSuspended = false,
            canFreeze = true,
            canRestore = true,
        )

        rule.setContent {
            MaterialTheme {
                ScopedFreezerAddSheet(
                    userName = "Work Profile",
                    state = CrossUserFreezerState(apps = listOf(dupA, dupB)),
                    onDismiss = {},
                    onApp = {},
                )
            }
        }

        rule.onNodeWithText("com.example.dup.one").assertExists()
        rule.onNodeWithText("com.example.dup.two").assertExists()

        rule.onNode(hasSetTextAction()).performTextInput("dup.two ")
        rule.waitForIdle()

        rule.onNodeWithText("com.example.dup.two").assertExists()
        rule.onNodeWithText("com.example.dup.one").assertDoesNotExist()
    }
}
