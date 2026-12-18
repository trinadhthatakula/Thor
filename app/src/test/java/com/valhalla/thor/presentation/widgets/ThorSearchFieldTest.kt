// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.widgets

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.matchesSearchQuery
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class ThorSearchFieldTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun delayedUpstreamQueryEchoDoesNotOverwriteNewerTypedCharacters() {
        var latestQuery by mutableStateOf("")
        var clearTrigger by mutableIntStateOf(0)

        rule.setContent {
            var delayedEcho by remember { mutableStateOf("") }
            LaunchedEffect(latestQuery) {
                if (latestQuery.isNotEmpty()) {
                    delay(40)
                }
                delayedEcho = latestQuery
            }
            MaterialTheme {
                ThorSearchField(
                    query = delayedEcho,
                    onQueryChange = { latestQuery = it },
                    placeholder = "Search apps",
                    onSearch = {},
                    clearTrigger = clearTrigger,
                )
            }
        }

        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("c")
        field.performTextInput("h")
        field.performTextInput("r")
        field.performTextInput("ome")

        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()

        assertEquals("chrome", latestQuery)
        rule.onNodeWithText("chrome").assertExists()

        // Explicit clear button clears both visible input and upstream state cleanly.
        rule.onNodeWithContentDescription("Clear").performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()

        assertEquals("", latestQuery)
        rule.onNodeWithText("Search apps").assertExists()

        // Clear trigger resets external state without dropping subsequent input.
        field.performTextInput("thor")
        rule.waitForIdle()
        clearTrigger++
        latestQuery = ""
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        rule.onNodeWithText("Search apps").assertExists()
    }

    @Test
    fun matchesSearchQueryTrimsLeadingAndTrailingWhitespaceForNameAndPackage() {
        val app = AppInfo(appName = "Thor", packageName = "com.valhalla.thor")
        assertTrue(app.matchesSearchQuery("Thor "))
        assertTrue(app.matchesSearchQuery("  thor  "))
        assertTrue(app.matchesSearchQuery(" valhalla.thor "))
        assertFalse(app.matchesSearchQuery("notpresent "))
    }

    @Test
    fun formatGridAppLabelDistinguishesLongPackageNamesWhileKeepingLeafName() {
        val first = formatGridAppLabel(
            appName = null,
            packageName = "com.vendor.security.authenticator.personal",
            unknownLabel = "Unknown",
        )
        val second = formatGridAppLabel(
            appName = null,
            packageName = "com.vendor.security.authenticator.work",
            unknownLabel = "Unknown",
        )
        assertTrue(first.contains("personal"))
        assertTrue(second.contains("work"))
        assertTrue(first != second)
    }

    @Test
    fun appSearchBarEnablesBackClearImmediatelyBeforeUpstreamQueryEchoes() {
        var latestQuery = ""
        val dispatcherOwner = androidx.activity.compose.LocalOnBackPressedDispatcherOwner

        rule.setContent {
            val owner = dispatcherOwner.current!!
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    AppSearchBar(
                        query = "",
                        onQueryChange = { latestQuery = it },
                    )
                    androidx.compose.material3.Button(onClick = {
                        owner.onBackPressedDispatcher.onBackPressed()
                    }) {
                        androidx.compose.material3.Text("Dispatch Back")
                    }
                }
            }
        }

        rule.onNode(hasSetTextAction()).performTextInput("a")
        rule.waitForIdle()
        assertEquals("a", latestQuery)

        // Upstream `query` is still "", yet BackHandler is already enabled from typed input.
        rule.onNodeWithText("Dispatch Back").performClick()
        rule.waitForIdle()
        assertEquals("", latestQuery)
        rule.onNodeWithText("Search apps…").assertExists()
    }
}
