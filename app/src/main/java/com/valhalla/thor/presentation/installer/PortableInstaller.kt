// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.installer

import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.presentation.settings.VisionSettingsScreen
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.saveable.rememberSaveable
import com.valhalla.thor.presentation.settings.VisionTab
import com.valhalla.thor.domain.repository.InstallerLabelResolver
import com.valhalla.thor.presentation.utils.AppIconModel
import com.valhalla.thor.presentation.utils.ApkFingerprint
import com.valhalla.thor.presentation.utils.ApkVersionText
import com.valhalla.thor.presentation.utils.apkVersionCode
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import com.valhalla.thor.domain.model.AppMetadata
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.supportsInstallTimePermissionGrants
import com.valhalla.thor.data.manager.PendingInstallIntent
import com.valhalla.thor.domain.InstallState
import com.valhalla.thor.util.UiText
import com.valhalla.thor.domain.repository.supportsReviewedShellOptions
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.model.minimumInstallTargetSdk
import com.valhalla.thor.domain.model.requiresLowTargetSdkBypass
import com.valhalla.thor.domain.model.supportsLowTargetSdkBypass
import com.valhalla.thor.presentation.settings.SupportDeveloperHelper
import com.valhalla.thor.presentation.settings.SupportPromptCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

/** Explains when Android's low-target-SDK block applies to the selected package and installer. */
@Composable
internal fun LegacyInstallOptions(
    meta: AppMetadata,
    mode: InstallMode,
    automaticallyAllowed: Boolean,
    deviceSdk: Int = Build.VERSION.SDK_INT,
) {
    val targetSdk = meta.targetSdk ?: return
    if (!requiresLowTargetSdkBypass(targetSdk, deviceSdk)) return
    val minimum = minimumInstallTargetSdk(deviceSdk) ?: return
    val supported = supportsLowTargetSdkBypass(mode, deviceSdk)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(
                R.string.legacy_install_description, meta.packageName, targetSdk, minimum,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (supported && automaticallyAllowed) {
            Text(
                text = stringResource(R.string.legacy_install_allowed_by_setting),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!supported) {
            Text(
                text = stringResource(R.string.legacy_install_unsupported),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Package-specific, one-time consent requested by [InstallerViewModel] when installation starts. */
@Composable
internal fun LegacyInstallConfirmationDialog(
    meta: AppMetadata,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    deviceSdk: Int = Build.VERSION.SDK_INT,
) {
    val targetSdk = meta.targetSdk ?: return
    if (!requiresLowTargetSdkBypass(targetSdk, deviceSdk)) return
    val minimum = minimumInstallTargetSdk(deviceSdk) ?: return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.legacy_install_confirm_title)) },
        text = {
            Text(
                text = stringResource(
                    R.string.legacy_install_confirm_message,
                    meta.label, meta.packageName, targetSdk, minimum,
                ),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.legacy_install_allow_once))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun InstallerVersions(state: InstallState.ReadyToInstall) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.isUpdate) {
                InstallerVersion(
                    label = stringResource(R.string.installed_label),
                    version = state.oldVersion ?: "—",
                    code = state.oldVersionCode,
                    incoming = false,
                )
            }
            InstallerVersion(
                label = stringResource(if (state.isUpdate) R.string.new_version_label else R.string.version_prefix).trim(),
                version = state.meta.version,
                code = state.meta.versionCode,
                incoming = true,
            )
        }
        if (state.isUpdate) {
            ApkFingerprint(state.oldBaseApkSha256, stringResource(R.string.installed_label) + " · SHA-256")
            ApkFingerprint(state.meta.baseApkSha256, stringResource(R.string.new_version_label) + " · SHA-256")
        } else {
            ApkFingerprint(state.meta.baseApkSha256)
        }
    }
}

@Composable
private fun InstallerVersion(label: String, version: String, code: Long?, incoming: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ApkVersionText(
            version = version,
            versionCode = apkVersionCode(code),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (incoming) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (incoming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            centered = true,
        )
    }
}

