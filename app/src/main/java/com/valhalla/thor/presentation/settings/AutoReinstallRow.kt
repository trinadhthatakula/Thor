// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.presentation.utils.AppIconModel
import org.koin.compose.koinInject

@Composable
internal fun AutoReinstallRow(
    checked: Boolean,
    enabled: Boolean,
    selectedInstallerPackage: String?,
    highlighted: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onSelectInstaller: (String?) -> Unit,
    repository: InstallerRepository = koinInject(),
) {
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var sources by remember { mutableStateOf(emptyList<InstallerSource>()) }
    LaunchedEffect(enabled) { if (!enabled) pickerOpen = false }
    LaunchedEffect(repository, enabled && checked, pickerOpen) {
        if ((enabled && checked) || pickerOpen) {
            sources = repository.installerSources(InstallMode.NORMAL, null)
        }
    }

    val effectivePackage = selectedInstallerPackage ?: Installers.PLAY_STORE
    val playStoreFallbackLabel = stringResource(R.string.auto_reinstall_play_store)
    val playStoreLabel = sources.firstOrNull { it.packageName == Installers.PLAY_STORE }?.label
        ?: playStoreFallbackLabel
    val effectiveLabel = when (effectivePackage) {
        Installers.PLAY_STORE -> playStoreLabel
        else -> sources.firstOrNull { it.packageName == effectivePackage }?.label ?: effectivePackage
    }
    val fallbackIcon = painterResource(R.drawable.apk_install)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(rowContainerColor(highlighted))
            .alpha(if (enabled) 1f else 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                SettingsIconBox(R.drawable.settings_backup_restore)
                Spacer(Modifier.width(16.dp))
                Column {
                    RowTitle(stringResource(R.string.auto_reinstall))
                    RowSubtitle(
                        stringResource(
                            if (enabled) R.string.auto_reinstall_desc
                            else R.string.setting_requires_root_or_shizuku
                        )
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
            )
        }

        AnimatedVisibility(visible = enabled && checked) {
            Column {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { pickerOpen = true }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AsyncImage(
                        model = AppIconModel(effectivePackage),
                        contentDescription = null,
                        fallback = fallbackIcon,
                        error = fallbackIcon,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.auto_reinstall_target_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = effectiveLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(R.string.export_change),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (!enabled || !pickerOpen) return
    val playOption = InstallerSource(Installers.PLAY_STORE, playStoreLabel)
    val availableOtherSources = sources.filter { it.packageName != Installers.PLAY_STORE }
    val missingSelected = selectedInstallerPackage
        ?.takeIf { pkg -> pkg != Installers.PLAY_STORE && availableOtherSources.none { it.packageName == pkg } }
        ?.let { listOf(InstallerSource(it, it)) }
        .orEmpty()
    val options = listOf(playOption) + availableOtherSources + missingSelected
    InstallerSourcePickerDialog(
        title = stringResource(R.string.auto_reinstall_target_title),
        description = stringResource(R.string.auto_reinstall_target_desc),
        options = options,
        isSelected = { source -> source?.packageName == effectivePackage },
        defaultLabel = playStoreLabel,
        onSelect = { source ->
            val chosen = source?.packageName?.takeUnless { it == Installers.PLAY_STORE }
            onSelectInstaller(chosen)
            pickerOpen = false
        },
        onDismiss = { pickerOpen = false },
    )
}
