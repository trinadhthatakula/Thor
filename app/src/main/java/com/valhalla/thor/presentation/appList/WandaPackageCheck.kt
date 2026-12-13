// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.appList

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.R
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun WandaPackageCheck(packageName: String) {
    val privileges = koinInject<PrivilegeStateProvider>()
    val state by privileges.state.collectAsStateWithLifecycle()
    if (state.active != PrivilegeMode.WANDA || !Wadb.isSupported()) return
    val connection = koinInject<WandaConnection>()
    val scope = rememberCoroutineScope()
    var result by remember(packageName) { mutableIntStateOf(0) }
    var busy by remember(packageName) { mutableStateOf(false) }
    Column {
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    if (privileges.state.value.active != PrivilegeMode.WANDA) return@launch
                    result = when (connection.installed(packageName)) {
                        true -> R.string.wanda_installed
                        false -> R.string.wanda_absent
                        null -> R.string.wanda_unverified
                    }
                } finally { busy = false }
            }
        }) { Text(stringResource(R.string.wanda_check, thorUserId)) }
        if (result != 0) Text(stringResource(result, packageName, thorUserId))
    }
}
