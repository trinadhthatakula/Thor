// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import com.valhalla.thor.presentation.settings.SupportPromptCoordinator
import com.valhalla.thor.presentation.settings.SupportDeveloperHelper
import org.koin.compose.koinInject
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.ArchiveRestoreRefusal
import com.valhalla.thor.domain.model.ArchiveRestoreWarning
import com.valhalla.thor.domain.model.DataClassSize
import com.valhalla.thor.presentation.common.RequestNotificationsWhenJobStarts
import com.valhalla.thor.presentation.utils.ApkFingerprint
import com.valhalla.thor.presentation.utils.ApkVersionText
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel

private const val SUCCESS_LINGER_MS = 3_000L

@StringRes
private fun refusalLabel(refusal: ArchiveRestoreRefusal): Int = when (refusal) {
    ArchiveRestoreRefusal.SIGNER_MISMATCH -> R.string.restore_refused_signer_mismatch
    ArchiveRestoreRefusal.SIGNER_UNVERIFIABLE -> R.string.restore_refused_signer_unverifiable
    ArchiveRestoreRefusal.DATA_ONLY_AND_APP_ABSENT -> R.string.restore_refused_app_absent
    ArchiveRestoreRefusal.CLASS_NOT_IN_ARCHIVE -> R.string.restore_refused_class_missing
    ArchiveRestoreRefusal.NOTHING_SELECTED -> R.string.restore_refused_nothing_selected
    ArchiveRestoreRefusal.SCHEMA_TOO_NEW -> R.string.restore_refused_schema_too_new
    ArchiveRestoreRefusal.INVALID_SCHEMA_VERSION -> R.string.restore_refused_invalid_schema_version
    ArchiveRestoreRefusal.INVALID_PACKAGE_NAME -> R.string.restore_refused_invalid_package_name
    ArchiveRestoreRefusal.INVALID_USER_ID -> R.string.restore_refused_invalid_user_id
}

@StringRes
private fun warningLabel(warning: ArchiveRestoreWarning): Int = when (warning) {
    ArchiveRestoreWarning.INSTALLED_VERSION_OLDER -> R.string.restore_warning_version_older
    ArchiveRestoreWarning.CE_WITHOUT_DE -> R.string.restore_warning_ce_without_de
}

/**
 * The `R` half of [ArchiveRestoreMessage], kept here beside [refusalLabel] and [warningLabel] so
 * `ArchiveRestoreViewModel` holds no Android resource ids and stays JVM-testable.
 *
 * Two arms, because the sheet draws two kinds of sentence: one this feature wrote and translates, and
 * one produced below it that arrives already worded. The distinction is deliberate rather than a
 * fallback — see [ArchiveRestoreMessage].
 */
@Composable
private fun messageText(message: ArchiveRestoreMessage): String = when (message) {
    is ArchiveRestoreMessage.FromBelow -> message.text
    is ArchiveRestoreMessage.Known -> stringResource(reasonLabel(message.reason))
}

@StringRes
private fun reasonLabel(reason: ArchiveRestoreReason): Int = when (reason) {
    ArchiveRestoreReason.FILE_UNREADABLE -> R.string.restore_error_unreadable_file
    ArchiveRestoreReason.NOT_AN_ARCHIVE -> R.string.restore_error_not_an_archive
    ArchiveRestoreReason.WRONG_PASSPHRASE -> R.string.restore_error_wrong_passphrase
    ArchiveRestoreReason.UNLOCK_CHECK_FAILED -> R.string.restore_error_unlock_check_failed
    ArchiveRestoreReason.AUTHENTICATION_FAILED -> R.string.restore_error_authentication_failed
    // The two that are interpolated into `restore_failed` ("Restore failed: %1$s") rather than drawn
    // on their own, which is why neither is capitalised or stopped.
    ArchiveRestoreReason.PASSPHRASE_LOST -> R.string.restore_failed_passphrase_lost
    ArchiveRestoreReason.SALT_UNREADABLE -> R.string.restore_failed_salt_unreadable
}

