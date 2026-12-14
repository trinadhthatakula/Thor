// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valhalla.thor.R
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.presentation.settings.VisionSettingsRow
import com.valhalla.thor.presentation.settings.labelRes
import org.koin.compose.koinInject

@Composable
internal fun WandaModePanel(
    home: HomeUiState,
    select: (PrivilegeMode) -> Unit,
    onOpenVisionSettings: () -> Unit,
) {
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
                val selected = home.activePrivilegeMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { select(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                    } else null,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                )
            }
        }
    }
    if (home.preferredMode != null && home.preferredMode != home.activePrivilegeMode) {
        Text(stringResource(R.string.wanda_preference, stringResource(home.preferredMode.labelRes),
            stringResource((home.activePrivilegeMode ?: PrivilegeMode.NONE).labelRes)))
    }
    VisionSettingsRow(onClick = onOpenVisionSettings)
}
