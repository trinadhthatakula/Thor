// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.installer

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valhalla.thor.R
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.supportsReviewedShellOptions

@Composable
internal fun BatchInstallReview(
    rows: List<InstallGroupRow>,
    mode: InstallMode,
    active: Boolean,
    onConsent: (Int, Boolean) -> Unit,
    onInstall: (Boolean) -> Unit,
    onDone: () -> Unit,
) {
    rows.forEachIndexed { index, row ->
        val group = row.group
        val meta = group.analysis?.metadata
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(meta?.label ?: group.name, style = MaterialTheme.typography.titleMedium)
                if (meta != null) {
                    Text(meta.packageName, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.install_version_apk_count, meta.version, group.fileCount), style = MaterialTheme.typography.bodySmall)
                }
                group.problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                when (row.status) {
                    GroupStatus.INSTALLED -> Text(stringResource(R.string.install_success))
                    GroupStatus.INSTALLING -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    GroupStatus.FAILED, GroupStatus.UNCONFIRMED -> row.error?.let {
                        Text(it.asString(), color = MaterialTheme.colorScheme.error)
                    }
                    GroupStatus.READY -> Unit
                }
                if (meta?.testOnly == true && row.status in listOf(GroupStatus.READY, GroupStatus.FAILED) && !active) {
                    if (mode.supportsReviewedShellOptions) TestOnlyConsent(row.allowTest) { onConsent(index, it) }
                    else Text(stringResource(R.string.install_test_only_route))
                }
            }
        }
    }
    val ready = rows.count { it.status == GroupStatus.READY && it.eligible(mode) }
    if (ready > 0) Button(onClick = { onInstall(false) }, enabled = !active) {
        Text(stringResource(R.string.install_action_install) + " ($ready)")
    }
    val failed = rows.count { it.status == GroupStatus.FAILED && it.eligible(mode) }
    if (failed > 0) Button(onClick = { onInstall(true) }, enabled = !active) {
        Text(stringResource(R.string.retry_label) + " ($failed)")
    }
    OutlinedButton(onClick = onDone, enabled = !active) { Text(stringResource(R.string.done)) }
}
