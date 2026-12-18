// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.freezer

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppGridDensity
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.AppListType
import com.valhalla.thor.domain.model.FreezeTier
import com.valhalla.thor.domain.model.freezeTier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.valhalla.asgard.components.ConnectedButtonGroup
import com.valhalla.asgard.components.ConnectedButtonGroupItem
import com.valhalla.thor.presentation.widgets.AppGridMetrics
import com.valhalla.thor.presentation.widgets.AppIcon
import com.valhalla.thor.presentation.widgets.AppRiskAction
import com.valhalla.thor.presentation.widgets.AppRiskDialog
import com.valhalla.thor.presentation.widgets.AppSearchBar
import com.valhalla.thor.presentation.widgets.gridMetricsFor
import kotlinx.coroutines.launch

/** Browses one app source at a time to edit watchlist membership, confirming risky additions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageFreezerSheet(
    allApps: List<AppInfo>,
    freezerPackageNames: Set<String>,
    searchQuery: String,
    gridDensity: AppGridDensity = AppGridDensity.DEFAULT,
    onSearchChange: (String) -> Unit,
    onToggle: (packageName: String, add: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedType by rememberSaveable { mutableStateOf(AppListType.USER) }

    // The app awaiting an add confirmation, or null. Plain remember rather than
    // rememberSaveable: AppInfo is not Saveable, and a dialog that survives process death would
    // outlive the list it was raised from anyway — losing it on rotation is the safe direction.
    var pendingApp by remember { mutableStateOf<AppInfo?>(null) }

    val filtered = remember(allApps, searchQuery, selectedType) {
        val typeFiltered = allApps.filter { it.isSystem == (selectedType == AppListType.SYSTEM) }
        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isEmpty()) typeFiltered
        else typeFiltered.filter {
            it.appName?.contains(trimmedQuery, ignoreCase = true) == true ||
                    it.packageName.contains(trimmedQuery, ignoreCase = true)
        }
    }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden
    )
    val coroutineScope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 48.dp, topEnd = 48.dp),
        tonalElevation = 0.dp,
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.union(WindowInsets.ime) }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.manage_freezer),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Black,
                    letterSpacing = (-1).sp
                )
                ConnectedButtonGroup(
                    items = AppListType.individualTypes.map { type ->
                        ConnectedButtonGroupItem.Icon(
                            icon = ImageVector.vectorResource(if (type == AppListType.USER) R.drawable.apps else R.drawable.android),
                            contentDescription = stringResource(
                                if (type == AppListType.USER) R.string.chip_user else R.string.chip_system
                            )
                        )
                    },
                    selectedIndex = AppListType.individualTypes.indexOf(selectedType),
                    onItemSelected = { selectedType = AppListType.individualTypes[it] },
                    modifier = Modifier.width(IntrinsicSize.Max)
                )
            }
            Spacer(Modifier.height(8.dp))

            AppSearchBar(
                query = searchQuery,
                onQueryChange = onSearchChange,
                modifier = Modifier.onFocusChanged { focusState ->
                    if (focusState.hasFocus) {
                        coroutineScope.launch {
                            sheetState.expand()
                        }
                    }
                }
            )
            Spacer(Modifier.height(4.dp))
        }

        val metrics = gridMetricsFor(gridDensity)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = metrics.minCellSize),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, bottom = 32.dp
            )
        ) {
            items(filtered.sortedBy { it.appName }, key = { it.packageName }) { app ->
                val inFreezer = app.packageName in freezerPackageNames
                FreezerAppPickerItem(
                    app = app,
                    selected = inFreezer,
                    metrics = metrics,
                    onClick = {
                        // Ask once, here, rather than on every later freeze. A watchlist entry
                        // is a standing instruction: the QS tile and the launcher Freeze-all
                        // shortcut act on it with no UI at all, so add time is the last moment
                        // a warning can reach the user. Removal is never gated — unfreezing is
                        // the way out of a bad state.
                        //
                        // Every add asks, not only the risky tiers. Joining the watchlist
                        // freezes the app there and then — that is the intended behaviour, but
                        // it is invisible, and a user who was part-way through something in the
                        // app loses whatever wasn't saved. The tier decides *which* question is
                        // asked; it no longer decides whether one is.
                        if (inFreezer) onToggle(app.packageName, false)
                        else pendingApp = app
                    }
                )
            }
        }
    }

    // Two questions, one gate, because the two dangers are different. A tiered app keeps the
    // shared risk dialog — blocked gets no confirm button, expert gets the red "Freeze anyway",
    // exactly as the freeze confirmation in the app info sheet does — and that copy is about the
    // *device*: what breaks when this package stops running. Everything else gets the plain
    // warning, which is about the *timing*: the app freezes on confirm, not later, so anything
    // unsaved in it is gone. Neither wording covers the other, which is why this is not one
    // dialog with a fifth branch.
    pendingApp?.let { app ->
        val confirmAdd = {
            onToggle(app.packageName, true)
            pendingApp = null
        }
        if (app.freezeTier == FreezeTier.NORMAL) {
            AlertDialog(
                onDismissRequest = { pendingApp = null },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.warning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = { Text(stringResource(R.string.freezer_add_warning_title)) },
                text = { Text(stringResource(R.string.freezer_add_warning_body)) },
                confirmButton = {
                    TextButton(onClick = confirmAdd) {
                        Text(stringResource(R.string.proceed))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingApp = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        } else {
            AppRiskDialog(
                app = app,
                action = AppRiskAction.Freeze,
                onConfirm = confirmAdd,
                onDismiss = { pendingApp = null }
            )
        }
    }
}

/**
 * One tappable app tile in a picker grid.
 *
 * Shared with the freeze-profile editor rather than duplicated: both grids answer the same
 * question ("is this app in the list I'm building?"), and a second copy is how the two drift
 * into looking like different controls for the same gesture.
 */
@Composable
internal fun FreezerAppPickerItem(
    app: AppInfo,
    selected: Boolean,
    metrics: AppGridMetrics = gridMetricsFor(AppGridDensity.DEFAULT),
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(metrics.outerPadding)
            .clip(RoundedCornerShape(metrics.cornerRadius))
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(metrics.innerPadding)
    ) {
        Box {
            AppIcon(app.packageName, app.enabled, app.isSuspended, metrics.iconSize)
            if (selected) {
                Icon(
                    painter = painterResource(R.drawable.check_circle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(metrics.selectionSize)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                )
            }
        }
        // Not metrics.labelSpacing: this picker has always sat 2 dp tighter than the browsing
        // grid, and folding the two together would move the default rendering — which is the one
        // thing a density setting must not do to a user who never opens it.
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.appName ?: app.packageName,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}
