// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.home.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.valhalla.thor.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.presentation.home.InstallerSlice
import com.valhalla.thor.util.UiText

private data class ChartSlice(
    val installerPackageName: String?,
    val label: UiText,
    val count: Int,
    val color: Color
)

/**
 * The installation-source breakdown on Home.
 *
 * [onInstallerClick] fires for a bar that names one installer, and is how the chart stopped being
 * read-only. Others opens a list of the individual sources in that segment.
 */
@Composable
fun AppDistributionChart(
    slices: List<InstallerSlice>,
    onInstallerClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    scope: String = ""
) {
    val colorScheme = MaterialTheme.colorScheme

    // 1. Prepare Data & Colors
    val chartSlices = remember(slices, colorScheme) {
        slices.sortedByDescending { it.count }.mapIndexed { index, slice ->
            val installer = slice.installerPackageName
            // Keyed on the installer id rather than the display label, so a translated or
            // device-supplied name can never silently move a bar to a different colour.
            val color = when {
                installer == null -> colorScheme.error
                installer == Installers.PLAY_STORE -> colorScheme.primary
                installer == Installers.F_DROID -> colorScheme.secondary
                installer in Installers.PACKAGE_INSTALLERS -> colorScheme.tertiary
                else -> {
                    val colors = listOf(
                        colorScheme.primary,
                        colorScheme.secondary,
                        colorScheme.tertiary,
                        colorScheme.error,
                        colorScheme.outline,
                        colorScheme.inversePrimary
                    )
                    colors[index % colors.size]
                }
            }
            ChartSlice(installer, slice.label, slice.count, color)
        }
    }

    var showOthers by remember(slices) { mutableStateOf(false) }
    val select: (String?) -> Unit = { id ->
        if (id == null) showOthers = true else onInstallerClick(id)
    }
    if (showOthers) {
        AlertDialog(
            onDismissRequest = { showOthers = false },
            title = { Text(stringResource(R.string.others)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    slices.firstOrNull { it.installerPackageName == null }?.sources.orEmpty().forEach { source ->
                        TextButton(onClick = {
                            showOthers = false
                            onInstallerClick(requireNotNull(source.installerPackageName))
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(source.label.asString(), Modifier.weight(1f))
                            Text(source.count.toString())
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showOthers = false }) { Text(stringResource(R.string.done)) } },
        )
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(32.dp)
    ) {
        // 1. The Horizontal Bar
        DistributionBar(slices = chartSlices, onSelect = select, scope = scope)

        // 2. The Legend Grid
        LegendGrid(slices = chartSlices, onInstallerClick = select, scope = scope)
    }
}

@Composable
private fun DistributionBar(
    slices: List<ChartSlice>,
    onSelect: (String?) -> Unit,
    scope: String,
    modifier: Modifier = Modifier
) {
    val total = slices.sumOf { it.count }.toFloat()
    var startAnimation by remember { mutableFloatStateOf(0f) }

    val animatedProgress by animateFloatAsState(
        targetValue = startAnimation,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "barAnimation"
    )

    LaunchedEffect(Unit) {
        startAnimation = 1f
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color.Black.copy(alpha = 0.5f))
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            slices.forEachIndexed { index, slice ->
                val weight = if (total > 0) slice.count / total else 0f
                val animWeight = weight * animatedProgress
                if (animWeight > 0f) {
                    val description = listOf(slice.label.asString(), slice.count.toString(), scope).joinToString(", ")
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .weight(animWeight)
                            .background(slice.color)
                            .clickable(role = Role.Button) { onSelect(slice.installerPackageName) }
                            .semantics { contentDescription = description }
                            .padding(end = if (index < slices.lastIndex) 4.dp else 0.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendGrid(
    slices: List<ChartSlice>,
    onInstallerClick: (String?) -> Unit,
    scope: String,
    modifier: Modifier = Modifier
) {
    val textScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 320.dp * textScale + 16.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            slices.chunked(columns).forEach { rowSlices ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    rowSlices.forEach { slice ->
                        LegendItem(slice, onInstallerClick, scope, Modifier.weight(1f))
                    }
                    if (rowSlices.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LegendItem(
    slice: ChartSlice,
    onInstallerClick: (String?) -> Unit,
    scope: String,
    modifier: Modifier = Modifier
) {
    val installer = slice.installerPackageName
    val description = listOf(slice.label.asString(), slice.count.toString(), scope).joinToString(", ")

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { onInstallerClick(installer) }
            .semantics { contentDescription = description }
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(slice.color, CircleShape)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = slice.label.asString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold,
                // Let long names wrap; these labels identify navigation destinations.
            )
            Text(
                text = slice.count.toString(),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}
