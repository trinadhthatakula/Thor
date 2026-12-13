// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.R
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.data.wanda.WandaPairingService
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.presentation.settings.labelRes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun WandaModePanel(home: HomeUiState, select: (PrivilegeMode) -> Unit) {
    val connection = koinInject<WandaConnection>()
    val state by connection.state.collectAsStateWithLifecycle()
    val available = buildList {
        if (home.isRootAvailable) add(PrivilegeMode.ROOT)
        if (home.isShizukuAvailable) add(PrivilegeMode.SHIZUKU)
        if (home.isDhizukuAvailable) add(PrivilegeMode.DHIZUKU)
        if (state.connected) add(PrivilegeMode.WANDA)
    }
    if (available.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { mode ->
                FilterChip(selected = home.activePrivilegeMode == mode, onClick = { select(mode) },
                    label = { Text(stringResource(mode.labelRes)) })
            }
        }
    }
    if (home.preferredMode != null && home.preferredMode != home.activePrivilegeMode) {
        Text(stringResource(R.string.wanda_preference, stringResource(home.preferredMode.labelRes),
            stringResource((home.activePrivilegeMode ?: PrivilegeMode.NONE).labelRes)))
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.wanda_title), style = MaterialTheme.typography.titleLarge)
            if (Wadb.isSupported()) WandaControls(connection)
            else Text(stringResource(R.string.wanda_unsupported))
        }
    }
}

@RequiresApi(31)
@Composable
private fun WandaControls(connection: WandaConnection) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by connection.state.collectAsStateWithLifecycle()
    val prompt by WandaPairingService.prompt.collectAsStateWithLifecycle()
    var code by remember(prompt.port) { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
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
        context.startForegroundService(WandaPairingService.intent(context, WandaPairingService.START))
        openSettings()
    }
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startPairing() }
    fun perform() {
        if (!pairRequested) {
            scope.launch { connection.connect(port.toIntOrNull()) }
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
    val status = when {
        state.connected -> R.string.wanda_verified
        state.connecting -> R.string.wanda_verifying
        state.needsAttention -> R.string.wanda_attention
        prompt.message != 0 -> prompt.message
        state.paired -> R.string.wanda_paired
        else -> R.string.wanda_intro
    }
    Text(stringResource(status))
    if (denied && Build.VERSION.SDK_INT >= 37 && !context.granted(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${context.packageName}".toUri())) }) { Text(stringResource(R.string.wanda_permission)) }
    }
    val scanning = prompt.active
    if (scanning) {
        val endpoint = prompt.port
        if (endpoint != null && !prompt.submitting) {
            WandaNumberField(code, R.string.wanda_code, 6) { code = it }
            Button(enabled = code.length == 6, onClick = {
                context.startService(WandaPairingService.intent(context, WandaPairingService.SUBMIT)
                    .putExtra(WandaPairingService.PORT, endpoint).putExtra(WandaPairingService.CODE, code))
                code = ""
            }) { Text(stringResource(R.string.confirm)) }
        }
        TextButton(enabled = !prompt.submitting, onClick = {
            context.startService(WandaPairingService.intent(context, WandaPairingService.STOP))
        }) { Text(stringResource(R.string.cancel)) }
    } else if (!state.paired) {
        Button(onClick = { request(true) }) { Text(stringResource(R.string.wanda_pair)) }
    } else {
        if (state.needsAttention && !state.connected) WandaNumberField(port, R.string.wanda_port, 5) { port = it }
        if (!state.connected) {
            Button(enabled = !state.connecting && (port.isEmpty() || port.toIntOrNull() in 1..65535),
                onClick = { request(false) }) { Text(stringResource(R.string.wanda_connect)) }
        } else {
            TextButton(onClick = { scope.launch { connection.disconnect() } }) { Text(stringResource(R.string.wanda_disconnect)) }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.wanda_recover), Modifier.weight(1f))
            Switch(checked = state.recover, onCheckedChange = connection::setRecovery)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.needsAttention) TextButton(onClick = { request(true) }) { Text(stringResource(R.string.wanda_pair)) }
            TextButton(enabled = !state.connecting, onClick = { forget = true }) { Text(stringResource(R.string.component_action_forget)) }
        }
    }
    if (localError) Text(stringResource(R.string.unknown_error_occurred))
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

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
private fun WandaNumberField(value: String, label: Int, digits: Int, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= digits && it.all { c -> c in '0'..'9' }) change(it) },
        modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
