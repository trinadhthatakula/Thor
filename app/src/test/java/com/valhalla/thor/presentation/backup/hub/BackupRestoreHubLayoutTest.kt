// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.backup.hub

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.R
import com.valhalla.thor.domain.repository.BackupArchiveKind
import com.valhalla.thor.domain.repository.BackupArchiveItem
import com.valhalla.thor.presentation.theme.ThorTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class BackupRestoreHubLayoutTest {

    @get:Rule
    val rule = createComposeRule()

    private fun str(id: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id)

    private fun assertNoVisualTruncation(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse("Overflow width in '$text'", layout.didOverflowWidth)
        assertFalse("Visual overflow in '$text'", layout.hasVisualOverflow)
    }

    @Test
    fun heroActionCardsStackWithoutTruncatingTitlesAtLargeFontScaleAndNarrowWidth() {
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
            ) {
                MaterialTheme {
                    Box(Modifier.width(320.dp)) {
                        HeroActionCards(onBackupClick = {}, onRestoreClick = {})
                    }
                }
            }
        }

        val backupTitle = str(R.string.backup_hub_hero_backup_title)
        val restoreTitle = str(R.string.backup_hub_hero_restore_title)
        val backupBounds = rule.onNodeWithText(backupTitle, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val restoreBounds = rule.onNodeWithText(restoreTitle, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertTrue("Expected vertical stack on narrow 1.5x layout", restoreBounds.top >= backupBounds.bottom)
        assertNoVisualTruncation(backupTitle)
        assertNoVisualTruncation(restoreTitle)
    }

    @Test
    fun installerOnlyArchiveCardRendersInstallerOnlyBadgeAndInstallButton() {
        val item = BackupArchiveItem(
            id = 1L,
            uriString = "content://backups/sample.thorbak",
            displayName = "sample-installer-only.thorbak",
            appName = "Sample",
            packageName = "com.example.sample",
            sizeBytes = 2048L,
            dateModifiedEpochSec = 1_700_000_000L,
            kind = BackupArchiveKind.DATA_BACKUP,
            extension = "thorbak",
            isInstallerOnly = true,
        )

        rule.setContent {
            MaterialTheme {
                ArchiveItemCard(
                    item = item,
                    onRestore = {},
                    onShare = {},
                    onDelete = {},
                )
            }
        }

        rule.onNodeWithText(str(R.string.backup_hub_badge_installer_only)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.install_action_install)).assertIsDisplayed()
    }

    @Test
    fun lightThemeMaterialSnackbarRendersMessageActionAndDismissControl() {
        rule.setContent {
            ThorTheme(darkTheme = false, dynamicColor = false) {
                val hostState = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    hostState.showSnackbar(
                        message = "Uninstalled Example",
                        actionLabel = "Support",
                        withDismissAction = true,
                        duration = SnackbarDuration.Indefinite,
                    )
                }
                SnackbarHost(hostState = hostState) { data ->
                    Snackbar(snackbarData = data)
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithText("Uninstalled Example").assertIsDisplayed()
        rule.onNodeWithText("Support").assertIsDisplayed()
        rule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
    }
}
