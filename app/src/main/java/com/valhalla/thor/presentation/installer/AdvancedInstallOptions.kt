// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.installer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppMetadata
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallReason
import com.valhalla.thor.domain.repository.InstallMode

@Composable
internal fun installUserLabel(user: FreezerUser?): String {
    if (user == null) return stringResource(R.string.freezer_current_user)
    val id = stringResource(R.string.freezer_user_number, user.id)
    return if (user.name.isEmpty()) id else "${user.name} · $id"
}

@Composable
internal fun AdvancedInstallOptions(
    meta: AppMetadata, mode: InstallMode, options: InstallOptions,
    loadTargets: suspend () -> List<FreezerUser>, change: (InstallOptions) -> Unit,
) {
    var expanded by rememberSaveable(meta.packageName, mode) { mutableStateOf(false) }
    var targets by remember(meta, mode) { mutableStateOf(emptyList<FreezerUser>()) }
    TextButton(onClick = { expanded = !expanded }) { Text(stringResource(R.string.uad_filter_advanced)) }
    if (!expanded) return
    LaunchedEffect(meta, mode) { targets = loadTargets() }
    Column(Modifier.fillMaxWidth()) {
        InstallMenu(stringResource(R.string.install_for, installUserLabel(options.target)),
            listOf(null) + targets, { installUserLabel(it) }) { change(options.copy(target = it)) }
        Text(stringResource(R.string.install_profile_hint), style = MaterialTheme.typography.bodySmall)
        val reasonLabel: @Composable (InstallReason) -> String = {
            stringResource(when (it) {
                InstallReason.DEFAULT -> R.string.install_android_default
                InstallReason.USER -> R.string.chip_user
                InstallReason.RESTORE -> R.string.install_device_restore
            })
        }
        InstallMenu(stringResource(R.string.install_reason_value, reasonLabel(options.reason)),
            InstallReason.entries, reasonLabel) { change(options.copy(reason = it)) }
        val sourceLabel: @Composable (Boolean) -> String = {
            stringResource(if (it) R.string.app_name else R.string.install_saved_preference)
        }
        InstallMenu(stringResource(R.string.install_attribution_value, sourceLabel(options.recordThor)),
            listOf(false, true), sourceLabel) { change(options.copy(recordThor = it)) }
    }
}

@Composable
private fun <T> InstallMenu(label: String, values: List<T>, name: @Composable (T) -> String, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            values.forEach { value ->
                DropdownMenuItem(text = { Text(name(value)) }, onClick = {
                    select(value)
                    open = false
                })
            }
        }
    }
}