/**
 * §10's restore entry point.
 *
 * A [ModalBottomSheet], and the sibling of [AppBackupSheet] rather than a screen: the two halves of
 * one feature were a sheet and a full-screen route, so backing up an app kept the user where they
 * were while restoring one navigated them into the Settings tab and back out again. It is hosted at
 * `MainScreen`'s overlay level, over whatever tab is showing, for the same reason the backup sheet is
 * hosted at its call site — a restore outlives the surface that started it, and the notification tap
 * that brings the user back must be able to put it in front of them from any tab.
 *
 * @param uriString null when the user arrived from Settings and has yet to pick a file. Not defaulted:
 *   a defaulted parameter here would let a call site silently forget the VIEW-delivered URI, and the
 *   only symptom would be a sheet that always asks for a file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchiveRestoreSheet(uriString: String?, onDismiss: () -> Unit) {
    // Scoped to this composable, which is now the same shape `AppBackupSheet` is and for the same
    // reason. This used to be a `NavEntry` for `ThorRoute.ArchiveRestore`, whose store was created
    // when the route was pushed, cleared when it was popped, and keyed by the route's own
    // `uriString` — so the default owner was already per-archive and per-visit. As a sheet it is a
    // conditional composable in `MainScreen`'s overlay `Box`, a sibling of `NavDisplay` with no
    // `NavEntry` decorator in scope, so the default owner is the host **Activity**: its store lives
    // as long as the process, and the next archive's sheet would get the previous archive's view
    // model back, with its parsed header, its unlocked key and its ticked confirmation still in
    // place. (An earlier version of this comment said "that tab's entry". Wrong owner — the tab roots
    // are never popped either, so the lifetime it described is the same one, but the reason a reader
    // would go looking for it is not.)
    //
    // What this costs is bounded, and it is worth stating because the reasoning ran the other way
    // while this was a screen. Losing the view model on dismiss drops an unlock — 210,000 PBKDF2
    // iterations — but the controls that would ask for it again are all inside
    // `if (state.refusal == null && !state.running)`, so a sheet reopened over a *live* restore
    // renders the header and the progress bar and never asks: `watchForExistingJob` re-attaches to
    // the job, exactly as `runningJobFor` did before.
    val viewModel = koinViewModel<ArchiveRestoreViewModel>(
        viewModelStoreOwner = rememberViewModelStoreOwner()
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val supportCoordinator = koinInject<SupportPromptCoordinator>()
    val support by supportCoordinator.state.collectAsStateWithLifecycle()
    var showSupport by remember(uriString) { mutableStateOf(false) }
    // Keyed on `uriString`, not bare: the sheet stays composed across a change of archive delivered
    // from outside (a second `.thorbak` opened while it is up), and `open()` clears every field it
    // owns but cannot reach this one — the same defect the picker callback below documents.
    val passphraseState = remember(uriString) { TextFieldState() }

    LaunchedEffect(uriString) { uriString?.let(viewModel::open) }

    // A restore that runs with notifications off is worse off than a backup: it rewrites an app's
    // data, and the only report that it finished — or failed partway — is the one this permission
    // gates. Asked on the transition, so a refused or replaced enqueue never prompts.
    RequestNotificationsWhenJobStarts(jobActive = state.running || state.queued)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // No takePersistableUriPermission: OpenDocument's grant lasts for this task, which is all the
        // worker needs, and asking for persistence Thor never uses would be a permission held for
        // nothing.
        if (uri != null) {
            // The previous file's answers are not this file's. `open()` says exactly that and clears
            // every field it owns, but this one is composition state it cannot reach, so the prompt
            // came back pre-filled with the *previous* archive's text — masked, so indistinguishable
            // from something the user typed here — with Unlock already enabled, and spent a full
            // 210,000-iteration derivation to answer "wrong passphrase". Unconditional on purpose:
            // `open()` returns early for an unchanged URI, so re-picking the same file clears the
            // field too, which is the same "start this file again" the rest of that path means.
            passphraseState.edit { replace(0, length, "") }
            viewModel.open(uri.toString())
        }
    }

    if (showSupport) {
        SupportDeveloperHelper(onDismiss = {
            viewModel.dismissResult()
            onDismiss()
        })
        return
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // No partial detent, unlike `AppBackupSheet`'s default state. This sheet's tall frame is a
        // form of up to a dozen controls that ends in a destructive button, and the two rows a user
        // has to reach before pressing it — *Replaces what the app has now* and the unlock — are the
        // last two. A half-height sheet would show the archive's header and hide the consent.
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Expanded, SheetValue.Hidden)
        ),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 48.dp, topEnd = 48.dp),
        tonalElevation = 0.dp
    ) {
        RestoreSheetBody(
            state = state,
            viewModel = viewModel,
            passphraseState = passphraseState,
            // */* rather than THORBAK_MIME: providers report a .thorbak as octet-stream, zip or
            // nothing at all depending on which one is answering, and a narrow filter greys out the
            // file the user is looking straight at.
            onPickFile = { picker.launch(arrayOf("*/*")) },
            onDismiss = onDismiss,
            onSupport = if (state.canOfferSupport && support.canInvite) {
                { if (supportCoordinator.state.value.canInvite) showSupport = true }
            } else null,
        )
    }
}

