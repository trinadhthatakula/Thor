// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.freezer

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.MultiAppAction
import com.valhalla.thor.presentation.navigation.ThorRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FreezerToolbarScopeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val userActive = AppInfo(appName = "Maps", packageName = "test.maps")
    private val userDisabled = AppInfo(appName = "Radio", packageName = "test.radio", enabled = false)
    private val systemActive = AppInfo(appName = "Clock", packageName = "system.clock", isSystem = true)
    private val systemSuspended = AppInfo(appName = "Music", packageName = "system.player", isSystem = true, isSuspended = true)
    private var state by mutableStateOf(
        FreezerUiState(
            freezerApps = listOf(userActive, userDisabled, systemActive, systemSuspended),
            isLoading = false,
            isWanda = true,
            hasShownDisabledAppsPrompt = true,
        )
    )
    private val actions = mutableListOf<MultiAppAction>()

    private fun openFreezer() {
        rule.setContent {
            NavDisplay(
                backStack = rememberNavBackStack(ThorRoute.Freezer),
                entryProvider = entryProvider {
                    entry<ThorRoute.Freezer> {
                        CurrentUserFreezerScreen(
                            modifier = Modifier,
                            state = state,
                            sharedTransitionScope = null,
                            onAppAction = {},
                            onMultiAppAction = { actions += it },
                            onNavigateToQueue = {},
                            userPicker = {},
                        )
                    }
                },
            )
        }
    }

    @Test
    fun freezeAndUnfreezeUseOnlyTheDisplayedTypeAndSearchResults() {
        openFreezer()
        val freeze = rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_freeze))
        val unfreeze = rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_unfreeze))

        fun assertTargets(active: List<AppInfo>, frozen: List<AppInfo>) {
            if (active.isEmpty()) freeze.assertIsNotEnabled() else {
                freeze.performClick()
                rule.runOnIdle {
                    assertEquals(MultiAppAction.Freeze(active, state.freezerMode == FreezerMode.SUSPEND), actions.single())
                    actions.clear()
                }
            }
            if (frozen.isEmpty()) unfreeze.assertIsNotEnabled() else {
                unfreeze.performClick()
                rule.runOnIdle {
                    assertEquals(MultiAppAction.UnFreeze(frozen), actions.single())
                    actions.clear()
                }
            }
        }

        assertTargets(listOf(userActive), listOf(userDisabled))
        rule.runOnIdle { state = state.copy(bulkFreezerBothAppTypes = true) }
        assertTargets(listOf(systemActive, userActive), listOf(systemSuspended, userDisabled))
        rule.runOnIdle { state = state.copy(searchQuery = "MUSIC") }
        assertTargets(emptyList(), listOf(systemSuspended))
        rule.runOnIdle { state = state.copy(searchQuery = "", bulkFreezerBothAppTypes = false) }
        rule.runOnIdle { state = state.copy(appListType = AppListType.SYSTEM, isGrid = false) }
        assertTargets(listOf(systemActive), listOf(systemSuspended))
        rule.runOnIdle {
            state = state.copy(combinedAppListsEnabled = true, appListType = AppListType.ALL, freezerMode = FreezerMode.SUSPEND)
        }
        assertTargets(listOf(systemActive, userActive), listOf(systemSuspended, userDisabled))
        rule.runOnIdle { state = state.copy(searchQuery = "MUSIC") }
        assertTargets(emptyList(), listOf(systemSuspended))
        rule.runOnIdle { state = state.copy(searchQuery = "test.maps") }
        assertTargets(listOf(userActive), emptyList())
        rule.runOnIdle { state = state.copy(searchQuery = "no match") }
        assertTargets(emptyList(), emptyList())
    }

    @Test
    fun multiSelectToolbarDispatchesOnlyVisibleSelectedApps() {
        state = state.copy(
            bulkFreezerBothAppTypes = true,
            multiSelection = setOf(userActive.packageName, systemActive.packageName),
        )
        openFreezer()
        rule.onNodeWithTag("freezer_multi_action_FREEZE").performClick()
        rule.runOnIdle { assertEquals(MultiAppAction.Freeze(listOf(userActive)), actions.single()) }
    }
}
