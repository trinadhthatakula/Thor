// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.home

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.presentation.home.components.AppDistributionChart
import com.valhalla.thor.util.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppDistributionChartTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun segmentsAndOthersRowsSelectTheRecordedSource() {
        val store = InstallerSlice("example.store", UiText.DynamicString("Store"), 4)
        val missing = InstallerSlice(Installers.UNKNOWN, UiText.StringResource(R.string.fix_store_installer_none), 1)
        val others = InstallerSlice(null, UiText.StringResource(R.string.others), 1, listOf(missing))
        val label = rule.activity.getString(R.string.others)
        val taps = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                AppDistributionChart(listOf(store, others), { taps.add(it) }, scope = "System")
            }
        }
        rule.onAllNodesWithContentDescription("Store, 4, System")[0].performClick()
        rule.onAllNodesWithContentDescription("$label, 1, System")[0].performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.fix_store_installer_none)).performClick()
        rule.runOnIdle { assertEquals(listOf("example.store", Installers.UNKNOWN), taps) }
    }
}