/**
 * Everything inside the sheet.
 *
 * Split out from [ArchiveRestoreSheet] rather than nested in it so that the sheet's own chrome — the
 * detents, the shape, the dismissal — reads as five lines instead of being the outermost of eight
 * indents. The view model is passed down rather than resolved again here: `koinViewModel` at a second
 * call site would build a second one against whichever owner is nearest, which is the whole thing the
 * scoping comment above is about.
 *
 * @param onPickFile opens the SAF picker the sheet owns. A callback rather than the launcher itself,
 *   because the any-MIME filter is a decision about which files a provider is allowed to grey out and
 *   belongs with the callback that handles the result. (Spelled out rather than quoted: the wildcard
 *   pair ends with the two characters that close a KDoc block, and writing it here truncated the
 *   comment and produced fifteen "expecting a top level declaration" errors.)
 */
@Composable
private fun RestoreSheetBody(
    state: ArchiveRestoreUiState,
    viewModel: ArchiveRestoreViewModel,
    passphraseState: TextFieldState,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
    onSupport: (() -> Unit)? = null,
) {
    val passphrase = passphraseState.text.toString()
    val successTimeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        SUCCESS_LINGER_MS, containsIcons = false, containsText = true, containsControls = true,
    ) ?: SUCCESS_LINGER_MS
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = stringResource(R.string.restore_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        state.interrupted?.let { crumb ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    // §8.5, in the words the spec uses: the user is told the data may be incomplete
                    // rather than discovering it when the app crashes — or, for installer-only
                    // restores, to verify the installed app rather than re-running a privileged install.
                    text = stringResource(
                        if (crumb.includesPrivateData) {
                            R.string.restore_interrupted
                        } else {
                            R.string.restore_interrupted_install_only
                        },
                        crumb.appLabel,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                TextButton(onClick = viewModel::acknowledgeInterruption) {
                    Text(stringResource(R.string.restore_interrupted_dismiss))
                }
            }
        }

        if (state.supported == false) {
            Text(
                text = stringResource(R.string.backup_unsupported),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        state.error?.let {
            Text(
                text = messageText(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (state.loading) CircularProgressIndicator()

        val header = state.header
        if (header == null) {
            Text(
                text = stringResource(R.string.restore_pick_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // `header == null` is also true for the whole of a load, so without this gate the prompt
            // and the spinner above it are drawn together and a tap here starts a second read of a
            // different file. Disabled rather than hidden: a control that vanishes from under a
            // finger mid-read is worse than one that visibly cannot be pressed yet.
            OutlinedButton(onClick = onPickFile, enabled = !state.loading) {
                Text(stringResource(R.string.restore_pick_file))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = header.packageName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                ApkVersionText(
                    version = stringResource(R.string.restore_archive_version_name, header.versionName ?: "?"),
                    versionCode = stringResource(R.string.restore_archive_version_code, header.versionCode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(
                        R.string.restore_archive_created,
                        DateFormat.getDateTimeInstance().format(Date(header.createdAt))
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ApkFingerprint(state.baseApkSha256)
                state.fileName?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val bundleObbCount = header.appBundle?.obbCount ?: 0
            if (state.installFirst) {
                Text(
                    // §8.1 is explicit that this is not a refusal, so it is stated as a plan rather
                    // than as a problem.
                    text = if (state.isInstallerOnly) {
                        if (bundleObbCount > 0) {
                            pluralStringResource(
                                R.plurals.restore_installer_only_absent_with_obb,
                                bundleObbCount,
                                bundleObbCount,
                            )
                        } else {
                            stringResource(R.string.restore_installer_only_absent)
                        }
                    } else {
                        stringResource(R.string.restore_will_install_first)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (state.installBundleOnly) {
                Text(
                    text = if (bundleObbCount > 0) {
                        pluralStringResource(
                            R.plurals.restore_installer_only_present_with_obb,
                            bundleObbCount,
                            bundleObbCount,
                        )
                    } else {
                        stringResource(R.string.restore_installer_only_present)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (state.isInstallerOnly && !state.unlocked) {
                Text(
                    text = if (bundleObbCount > 0) {
                        pluralStringResource(
                            R.plurals.restore_installer_only_notice_with_obb,
                            bundleObbCount,
                            bundleObbCount,
                        )
                    } else {
                        stringResource(R.string.restore_installer_only_notice)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Withdrawn once the job is live rather than drawn disabled, matching `AppBackupSheet`. A
            // running restore has already been told what to restore, so these rows can no longer change
            // anything — and a screenful of greyed checkboxes above the bar is a form the user reads,
            // cannot use, and has to scroll past to find the only thing that is moving.
            if (!state.running) {
                header.heldClasses().forEach { dataClass ->
                    val member = header.member(dataClass) ?: return@forEach
                    val isSupported = dataClass in state.supportedClasses
                    CheckRow(
                        checked = isSupported && dataClass in state.selected,
                        enabled = isSupported,
                        label = stringResource(dataClassLabel(dataClass)),
                        detail = if (isSupported) {
                            sizeLabel(DataClassSize.Known(member.plainBytes))
                        } else {
                            stringResource(R.string.backup_unsupported)
                        },
                        onCheckedChange = { if (isSupported) viewModel.toggleClass(dataClass) }
                    )
                }
            }

            if (state.obbOffered && !state.running) {
                // pluralStringResource, not stringResource — this is R.plurals, and the count is
                // passed twice on purpose: once to pick the quantity, once to fill %1$d.
                val obbCount = header.appBundle?.obbCount ?: 0
                CheckRow(
                    checked = state.restoreObb,
                    enabled = true, // see the CheckRow above
                    label = pluralStringResource(R.plurals.restore_include_obb, obbCount, obbCount),
                    detail = null,
                    onCheckedChange = viewModel::setRestoreObb
                )
            }

            state.refusal?.let {
                Text(
                    text = stringResource(refusalLabel(it)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }

            state.warnings.forEach {
                Text(
                    text = stringResource(warningLabel(it)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Where the rows above were, so the bar appears in the space the controls vacated instead
            // of below everything they left behind.
            if (state.running) RestoreRunning(state = state, onBackground = onDismiss)

            // `!state.running` as well as an absent refusal: the passphrase field, the confirmation and
            // the Restore button are all decisions the job has already taken. The progress bar this
            // block used to hold has moved out of it — under a refusal it was unreachable anyway, which
            // is correct today only because a refused restore cannot be running.
            if (state.refusal == null && !state.running) {
                if (state.passphraseNeeded) {
                    OutlinedSecureTextField(
                        state = passphraseState,
                        label = { Text(stringResource(R.string.backup_passphrase)) },
                        textObfuscationMode = TextObfuscationMode.Hidden,
                        isError = state.passphraseError != null,
                        supportingText = state.passphraseError?.let { { Text(messageText(it)) } },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            viewModel.submitPassphrase(passphrase.toCharArray())
                            // Dropped as soon as it is handed over. A String cannot be zeroed, so the
                            // most this can do is stop holding a live reference to one — which is
                            // still the difference between a passphrase that survives until GC and
                            // one that survives until the sheet closes.
                            passphraseState.edit { replace(0, length, "") }
                        },
                        // `!state.loading`: the derivation behind this button takes 210,000 PBKDF2
                        // iterations, and the view model refuses a second submission while one is in
                        // flight. The button has to say so — a control that silently discards a tap is
                        // the thing that makes a user tap it again. No `!state.running` beside it: the
                        // enclosing `if` has already established that.
                        enabled = passphrase.isNotEmpty() && !state.loading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.restore_unlock))
                    }
                } else if (state.unlocked) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(
                                if (state.unlockedWithSavedPassphrase) R.string.restore_unlocked
                                else R.string.restore_unlocked_manual
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::useDifferentPassphrase) {
                            Text(stringResource(R.string.backup_use_different_passphrase))
                        }
                    }
                }

                CheckRow(
                    checked = state.confirmed,
                    enabled = true, // the enclosing `if` is the guard
                    // "Replaces", not "restores", when data classes are selected. When only the
                    // installer is being applied, no data class is deleted or overwritten.
                    label = stringResource(
                        when {
                            state.selected.isEmpty() && bundleObbCount > 0 ->
                                R.string.restore_confirm_install_only_with_obb
                            state.selected.isEmpty() -> R.string.restore_confirm_install_only
                            else -> R.string.restore_confirm_replace
                        }
                    ),
                    detail = null,
                    onCheckedChange = viewModel::setConfirmed
                )

                Button(
                    onClick = viewModel::beginRestore,
                    enabled = state.canStart,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(
                            if (state.selected.isEmpty()) R.string.install_action_install
                            else R.string.restore_start
                        )
                    )
                }
            }

            state.finished?.let { finish ->
                if (finish is RestoreFinish.Succeeded && finish.warnings.isEmpty()) {
                    LaunchedEffect(Unit) {
                        delay(successTimeout)
                        viewModel.dismissResult()
                        onDismiss()
                    }
                }
                RestoreOutcomeDialog(
                    finish = finish,
                    onSupport = onSupport.takeIf { finish is RestoreFinish.Succeeded && finish.warnings.isEmpty() },
                    onDismiss = {
                        viewModel.dismissResult()
                        if (finish is RestoreFinish.Succeeded) {
                            onDismiss()
                        }
                    }
                )
            }

            if (!state.running && state.finished !is RestoreFinish.Succeeded) {
                // The way back out of a file that turned out to be the wrong one. Without it the
                // "choose a file" button is gone for good the moment a header loads, and a user who
                // picked the wrong backup has to close the sheet to pick another.
                //
                // Withdrawn after a *successful* restore, which is the one moment the wrong-file case
                // cannot apply: the dialog over this column says "Restore finished. Open the app to
                // check it works", and offering "Choose a different file" behind it puts a destructive
                // operation one tap from an app that is now correct. Dismissing the outcome brings it
                // back, so nothing is lost — the user just has to acknowledge the result first.
                // Gated on `loading` for the same reason as the prompt's button above: this one stays
                // composed while a *replacement* file is being read, so it is the second way into the
                // same double-pick.
                TextButton(onClick = onPickFile, enabled = !state.loading) {
                    Text(stringResource(R.string.restore_pick_another))
                }
            }
        }

        // No Back button at the foot of the column any more. A sheet is dismissed by its scrim, its
        // drag handle and the system back gesture, all three of which this one honours, so a fourth
        // affordance would be a button whose only job is to duplicate them — and the one moment
        // leaving needs explaining is a live restore, which `RestoreRunning` now says in words.
    }
}

/**
 * What the sheet shows while a restore is live: the bar, what it is working on, and a way to leave.
 *
 * The Background button is the same one `BackupRunning` carries, and for the same reason — the job is
 * a WorkManager foreground service, so dismissing this drops the sheet's *watcher* and nothing else.
 * Reopening finds the same job again through `runningJobFor`, either from Settings or by tapping the
 * ongoing notification, and that notification carries the progress meanwhile.
 *
 * No Cancel button, deliberately: the notification already carries one built from
 * `WorkManager.createCancelPendingIntent`, and a second cancel on a surface that is about to be
 * dismissed is a control whose result the user would not be watching. It matters more here than on the
 * backup side — cancelling a restore part-way is what leaves an app's data half-written.
 */
@Composable
private fun RestoreRunning(state: ArchiveRestoreUiState, onBackground: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val percent = state.progress?.percent
        if (state.queued) {
            LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
        } else if (percent == null) {
            // Indeterminate, never a determinate bar pinned at 0 — a bar at 0 % that is moving is a
            // different claim from one that has not started.
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearWavyProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.queued) {
            // Says where the job is, and stops there. Every job is appended to one chain, and a
            // dependent whose prerequisite fails is cancelled before `doWork` runs — so "starting soon"
            // would be a promise WorkManager has not made.
            Text(
                text = stringResource(R.string.backup_queued),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.progress?.let {
            Text(
                text = it.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // Above the button rather than below it, matching `BackupRunning`: it is the sentence that
        // makes the button's one word mean something, and a caption under a button is read after it
        // has been pressed. `backup_background_desc` verbatim rather than a restore-specific copy —
        // it describes what dismissing does, which is the same on both sides, and a second string
        // saying it would be a second thing to translate and a second thing to drift.
        Text(
            text = stringResource(R.string.backup_background_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = onBackground, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.backup_background))
        }
    }
}

/**
 * How a completed or failed restore is acknowledged.
 */
@Composable
private fun RestoreOutcomeDialog(finish: RestoreFinish, onDismiss: () -> Unit, onSupport: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RestoreOutcome(finish = finish)
                if (onSupport != null) {
                    OutlinedButton(onClick = onSupport, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.support_thor))
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(stringResource(R.string.restore_outcome_dismiss))
                }
            }
        },
        confirmButton = {}
    )
}

/**
 * How a finished restore is reported.
 *
 * The body of [RestoreOutcomeDialog], which owns the dismiss button — so this stays a column of
 * sentences and nothing else.
 */
@Composable
private fun RestoreOutcome(finish: RestoreFinish) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (finish) {
            // §8.6: the honest instruction is "open it and check", because no amount of shell exit
            // codes proves the app is happy with what it was handed.
            is RestoreFinish.Succeeded -> {
                Text(
                    text = stringResource(R.string.restore_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
                if (finish.warnings.isNotEmpty()) {
                    // The data landed, so this is not a failure — but a run that could not place the
                    // game data, or could not write §8.5's breadcrumb, has something to say and this
                    // is the only place it is ever said. The sentences are the worker's own.
                    Text(
                        text = stringResource(R.string.restore_done_warnings),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    finish.warnings.forEach {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            is RestoreFinish.Failed -> {
                Text(
                    text = stringResource(
                        R.string.restore_failed,
                        finish.reason?.let { messageText(it) }
                            ?: stringResource(R.string.restore_failed_unknown)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(
                        if (finish.workerRan) {
                            R.string.restore_failed_partial
                        } else {
                            // A passphrase Thor no longer holds, a salt it cannot decode, an enqueue
                            // that threw. All three are decided before any job exists.
                            R.string.restore_failed_not_started
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }

            is RestoreFinish.Cancelled -> if (finish.workerRan) {
                // Cancelled after the job had been handed to a built worker — reached by the Cancel
                // action on the ongoing notification, which cancels the work rather than dismissing
                // the notification. It is the arm where "nothing was changed" would be false, and the
                // damage is the same damage a failure leaves.
                Text(
                    text = stringResource(R.string.restore_cancelled_after_start),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.restore_failed_partial),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            } else {
                // The chain case, and the only place "nothing was changed" is earned: WorkManager
                // cancels a dependent without ever calling `doWork`.
                Text(
                    text = stringResource(R.string.restore_cancelled),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