private val decimalCode = Regex("[0-9]+")

@Composable
internal fun DowngradeExplanation(newCode: Long, installedCode: Long) {
    val explanation = stringResource(
        R.string.install_downgrade_code_explainer,
        newCode.toString(),
        installedCode.toString(),
    )
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints {
        val width = constraints.maxWidth
        val text = remember(explanation, style, measurer, density, width) {
            buildAnnotatedString {
                append(explanation)
                for (match in decimalCode.findAll(explanation)) {
                    // Include room for the sentence punctuation immediately following a translated placeholder.
                    val tokenWidth = measurer.measure("(${match.value})", style).size.width
                    if (tokenWidth > width && width > 0) {
                        val size = with(density) { (style.fontSize.toPx() * width / tokenWidth).toSp() }
                        addStyle(SpanStyle(fontSize = size), match.range.first, match.range.last + 1)
                    }
                }
            }
        }
        Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortableInstaller(
    onDismiss: () -> Unit,
    viewModel: InstallerViewModel = koinViewModel()
) {
    val kernel by viewModel.kernelPackage.collectAsStateWithLifecycle()
    kernel?.let { input ->
        PortableKernelInstaller(input, onDismiss = {
            viewModel.resetState()
            onDismiss()
        })
        return
    }
    val observedStates = remember(viewModel) { viewModel.installState.observeSupportCompletion() }
    val observation by observedStates.collectAsStateWithLifecycle(
        initialValue = InstallerSupportObservation(InstallState.Idle),
    )
    val state = observation.state
    val isInstallCallActive by viewModel.isInstallCallActive.collectAsStateWithLifecycle()
    val batch by viewModel.batch.collectAsStateWithLifecycle()
    val canPickDocument by viewModel.canPickDocument.collectAsStateWithLifecycle()
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.receivePickedDocuments(it)
    }
    val availableModes by viewModel.availableModes.collectAsStateWithLifecycle()
    val installerMode by viewModel.installMode.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val installedRecord by viewModel.installedRecord.collectAsStateWithLifecycle()
    val allowTestOnly by viewModel.allowTestOnly.collectAsStateWithLifecycle()
    var showWirelessSetup by rememberSaveable { mutableStateOf(false) }
    if (showWirelessSetup) {
        val returnToReview = {
            showWirelessSetup = false
            if (InstallMode.WANDA in viewModel.availableModes.value) viewModel.setInstallMode(InstallMode.WANDA)
        }
        Dialog(
            onDismissRequest = returnToReview,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            VisionSettingsScreen(openWadb = true, onWadbOpened = {}, onBack = returnToReview)
        }
    }
    val grantAllPermissions by viewModel.grantAllPermissions.collectAsStateWithLifecycle()
    val allowLegacyApkInstall by viewModel.allowLegacyApkInstall.collectAsStateWithLifecycle()
    val legacyInstallConfirmation by viewModel.legacyInstallConfirmation.collectAsStateWithLifecycle()
    val supportCoordinator = koinInject<SupportPromptCoordinator>()
    val supportState by supportCoordinator.state.collectAsStateWithLifecycle()
    var showSupport by remember { mutableStateOf(false) }

    if (showSupport) {
        SupportDeveloperHelper(onDismiss = {
            viewModel.resetState()
            onDismiss()
        })
        return
    }

    var lastMeta by remember { mutableStateOf<AppMetadata?>(null) }
    LaunchedEffect(state) {
        if (state is InstallState.ReadyToInstall) {
            lastMeta = state.meta
        }
    }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        confirmValueChange = { it != SheetValue.Hidden || batch.isEmpty() || !isInstallCallActive },
        enabledValues = setOf(
            SheetValue.Expanded, SheetValue.Hidden
        )
    )
    val context = LocalContext.current
    val pendingInstallIntent = koinInject<PendingInstallIntent>()

    legacyInstallConfirmation?.let { confirmation ->
        LegacyInstallConfirmationDialog(
            meta = confirmation.meta,
            onConfirm = { viewModel.confirmLegacyInstallation(confirmation.id) },
            onDismiss = { viewModel.dismissLegacyInstallConfirmation(confirmation.id) },
        )
    }

    // Handle System Dialogs
    LaunchedEffect(state) {
        if (state is InstallState.UserConfirmationRequired) {
            // Consume-once: a replayed UserConfirmationRequired (the event bus replays the
            // latest value) can't re-launch the dialog because the slot is cleared on read.
            pendingInstallIntent.consume()?.let { intent ->
                // A system-supplied confirmation Intent can throw ActivityNotFoundException /
                // SecurityException on some ROMs — don't crash; reset to Idle so the user can retry.
                try {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                } catch (e: Exception) {
                    if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                    viewModel.resetState()
                }
            }
        }
    }

    // Launch Button Logic
    var launchIntent by remember { mutableStateOf<Intent?>(null) }
    // Derive the target package name from the collected install state via `lastMeta`
    // (populated from ReadyToInstall.meta and retained through Installing/Success).
    // viewModel.currentPackageName is a plain, non-observable var, so keying the
    // DisposableEffect below on it would never re-run when the package changes. This
    // Compose-observable value makes the install-result receiver re-register deterministically.
    val currentPackageName = lastMeta?.packageName

    fun refreshLaunchState() {
        if (currentPackageName != null) {
            launchIntent = context.packageManager.getLaunchIntentForPackage(currentPackageName)
        }
    }

    DisposableEffect(currentPackageName) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_PACKAGE_ADDED ||
                    intent.action == Intent.ACTION_PACKAGE_REPLACED
                ) {
                    val installedPkg = intent.data?.schemeSpecificPart
                    if (installedPkg == currentPackageName) {
                        refreshLaunchState()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter)
        onDispose { context.unregisterReceiver(receiver) }
    }

    // Check launch state on Success
    LaunchedEffect(state) {
        if (state is InstallState.Success) {
            refreshLaunchState()
            if (launchIntent == null) {
                delay(500.milliseconds)
                refreshLaunchState()
            }
        }
    }

    // Reset the sheet's scroll position whenever the install state changes, so a scrolled
    // ReadyToInstall view doesn't carry over into Installing / Success / Error.
    val scrollState = rememberScrollState()
    LaunchedEffect(state) { if (batch.isEmpty()) scrollState.scrollTo(0) }

    val review = state as? InstallState.ReadyToInstall
    var advancedOpen by rememberSaveable(review?.meta, installerMode) { mutableStateOf(false) }
    if (advancedOpen && review != null && batch.isEmpty() && installerMode.supportsReviewedShellOptions) {
        AdvancedInstallOptions(
            appLabel = review.meta.label,
            options = options,
            loadTargets = viewModel::installTargets,
            loadSources = viewModel::installerSources,
            onChange = viewModel::setOptions,
            installLabel = if (options.target == null) review.getActionButtonText().asString() else stringResource(R.string.install_action_install),
            installEnabled = !isInstallCallActive && (!review.meta.testOnly || allowTestOnly),
            onInstall = { advancedOpen = false; viewModel.startInstallation() },
            onBack = { advancedOpen = false },
        )
        return
    }

    // The Bottom Sheet
    ModalBottomSheet(
        onDismissRequest = {
            if (batch.isEmpty() || !isInstallCallActive) {
                viewModel.resetState()
                onDismiss()
            }
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = null // Optional: remove handle for cleaner look
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(24.dp)
                .padding(bottom = 24.dp), // Extra padding for nav bar
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.title_thor_installer).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )

                if (review != null && batch.isEmpty() && installerMode.supportsReviewedShellOptions) {
                    IconButton(onClick = { advancedOpen = true }, enabled = !isInstallCallActive) {
                        Icon(
                            painterResource(R.drawable.settings_outline),
                            contentDescription = stringResource(R.string.install_advanced_options),
                            modifier = Modifier.size(20.dp),
                            tint = if (options.customized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (batch.isNotEmpty()) {
                if (!isInstallCallActive) {
                    InstallerRoutes(availableModes, installerMode, viewModel::setInstallMode) { showWirelessSetup = true }
                }
                BatchInstallReview(batch, installerMode, isInstallCallActive, viewModel::allowGroupTest,
                    viewModel::installBatch, onDismiss)
                return@Column
            }
            // Content
            when (val s = state) {
                is InstallState.Idle, is InstallState.Parsing -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(48.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.install_analyzing), style = MaterialTheme.typography.bodyMedium)
                    }
                }

                is InstallState.ReadyToInstall -> {
                    val meta = s.meta
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (meta.iconPath != null) {
                            AsyncImage(
                                model = File(meta.iconPath),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .padding(4.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = meta.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = meta.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    InstallerVersions(
                        if (options.target == null) s else s.copy(isUpdate = false, isReinstall = false)
                    )

                    if (options.target == null && s.isDowngrade) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f))
                                .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.danger),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = stringResource(R.string.install_downgrade_warning),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            // A version NAME can move forward while the version CODE moves
                            // back: an app only has to hand-maintain its code and slip (Omni
                            // Browser shipped name 1.2.4.7 as code 27, then name 1.2.5.1 as
                            // code 25). Android sequences updates by code alone, so spell the
                            // two numbers out; otherwise a correct verdict reads as a Thor
                            // bug — which is exactly how this got reported. Passed as strings
                            // on purpose: see the comment on install_downgrade_code_explainer.
                            // Both codes are non-null whenever isDowngrade is true; the checks
                            // are here so the branch can never render the word "null".
                            val newCode = meta.versionCode
                            val installedCode = s.oldVersionCode
                            if (newCode != null && installedCode != null) {
                                DowngradeExplanation(newCode, installedCode)
                            }
                        }
                    } else if (options.target == null && s.isUpdate) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f))
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.warning),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = stringResource(
                                    if (s.isReinstall) R.string.install_reinstall_warning
                                    else R.string.install_update_warning
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    val totalPermissions = remember(s.meta) { s.meta.permissions.size }
                    if (totalPermissions > 0) {
                        val warningMessage = if (s.shouldShowWarning()) s.getWarningMessage()?.asString().orEmpty() else ""
                        val permissionsMsg = pluralStringResource(
                            R.plurals.install_permissions,
                            totalPermissions,
                            totalPermissions,
                            warningMessage
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.shield),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Text(
                                text = permissionsMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    InstallerRoutes(availableModes, installerMode, viewModel::setInstallMode) { showWirelessSetup = true }
                    if (meta.testOnly) {
                        if (installerMode.supportsReviewedShellOptions) {
                            TestOnlyConsent(allowTestOnly, viewModel::setAllowTestOnly)
                        } else {
                            Text(stringResource(R.string.install_test_only_route), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    LegacyInstallOptions(
                        meta = s.meta,
                        mode = installerMode,
                        automaticallyAllowed = allowLegacyApkInstall,
                    )

                    // Only for the rungs that can act on it. `-g` is a shell-install flag: in
                    // NORMAL mode the system installer asks for permissions its own way and has
                    // never taken orders from this box, and in EXTERNAL another app does the
                    // installing entirely. Shown there it would be a control that does nothing,
                    // and — worse for a privacy setting — one the user could reasonably read as
                    // proof that Thor is granting everything. Dhizuku's device-owner session also
                    // lacks the install-time grant flag; its standalone policy grants are separate.
                    if (supportsInstallTimePermissionGrants(installerMode)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                // The whole row, not just the box: a 20dp checkbox is a poor
                                // target, and `toggleable` here keeps the row one node for
                                // TalkBack instead of a label sitting beside an unlabelled box.
                                .toggleable(
                                    value = grantAllPermissions,
                                    role = Role.Checkbox,
                                    onValueChange = { viewModel.setGrantAllPermissions(it) }
                                )
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                // Material3 applies minimumInteractiveComponentSize() to a
                                // Checkbox only while its own onCheckedChange is non-null, so
                                // handing the click to the row silently halves the target to
                                // 24dp. The row it moved to has to carry the 48dp itself.
                                .defaultMinSize(minHeight = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            // null, not a second onCheckedChange: two clickable nodes here would
                            // read to TalkBack as two controls for one answer.
                            Checkbox(
                                checked = grantAllPermissions,
                                onCheckedChange = null
                            )
                            Text(
                                text = stringResource(R.string.grant_all_permissions_install),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                viewModel.resetState()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.cancel))
                        }

                        Button(
                            onClick = { viewModel.startInstallation() },
                            enabled = !meta.testOnly || (installerMode.supportsReviewedShellOptions && allowTestOnly),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (options.target == null) s.getActionButtonText().asString() else stringResource(R.string.install_action_install))
                        }
                    }
                }

                is InstallState.Installing -> {
                    val percentage = (s.progress * 100).toInt()
                    
                    // Outer pulse animation setup
                    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
                    val pulseScale by infiniteTransition.animateFloat(
                        initialValue = 1f,
                        targetValue = 1.08f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "pulseScale"
                    )
                    val pulseAlpha by infiniteTransition.animateFloat(
                        initialValue = 0.6f,
                        targetValue = 0.15f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "pulseAlpha"
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // App Icon with pulsing backdrop
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(100.dp)
                        ) {
                            // Pulsing backdrop circle
                            Box(
                                modifier = Modifier
                                    .size(80.dp)
                                    .graphicsLayer {
                                        scaleX = pulseScale
                                        scaleY = pulseScale
                                        alpha = pulseAlpha
                                    }
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            
                            // App Icon container
                            val iconPath = lastMeta?.iconPath
                            if (iconPath != null) {
                                AsyncImage(
                                    model = File(iconPath),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                        .padding(4.dp)
                                )
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.apk_install),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                        .padding(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = lastMeta?.label ?: stringResource(R.string.title_thor_installer),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = lastMeta?.packageName ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Progress section
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.install_assembling_progress, percentage),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            
                            LinearProgressIndicator(
                                progress = { s.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            )
                        }
                    }
                }

                is InstallState.UserConfirmationRequired -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Alert / warning circle
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(80.dp)
                                .clip(RoundedCornerShape(40.dp))
                                .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.3f))
                                .border(2.dp, MaterialTheme.colorScheme.tertiary, RoundedCornerShape(40.dp))
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.warning),
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.install_confirm_system_dialog),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }

                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = MaterialTheme.colorScheme.tertiary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                }

                is InstallState.Success -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Success circle/icon
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(80.dp)
                                .clip(RoundedCornerShape(40.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                                .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(40.dp))
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.check_circle),
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.install_success),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (lastMeta != null) {
                                Text(
                                    text = lastMeta?.label ?: "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        installedRecord?.let { receipt ->
                            InstalledSummary(
                                mode = receipt.mode,
                                recordedInstallerPackage = receipt.record.installer,
                            )
                        }
                        if (observation.completedWhileObserved && !isInstallCallActive && supportState.canInvite) {
                            OutlinedButton(onClick = {
                                if (supportCoordinator.state.value.canInvite &&
                                    !viewModel.isInstallCallActive.value &&
                                    viewModel.installState.replayCache.lastOrNull() == InstallState.Success
                                ) showSupport = true
                            }) {
                                Text(stringResource(R.string.support_thor))
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.resetState()
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.done))
                            }

                            if (launchIntent != null && installedRecord?.options?.target == null && !isInstallCallActive) {
                                Button(
                                    onClick = {
                                        launchIntent?.let {
                                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            context.startActivity(it)
                                            viewModel.resetState()
                                            onDismiss()
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.action_open))
                                }
                            }
                        }
                    }
                }

                is InstallState.Error -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Error circle/icon
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(80.dp)
                                .clip(RoundedCornerShape(40.dp))
                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f))
                                .border(2.dp, MaterialTheme.colorScheme.error, RoundedCornerShape(40.dp))
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.danger),
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.error_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                            
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.15f))
                                    .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = s.message.asString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        if (canPickDocument) {
                            OutlinedButton(
                                onClick = { documentPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.restore_pick_file))
                            }
                        }

                        Button(
                            onClick = {
                                viewModel.resetState()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.close))
                        }
                    }
                }
            }
        }
    }
}


