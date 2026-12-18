// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.settings

import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.R
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.data.wanda.WandaPairingService
import com.valhalla.thor.presentation.theme.LocalDarkTheme
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class VisionTab(
    val label: Int,
    private val lightIcon: Int,
    private val darkIcon: Int,
) {
    WADB(R.string.wadb_name, R.drawable.ic_wanda_light, R.drawable.ic_wanda_dark),
    VADB(R.string.vadb_name, R.drawable.ic_vision_light, R.drawable.ic_vision_dark);

    val icon: Int
        @Composable get() = iconOn(LocalDarkTheme.current)

    fun iconOn(darkBackground: Boolean): Int = if (darkBackground) darkIcon else lightIcon
}

@Composable
internal fun VisionSettingsRow(onClick: () -> Unit) {
    SettingsClickRow(
        icon = VisionTab.WADB.icon,
        iconTint = Color.Unspecified,
        title = stringResource(R.string.vision_work_mode),
        subtitle = stringResource(R.string.vision_wireless_debugging),
        showChevron = true,
        onClick = onClick,
    )
}

@Composable
internal fun VisionSettingsScreen(
    openWadb: Boolean,
    onWadbOpened: () -> Unit,
    onBack: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(VisionTab.WADB) }
    LaunchedEffect(openWadb) {
        if (openWadb) {
            tab = VisionTab.WADB
            onWadbOpened()
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            SettingsTopBar(title = stringResource(R.string.vision_work_mode), onBack = onBack)
            VisionProviderSelector(tab) { tab = it }
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val wanda = tab == VisionTab.WADB
                if (Wadb.isSupported()) WandaControls(visible = wanda)
                else if (wanda) ModeCard(R.string.wanda_name) { Text(stringResource(R.string.wanda_unsupported)) }
                if (!wanda) ModeCard(R.string.vision_name) { Text(stringResource(R.string.vadb_coming_soon)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VisionProviderSelector(selected: VisionTab, onSelect: (VisionTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        VisionTab.entries.forEach { provider ->
            val checked = selected == provider
            val background = if (checked) colors.primary else colors.surfaceContainerHigh
            ToggleButton(
                checked = checked,
                onCheckedChange = { if (it) onSelect(provider) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shapes = if (provider == VisionTab.WADB) ButtonGroupDefaults.connectedLeadingButtonShapes()
                    else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                colors = ToggleButtonDefaults.colors(
                    containerColor = colors.surfaceContainerHigh, contentColor = colors.onSurface,
                    checkedContainerColor = colors.primary, checkedContentColor = colors.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                // The emblems have several shades. Pick the asset for this button's actual fill.
                Icon(painterResource(provider.iconOn(background.luminance() < 0.35f)), null,
                    Modifier.size(24.dp), tint = Color.Unspecified)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(provider.label))
            }
        }
    }
}

@Composable
private fun ModeCard(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@RequiresApi(31)
@Composable
private fun WandaControls(visible: Boolean) {
    val connection = koinInject<WandaConnection>()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by connection.state.collectAsStateWithLifecycle()
    val prompt by WandaPairingService.prompt.collectAsStateWithLifecycle()
    val codeField = remember(prompt.port) { TextFieldState("") }
    val code = codeField.text.toString()
    val portField = rememberSaveable(state.paired, state.connected, saver = TextFieldState.Saver) { TextFieldState("") }
    val port = portField.text.toString()
    val portEditable = state.paired && state.needsAttention && !state.connecting && !state.connected && !prompt.active
    var forget by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var pairRequested by rememberSaveable { mutableStateOf(false) }
    var localError by remember { mutableStateOf(false) }
    fun openSettings() {
        val developer = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        try { context.startActivity(developer) }
        catch (_: android.content.ActivityNotFoundException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
    fun startPairing() {
        portField.clearText()
        context.startForegroundService(WandaPairingService.intent(context, WandaPairingService.START))
        openSettings()
    }
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startPairing() }
    fun perform() {
        if (!pairRequested) {
            val manualPort = if (portEditable) port.toIntOrNull() else null
            scope.launch { connection.connect(manualPort) }
        } else if (Build.VERSION.SDK_INT >= 33 && !context.granted(Manifest.permission.POST_NOTIFICATIONS)) {
            notification.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startPairing()
    }
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        if (allowed) perform()
    }
    fun request(pair: Boolean) {
        pairRequested = pair
        if (Build.VERSION.SDK_INT >= 37 && !context.granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
            network.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            denied = false
            perform()
        }
    }
    // Keep the permission launchers, pending connection and in-memory code alive across tab changes.
    if (!visible) return
    DeveloperOptionsBanner()
    val status = when {
        prompt.active -> prompt.message
        state.connected -> R.string.wanda_verified
        state.connecting -> R.string.wanda_verifying
        prompt.message != 0 -> prompt.message
        state.needsAttention -> R.string.wanda_attention
        state.paired -> R.string.wanda_paired
        else -> R.string.wanda_intro
    }
    ModeCard(R.string.wanda_name) {
        Text(stringResource(status), style = MaterialTheme.typography.bodyLarge)
        if (denied && Build.VERSION.SDK_INT >= 37 && !context.granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
            TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:${context.packageName}".toUri())) }) { Text(stringResource(R.string.wanda_permission)) }
        }
        val scanning = prompt.active
        if (scanning) {
            val endpoint = prompt.port
            if (endpoint != null && !prompt.submitting) {
                WandaNumberField(codeField, R.string.wanda_code, 6)
                Button(enabled = code.length == 6, onClick = {
                    context.startService(WandaPairingService.intent(context, WandaPairingService.SUBMIT)
                        .putExtra(WandaPairingService.PORT, endpoint).putExtra(WandaPairingService.CODE, code))
                    codeField.clearText()
                }) { Text(stringResource(R.string.confirm)) }
            }
            TextButton(enabled = !prompt.submitting, onClick = {
                context.startService(WandaPairingService.intent(context, WandaPairingService.STOP))
            }) { Text(stringResource(R.string.cancel)) }
        } else if (!state.paired) {
            Button(onClick = { request(true) }) { Text(stringResource(R.string.wanda_pair)) }
        } else {
            if (portEditable) WandaNumberField(portField, R.string.wanda_port, 5)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (state.connected) {
                    OutlinedButton(
                        onClick = { scope.launch { connection.disconnect() } },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) { Text(stringResource(R.string.wanda_disconnect)) }
                } else {
                    Button(
                        enabled = !state.connecting && (!portEditable || port.isEmpty() || port.toIntOrNull() in 1..65535),
                        onClick = { request(false) },
                    ) { Text(stringResource(R.string.wanda_connect)) }
                }
                OutlinedButton(
                    enabled = !state.connecting, onClick = { forget = true },
                    border = if (state.connecting) ButtonDefaults.outlinedButtonBorder(enabled = false)
                        else BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.component_action_forget)) }
            }
            if (state.needsAttention && !state.connecting) {
                TextButton(onClick = { request(true) }) { Text(stringResource(R.string.wanda_pair)) }
            }
        }
        if (localError) Text(stringResource(R.string.unknown_error_occurred))
    }
    if (state.paired) {
        ModeCard(R.string.wanda_auto_connections) {
            WandaSwitch(
                R.string.wanda_auto_connect, R.string.wanda_auto_connect_desc,
                state.autoConnect, connection::setAutoConnect,
            )
            if (state.autoConnect) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .toggleable(
                            value = state.onlyWhenNoPrivilege, role = Role.Checkbox,
                            onValueChange = connection::setOnlyWhenNoPrivilege,
                        )
                        .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = state.onlyWhenNoPrivilege, onCheckedChange = null)
                    Text(stringResource(R.string.wanda_auto_connect_only_without_privilege),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            HorizontalDivider()
            WandaSwitch(
                R.string.wanda_recover, R.string.wanda_recover_desc,
                state.recover, connection::setRecovery,
            )
        }
    }
    ModeCard(R.string.wanda_supported_features) {
        WandaFeature(R.drawable.apk_install, stringResource(R.string.install_from_file))
        WandaFeature(R.drawable.apk_install, stringResource(R.string.reinstall_all))
        WandaFeature(R.drawable.frozen, stringResource(R.string.wanda_freeze_actions))
        WandaFeature(R.drawable.warning, stringResource(R.string.wanda_suspend_actions))
        WandaFeature(R.drawable.list_alt, stringResource(R.string.freeze_profiles))
        WandaFeature(R.drawable.person, stringResource(R.string.wanda_user_profiles))
        WandaFeature(R.drawable.clear_all, stringResource(R.string.clear_all_cache))
        WandaFeature(R.drawable.force_close, stringResource(R.string.action_force_stop))
        WandaFeature(R.drawable.delete, stringResource(R.string.action_clear_data))
        WandaFeature(R.drawable.delete_forever, stringResource(R.string.wanda_uninstall_current_user, thorUserId))
        WandaFeature(R.drawable.shield, stringResource(R.string.wanda_permissions_ops))
        WandaFeature(R.drawable.shield, stringResource(R.string.usage_access))
        WandaFeature(R.drawable.settings, stringResource(R.string.sett_edit))
        WandaFeature(R.drawable.settings_backup_restore, stringResource(R.string.wanda_shared_files))
        WandaFeature(R.drawable.check_circle, stringResource(R.string.wanda_check, thorUserId))
    }
    if (forget) AlertDialog(onDismissRequest = { forget = false },
        title = { Text(stringResource(R.string.component_action_forget)) },
        text = { Text(stringResource(R.string.wanda_forget)) },
        confirmButton = { TextButton(onClick = {
            forget = false
            scope.launch {
                try { connection.forget() } catch (_: java.security.GeneralSecurityException) { localError = true }
                catch (_: java.io.IOException) { localError = true }
            }
        }) { Text(stringResource(R.string.component_action_forget)) } },
        dismissButton = { TextButton(onClick = { forget = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun DeveloperOptionsBanner() {
    val resolver = LocalContext.current.contentResolver
    fun message(): Int? {
        // Android 17 can redact the Developer options flag to zero for ordinary apps.
        // An enabled wireless debugger already satisfies the prerequisite in that case.
        if (Settings.Global.getInt(resolver, WandaConnection.ADB_WIFI_ENABLED, 0) == 1) return null
        if (Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1) return null
        return if (Build.VERSION.SDK_INT >= 37) R.string.wanda_check_developer_options
        else R.string.wanda_developer_options_off
    }

    var warning by remember(resolver) { mutableStateOf<Int?>(null) }
    LifecycleResumeEffect(resolver) {
        fun refresh() {
            warning = try { message() } catch (_: SecurityException) { R.string.wanda_check_developer_options }
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(WandaConnection.ADB_WIFI_ENABLED), false, observer)
        refresh()
        onPauseOrDispose { resolver.unregisterContentObserver(observer) }
    }
    warning?.let {
        Surface(
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.warning), null, Modifier.size(24.dp))
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun WandaFeature(icon: Int, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun WandaSwitch(label: Int, description: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(description), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
private fun WandaNumberField(field: TextFieldState, label: Int, digits: Int) {
    OutlinedTextField(state = field, inputTransformation = {
        if (length > digits || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
    },
        modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
