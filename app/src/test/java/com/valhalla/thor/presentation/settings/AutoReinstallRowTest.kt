// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.settings

import android.app.Application
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.model.PrivilegeExecutionContext
import com.valhalla.thor.domain.model.StagedPackage
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutoReinstallRowTest {

    @get:Rule
    val rule = createComposeRule()

    private class FakeInstallerRepository(
        private val sources: List<InstallerSource>,
    ) : InstallerRepository {
        override suspend fun installerSources(mode: InstallMode, target: FreezerUser?): List<InstallerSource> = sources
        override suspend fun installPackage(
            staged: StagedPackage,
            uri: Uri,
            mode: InstallMode,
            canDowngrade: Boolean,
            grantAllPermissions: Boolean?,
            execution: PrivilegeExecutionContext,
            onInvocationStarted: () -> Unit,
            onInstallSucceeded: () -> Unit,
            bypassLowTargetSdkBlock: Boolean,
            packageLeaseHeldFor: String?,
            allowTestOnly: Boolean,
            options: InstallOptions,
        ) = Unit
    }

    @Test
    fun expandsToShowTargetInstallerWhenEnabledAndUpdatesSelection() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val changeLabel = context.getString(R.string.export_change)
        val playLabel = context.getString(R.string.auto_reinstall_play_store)
        val checked = mutableStateOf(false)
        val selected = mutableStateOf<String?>(null)
        val fakeRepo = FakeInstallerRepository(
            listOf(
                InstallerSource(Installers.PLAY_STORE, playLabel),
                InstallerSource("org.fdroid.fdroid", "F-Droid"),
            )
        )

        rule.setContent {
            MaterialTheme {
                Surface {
                    AutoReinstallRow(
                        checked = checked.value,
                        enabled = true,
                        selectedInstallerPackage = selected.value,
                        highlighted = false,
                        onCheckedChange = { checked.value = it },
                        onSelectInstaller = { selected.value = it },
                        repository = fakeRepo,
                    )
                }
            }
        }

        // Collapsed while Auto Reinstall Apps is off.
        rule.onAllNodesWithText(changeLabel).assertCountEquals(0)

        // Turning it on expands the Play Store target row and Change button.
        checked.value = true
        rule.waitForIdle()
        rule.onNodeWithText(playLabel).assertIsDisplayed()
        rule.onNodeWithText(changeLabel).assertIsDisplayed().performClick()

        // Selecting another installer updates selectedInstallerPackage.
        rule.onNodeWithText("F-Droid").assertIsDisplayed().performClick()
        assertEquals("org.fdroid.fdroid", selected.value)
        rule.onNodeWithText("F-Droid").assertIsDisplayed()
    }
}