@Composable
internal fun InstalledSummary(
    mode: InstallMode,
    recordedInstallerPackage: String?,
    labelResolver: InstallerLabelResolver? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.installed_via_mode, stringResource(mode.labelRes)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        recordedInstallerPackage?.let { packageName ->
            val resolver = labelResolver ?: koinInject<InstallerLabelResolver>()
            var label by remember(packageName) { mutableStateOf<String?>(null) }
            LaunchedEffect(packageName, resolver) {
                label = withContext(Dispatchers.IO) {
                    try {
                        resolver.labelFor(packageName)
                    } catch (_: SecurityException) {
                        null // The installer can belong to another profile.
                    }
                } ?: packageName
            }
            label?.let { name ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(model = AppIconModel(packageName), contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(
                        stringResource(R.string.install_recorded_installer, name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private val InstallMode.labelRes get() = when (this) {
    InstallMode.WANDA -> R.string.wanda_name
    InstallMode.NORMAL -> R.string.install_mode_normal
    InstallMode.SHIZUKU -> R.string.install_mode_shizuku
    InstallMode.DHIZUKU -> R.string.install_mode_dhizuku
    InstallMode.ROOT -> R.string.install_mode_root
    InstallMode.EXTERNAL -> R.string.install_mode_external_short
}

@Composable
private fun InstallerRoutes(
    availableModes: List<InstallMode>, installerMode: InstallMode,
    onMode: (InstallMode) -> Unit, onWirelessSetup: () -> Unit,
) {
    val canSetUpWanda = Wadb.isSupported() && InstallMode.WANDA !in availableModes
    if (availableModes.size < 2 && !canSetUpWanda) return
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.install_method_field), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val modes = if (canSetUpWanda) availableModes + InstallMode.WANDA else availableModes
            modes.forEach { mode ->
                val selected = mode == installerMode
                val setup = mode == InstallMode.WANDA && canSetUpWanda
                val colors = MaterialTheme.colorScheme
                val fill = if (selected) colors.primary else colors.surfaceContainerHigh
                val icon = when (mode) {
                    InstallMode.WANDA -> VisionTab.WADB.iconOn(fill.luminance() < 0.35f)
                    InstallMode.ROOT -> R.drawable.magisk_icon
                    InstallMode.SHIZUKU -> R.drawable.shizuku
                    InstallMode.DHIZUKU -> R.drawable.dhizuku
                    InstallMode.NORMAL -> R.drawable.android
                    InstallMode.EXTERNAL -> R.drawable.open_in
                }
                val requester = remember(mode) { BringIntoViewRequester() }
                LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
                Surface(
                    selected = selected,
                    onClick = { if (setup) onWirelessSetup() else onMode(mode) },
                    modifier = Modifier.bringIntoViewRequester(requester),
                    shape = MaterialTheme.shapes.medium, color = fill,
                    contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(icon), null, Modifier.size(16.dp),
                            tint = if (mode == InstallMode.WANDA) Color.Unspecified else androidx.compose.material3.LocalContentColor.current)
                        Text(stringResource(mode.labelRes), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        if (setup) Icon(painterResource(R.drawable.chevron_right),
                            stringResource(R.string.vision_work_mode), Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TestOnlyConsent(allowTestOnly: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .toggleable(allowTestOnly, role = Role.Checkbox, onValueChange = onChange)
            .defaultMinSize(minHeight = 48.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(allowTestOnly, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.install_allow_test_only))
    }
}
