// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.installer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valhalla.asgard.components.AsgardSheet
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.InstallReason

@Composable
internal fun installUserLabel(user: FreezerUser?): String {
    if (user == null) return stringResource(R.string.freezer_current_user)
    val id = stringResource(R.string.freezer_user_number, user.id)
    return if (user.name.isEmpty()) id else "${user.name} · $id"
}

@Composable
private fun reasonLabel(reason: InstallReason) = stringResource(when (reason) {
    InstallReason.DEFAULT -> R.string.install_android_default
    InstallReason.USER -> R.string.chip_user
    InstallReason.RESTORE -> R.string.install_device_restore
})

@Composable
private fun sourceLabel(installer: InstallerSource?) = installer?.label ?: stringResource(R.string.install_saved_preference)

@Composable
internal fun AdvancedInstallOptions(
    appLabel: String,
    options: InstallOptions,
    loadTargets: suspend () -> List<FreezerUser>,
    loadSources: suspend (FreezerUser?) -> List<InstallerSource>,
    onChange: (InstallOptions) -> Unit,
    installLabel: String,
    installEnabled: Boolean,
    onInstall: () -> Unit,
    onBack: () -> Unit,
) {
    var targets by remember { mutableStateOf<List<FreezerUser>?>(null) }
    LaunchedEffect(Unit) { targets = loadTargets() }
    var sources by remember(options.target) { mutableStateOf(emptyList<InstallerSource>()) }
    LaunchedEffect(options.target) { sources = loadSources(options.target) }
    AsgardSheet(
        onDismissRequest = onBack,
        header = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.install_advanced_options), style = MaterialTheme.typography.headlineSmall)
                Text(appLabel, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        footer = {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.cd_back)) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onInstall, enabled = installEnabled) { Text(installLabel) }
        },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            InstallField(
                label = stringResource(R.string.install_target_field),
                selected = options.target,
                values = listOf(null) + targets.orEmpty(),
                name = { installUserLabel(it) },
                hint = if (targets?.isEmpty() == true) stringResource(R.string.install_profile_hint) else null,
            ) { onChange(if (it == options.target) options else options.copy(target = it, installer = null)) }
            InstallField(stringResource(R.string.install_reason_field), options.reason, InstallReason.entries,
                { reasonLabel(it) }) { onChange(options.copy(reason = it)) }
            InstallField(stringResource(R.string.install_attribution_field), options.installer,
                listOf(null) + (sources + listOfNotNull(options.installer)).distinctBy { it.packageName },
                { sourceLabel(it) }) { onChange(options.copy(installer = it)) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> InstallField(
    label: String, selected: T, values: List<T>, name: @Composable (T) -> String,
    hint: String? = null, onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val hasChoices = values.size > 1
    val selectedName = name(selected)
    val fieldState = rememberTextFieldState(selectedName)
    LaunchedEffect(selectedName) {
        if (fieldState.text.toString() != selectedName) {
            fieldState.setTextAndPlaceCursorAtEnd(selectedName)
        }
    }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = hasChoices && it }) {
        OutlinedTextField(
            state = fieldState,
            readOnly = true,
            label = { Text(label) },
            supportingText = hint?.let { { Text(it) } },
            trailingIcon = if (hasChoices) { { ExposedDropdownMenuDefaults.TrailingIcon(expanded) } } else null,
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = hasChoices),
            shape = MaterialTheme.shapes.medium,
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            values.forEachIndexed { index, value ->
                SelectableDropdownMenuItem(
                    text = { Text(name(value)) },
                    selected = value == selected,
                    shapes = MenuDefaults.itemShape(index, values.size),
                    selectedLeadingIcon = { Icon(painterResource(R.drawable.check_circle), null, Modifier.size(18.dp)) },
                    onClick = { expanded = false; onSelect(value) },
                )
            }
        }
    }
}
