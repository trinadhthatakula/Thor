// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.widgets

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.presentation.installer.InstalledSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class AppActionRowAndRiskDialogTest {

    @get:Rule
    val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    @Test
    fun actionTileWidthScalesUpAtLargeFontScales() {
        assertEquals(84.dp, actionTileWidth(1.0f))
        assertTrue(actionTileWidth(1.3f) > 100.dp)
        assertEquals(126.dp, actionTileWidth(1.5f))
        assertEquals(126.dp, actionTileWidth(2.0f))
    }

    @Test
    fun suspendRiskDialogBlocksUnsafeSystemAppsAndWarnsExpertApps() {
        val unsafeSystem = AppInfo(
            appName = "SystemUI",
            packageName = "com.android.systemui",
            isSystem = true,
            bloatRecommendation = "Unsafe",
        )

        rule.setContent {
            MaterialTheme {
                AppRiskDialog(
                    app = unsafeSystem,
                    action = AppRiskAction.Suspend,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        rule.onNodeWithText(str(R.string.suspend_blocked)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.suspend_anyway)).assertDoesNotExist()
        rule.onNodeWithText(str(R.string.yes)).assertDoesNotExist()
    }

    @Test
    fun suspendRiskDialogShowsExpertWarningAndConfirmForExpertSystemApp() {
        val expertSystem = AppInfo(
            appName = "Dialer",
            packageName = "com.android.dialer",
            isSystem = true,
            bloatRecommendation = "Expert",
        )

        rule.setContent {
            MaterialTheme {
                AppRiskDialog(
                    app = expertSystem,
                    action = AppRiskAction.Suspend,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        rule.onNodeWithText(str(R.string.suspend_expert_warning)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.suspend_anyway)).assertIsDisplayed()
    }

    @Test
    fun installedSummarySeparatesThorInstallModeFromRecordedInstaller() {
        rule.setContent {
            MaterialTheme {
                InstalledSummary(
                    mode = InstallMode.ROOT,
                    recordedInstallerPackage = "com.android.vending",
                    labelResolver = object : com.valhalla.thor.domain.repository.InstallerLabelResolver {
                        override fun labelFor(packageName: String): String = "Google Play Store"
                    },
                )
            }
        }

        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.installed_via_mode, str(R.string.install_mode_root))).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.install_recorded_installer, "Google Play Store")).assertIsDisplayed()
    }
}
