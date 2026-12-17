// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.presentation.utils.AppIconModel
import org.koin.compose.koinInject

@Composable
internal fun PreferredInstallerRow(preferredPackage: String?, highlighted: Boolean, onSelect: (String?) -> Unit) {
    val repository = koinInject<InstallerRepository>()
    var open by rememberSaveable { mutableStateOf(false) }
    var sources by remember { mutableStateOf(emptyList<InstallerSource>()) }
    LaunchedEffect(repository, open) { sources = repository.installerSources(InstallMode.NORMAL, null) }
    val selected = sources.firstOrNull { it.packageName == preferredPackage }
    val title = stringResource(R.string.install_preferred_source)
    val default = stringResource(R.string.navigation_default)
    SettingsClickRow(icon = R.drawable.apk_install, title = title, showChevron = true, highlighted = highlighted,
        subtitle = if (preferredPackage == null) default else selected?.label ?: stringResource(R.string.app_name),
        onClick = { open = true })
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(stringResource(R.string.install_preferred_source_desc), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp))
                (listOf(null) + sources).forEach { source ->
                    val checked = source?.packageName == preferredPackage
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                onSelect(source?.packageName)
                                open = false
                            }).padding(horizontal = 8.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = checked, onClick = null)
                        source?.let {
                            AsyncImage(AppIconModel(it.packageName), null, Modifier.size(24.dp))
                        }
                        Text(source?.label ?: default)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
