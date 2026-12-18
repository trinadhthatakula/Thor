// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.freezer

import com.valhalla.thor.presentation.navigation.LocalFloatingNavigationClearance

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.isActive
import com.valhalla.thor.domain.model.isFrozen
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import com.valhalla.thor.R
import com.valhalla.thor.presentation.common.OperationFeedbackHost
import com.valhalla.thor.presentation.common.OperationMessage
import com.valhalla.thor.presentation.common.rememberOperationFeedback
import com.valhalla.thor.domain.model.AppClickAction
import com.valhalla.thor.presentation.widgets.AppTypeFilter
import com.valhalla.thor.domain.model.MultiAppAction
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.FreezeProfile
import com.valhalla.thor.presentation.queue.QueueNavigationButton
import com.valhalla.thor.presentation.utils.ObserveAsEvents
import com.valhalla.thor.presentation.widgets.AppInfoSheet
import com.valhalla.thor.presentation.widgets.AppItemGrid
import com.valhalla.thor.presentation.widgets.AppItemList
import com.valhalla.thor.presentation.widgets.AppSearchBar
import com.valhalla.thor.presentation.widgets.DraggableLazyScrollbar
import com.valhalla.thor.presentation.widgets.ScrollbarDraggingGutterWidth
import com.valhalla.thor.presentation.widgets.ScrollbarRestingGutterWidth
import com.valhalla.thor.presentation.widgets.appGridLayoutFor
import com.valhalla.thor.presentation.widgets.gridMetricsFor
import com.valhalla.thor.presentation.widgets.FreezerPromptSnackbar
import com.valhalla.thor.presentation.widgets.ScrollToTopOnChange
import org.koin.androidx.compose.koinViewModel

/** Sentinel id for "the editor is open on a profile that does not exist yet". */
private const val NEW_PROFILE_ID = -1L

/** Shows watchlisted apps and profile actions, keeping list tails and controls above floating navigation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreezerScreen(
    modifier: Modifier = Modifier,
    viewModel: FreezerViewModel = koinViewModel(),
    sharedTransitionScope: SharedTransitionScope? = null,
    onAppAction: (AppClickAction) -> Unit = {},
    onMultiAppAction: (MultiAppAction) -> Unit = {},
    onNavigateToQueue: () -> Unit = {},
) {
    val scoped: CrossUserFreezerViewModel = koinViewModel()
    val users by scoped.state.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val snackbar = remember { SnackbarHostState() }
    val scopeMessage = users.message?.let { stringResource(it) }
    LaunchedEffect(owner, scoped) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                scoped.discover()
                delay(4_000)
            }
        }
    }
    LaunchedEffect(scopeMessage) {
        val message = scopeMessage ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        scoped.consumeMessage()
    }
    val onScopeSelected: (com.valhalla.thor.domain.model.FreezerUser?) -> Unit = { user ->
        viewModel.clearSelection()
        viewModel.updateSearchQuery("")
        scoped.select(user)
    }
    Box(modifier.fillMaxSize()) {
        val selected = users.selected
        key(selected?.serial) {
            if (selected == null) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                CurrentUserFreezerScreen(
                    Modifier, state, viewModel, sharedTransitionScope, onAppAction, onMultiAppAction, onNavigateToQueue,
                    userPicker = {
                        FreezerUserPicker(users.users, null, onScopeSelected,
                            Modifier.padding(horizontal = 24.dp))
                    },
                )
            } else {
                CrossUserFreezerContent(
                    user = selected,
                    state = users,
                    viewModel = scoped,
                    onNavigateToQueue = onNavigateToQueue,
                    onScopeSelected = onScopeSelected,
                )
            }
        }
        if (users.message != null) {
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(
                bottom = LocalFloatingNavigationClearance.current + 12.dp,
            ))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CurrentUserFreezerScreen(
    modifier: Modifier,
    state: FreezerUiState,
    viewModel: FreezerViewModel = koinViewModel(),
    sharedTransitionScope: SharedTransitionScope?,
    onAppAction: (AppClickAction) -> Unit,
    onMultiAppAction: (MultiAppAction) -> Unit,
    onNavigateToQueue: () -> Unit,
    userPicker: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val operationFeedback = rememberOperationFeedback()
    val profileAssignment: ProfileAssignmentViewModel = koinViewModel(key = "freezer-profile-assignment")
    val assignmentState by profileAssignment.uiState.collectAsStateWithLifecycle()
    ProfileAssignmentHost(profileAssignment) { message ->
        viewModel.clearSelection()
        operationFeedback.show(message)
    }
    val hasPrivilege = state.isRoot || state.isShizuku || state.isDhizuku || state.isWanda
    val noDisabledAppsFoundMessage = stringResource(R.string.no_disabled_apps_found)

    var selectedPackageName by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedAppInfo =
        selectedPackageName?.let { pkg -> state.freezerApps.find { it.packageName == pkg } }

    var activeOverlay by rememberSaveable(stateSaver = FreezerSheetOverlaySaver) {
        mutableStateOf<FreezerSheetOverlay>(FreezerSheetOverlay.None)
    }
    var nextEditorSession by rememberSaveable { mutableIntStateOf(0) }

    val openProfileEditor: (Long, Set<String>, Boolean) -> Unit = { profileId, seed, returnsToList ->
        nextEditorSession++
        activeOverlay = FreezerSheetOverlay.ProfileEditor(
            profileId = profileId,
            seed = seed,
            returnsToList = returnsToList,
            session = nextEditorSession,
        )
    }
    val closeProfileEditor = {
        val returnsToList = (activeOverlay as? FreezerSheetOverlay.ProfileEditor)?.returnsToList == true
        viewModel.updateProfileEditorSearch("")
        activeOverlay = if (returnsToList) FreezerSheetOverlay.Profiles else FreezerSheetOverlay.None
    }

    var hasCheckedAutoPrompt by rememberSaveable { mutableStateOf(false) }
    var freezerPrompt by remember { mutableStateOf<FreezerPrompt?>(null) }

    val display = remember(
        state.freezerApps,
        state.searchQuery,
        state.appListType,
        state.multiSelection,
        state.bulkFreezerBothAppTypes,
        state.allInstalledApps,
        state.freezerPackageNames,
    ) {
        deriveFreezerDisplayState(state)
    }

    LaunchedEffect(
        state.isLoading,
        state.hasShownDisabledAppsPrompt,
        display.disabledAppsNotInFreezer,
        activeOverlay,
    ) {
        if (activeOverlay == FreezerSheetOverlay.ImportDisabled) {
            hasCheckedAutoPrompt = true
        } else if (
            !state.isLoading && !state.hasShownDisabledAppsPrompt && !hasCheckedAutoPrompt &&
            activeOverlay == FreezerSheetOverlay.None &&
            display.disabledAppsNotInFreezer.isNotEmpty()
        ) {
            activeOverlay = FreezerSheetOverlay.ImportDisabled
            hasCheckedAutoPrompt = true
        }
    }

    val navigationClearance = LocalFloatingNavigationClearance.current
    var bottomToolbarHeightPx by remember(display.hasSelection) { mutableIntStateOf(0) }
    val scrollbarBottomInset = maxOf(
        if (display.hasSelection) 120.dp else 64.dp,
        with(LocalDensity.current) { bottomToolbarHeightPx.toDp() },
    ) + 24.dp + navigationClearance

    ObserveAsEvents(viewModel.events) { event ->
        when (event) {
            is FreezerEvent.ShowToast ->
                operationFeedback.show(
                    OperationMessage(event.message, event.isSuccess),
                    allowSupport = freezerPrompt == null && !display.hasSelection,
                )

            is FreezerEvent.ShowFreezerPrompt ->
                freezerPrompt = FreezerPrompt(event.packageName, event.appName)

            is FreezerEvent.ProfileSaveSucceeded ->
                if ((activeOverlay as? FreezerSheetOverlay.ProfileEditor)?.session == event.editorSession) {
                    closeProfileEditor()
                }
        }
    }

    BackHandler(display.hasSelection) {
        viewModel.clearSelection()
    }

    Scaffold(
        snackbarHost = {
            OperationFeedbackHost(
                operationFeedback,
                enabled = freezerPrompt == null && !display.hasSelection,
                modifier = Modifier.padding(bottom = navigationClearance),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                FreezerHeader(
                    state = state,
                    display = display,
                    onSelectAll = { checked ->
                        if (checked) viewModel.selectAll(display.displayedApps.map { it.packageName })
                        else viewModel.clearSelection()
                    },
                    onClearSelection = viewModel::clearSelection,
                    onNavigateToQueue = onNavigateToQueue,
                    onUpdateListType = viewModel::updateListType,
                )

                userPicker()

                AppSearchBar(
                    query = state.searchQuery,
                    onQueryChange = viewModel::updateSearchQuery,
                    onOpenConfig = { activeOverlay = FreezerSheetOverlay.Settings },
                )

                val animatedVisibilityScope = LocalNavAnimatedContentScope.current
                val onItemClick: (AppInfo) -> Unit = { app ->
                    if (display.hasSelection) viewModel.toggleSelection(app.packageName)
                    else selectedPackageName = app.packageName
                }
                if (display.displayedApps.isEmpty() && !state.isLoading) {
                    FreezerEmptyState(
                        hasAnyFreezerApps = state.freezerApps.isNotEmpty(),
                        hasAnyProfiles = state.profiles.isEmpty(),
                        modifier = Modifier.weight(1f),
                    )
                } else if (state.isGrid) {
                    FreezerAppGrid(
                        state = state,
                        displayedApps = display.displayedApps,
                        navigationClearance = navigationClearance,
                        scrollbarBottomInset = scrollbarBottomInset,
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        onItemClick = onItemClick,
                        onItemLongClick = { viewModel.toggleSelection(it.packageName) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                } else {
                    FreezerAppList(
                        state = state,
                        displayedApps = display.displayedApps,
                        navigationClearance = navigationClearance,
                        scrollbarBottomInset = scrollbarBottomInset,
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        onItemClick = onItemClick,
                        onItemLongClick = { viewModel.toggleSelection(it.packageName) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }

            FreezerFloatingActionArea(
                state = state,
                display = display,
                hasPrivilege = hasPrivilege,
                freezerPrompt = freezerPrompt,
                canAssignProfiles = assignmentState.profiles.isNotEmpty() && !assignmentState.profilesLoadFailed,
                navigationClearance = navigationClearance,
                onAddPromptApp = { pkg ->
                    viewModel.addToFreezer(pkg)
                    freezerPrompt = null
                },
                onDismissPrompt = { freezerPrompt = null },
                onClearSelection = viewModel::clearSelection,
                onOpenProfileAssignment = { profileAssignment.open(display.selectedApps) },
                onRemoveSelectedFromFreezer = {
                    viewModel.removeFromFreezer(display.selectedApps.mapTo(mutableSetOf()) { it.packageName })
                },
                onSaveSelectionAsProfile = {
                    openProfileEditor(NEW_PROFILE_ID, display.selectedApps.mapTo(mutableSetOf()) { it.packageName }, false)
                    viewModel.clearSelection()
                },
                onOpenManageSheet = { activeOverlay = FreezerSheetOverlay.Manage },
                onOpenProfilesSheet = { activeOverlay = FreezerSheetOverlay.Profiles },
                onMultiAppAction = { action ->
                    viewModel.clearSelection()
                    onMultiAppAction(action)
                },
                onBottomToolbarHeightPx = { bottomToolbarHeightPx = it },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    selectedAppInfo?.let { app ->
        AppInfoSheet(
            appInfo = app,
            isRoot = state.isRoot,
            isShizuku = state.isShizuku,
            isDhizuku = state.isDhizuku,
            isWanda = state.isWanda,
            isInFreezer = app.packageName in state.freezerPackageNames,
            freezerRemoveLabelRes = R.string.action_unfreeze_and_remove,
            onDismiss = { selectedPackageName = null },
            onToggleFreezerMembership = {
                viewModel.toggleManaged(
                    app.packageName,
                    add = app.packageName !in state.freezerPackageNames,
                )
                selectedPackageName = null
            },
            onAppAction = { action ->
                when (action) {
                    is AppClickAction.Freeze ->
                        viewModel.freezeSingleApp(
                            app.packageName,
                            app.appName,
                            inFreezer = app.packageName in state.freezerPackageNames,
                        )

                    is AppClickAction.UnFreeze ->
                        viewModel.unfreezeSingleApp(app.packageName, app.appName)

                    is AppClickAction.AddToHomeScreen -> {
                        viewModel.pinAppToLauncher(app)
                        selectedPackageName = null
                    }

                    else -> onAppAction(action)
                }
            },
        )
    }

    FreezerOverlays(
        state = state,
        display = display,
        hasPrivilege = hasPrivilege,
        activeOverlay = activeOverlay,
        viewModel = viewModel,
        onOverlayChange = { next ->
            if (next == FreezerSheetOverlay.ImportDisabled ||
                activeOverlay == FreezerSheetOverlay.ImportDisabled
            ) {
                hasCheckedAutoPrompt = true
            }
            activeOverlay = next
        },
        onOpenProfileEditor = openProfileEditor,
        onCloseProfileEditor = closeProfileEditor,
        onMultiAppAction = onMultiAppAction,
        onShowNoDisabledAppsToast = {
            Toast.makeText(context, noDisabledAppsFoundMessage, Toast.LENGTH_SHORT).show()
        },
    )
}

@Composable
private fun FreezerHeader(
    state: FreezerUiState,
    display: FreezerDisplayState,
    onSelectAll: (Boolean) -> Unit,
    onClearSelection: () -> Unit,
    onNavigateToQueue: () -> Unit,
    onUpdateListType: (com.valhalla.thor.domain.model.AppListType) -> Unit,
) {
    if (display.hasSelection) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = display.displayedApps.isNotEmpty() &&
                    display.displayedApps.all { it.packageName in state.multiSelection },
                onCheckedChange = onSelectAll,
            )
            Text(
                text = stringResource(R.string.selected_count, display.selectedApps.size),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
            )
            FilledTonalIconButton(onClick = onClearSelection) {
                Icon(
                    painterResource(R.drawable.round_close),
                    stringResource(R.string.cd_close),
                )
            }
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    painter = painterResource(R.drawable.frozen),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.freezer),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = (-1).sp,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .basicMarquee(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueNavigationButton(onClick = onNavigateToQueue)
                AppTypeFilter(
                    selection = state.appListType,
                    onSelectionChanged = onUpdateListType,
                    multiSelectEnabled = state.combinedAppListsEnabled,
                )
            }
        }
    }
}

@Composable
private fun FreezerEmptyState(
    hasAnyFreezerApps: Boolean,
    hasAnyProfiles: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                painter = painterResource(R.drawable.frozen),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            )
            Spacer(Modifier.size(12.dp))
            Text(
                if (!hasAnyFreezerApps) stringResource(R.string.no_apps_in_freezer)
                else stringResource(R.string.no_matching_apps_freezer),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!hasAnyFreezerApps) {
                Text(
                    stringResource(R.string.add_to_freezer_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
                if (hasAnyProfiles) {
                    Spacer(Modifier.size(24.dp))
                    Text(
                        stringResource(R.string.no_profiles_yet),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.no_profiles_yet_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FreezerAppGrid(
    state: FreezerUiState,
    displayedApps: List<AppInfo>,
    navigationClearance: androidx.compose.ui.unit.Dp,
    scrollbarBottomInset: androidx.compose.ui.unit.Dp,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: androidx.compose.animation.AnimatedVisibilityScope?,
    onItemClick: (AppInfo) -> Unit,
    onItemLongClick: (AppInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = gridMetricsFor(state.gridDensity)
    val gridState = rememberLazyGridState()
    var gridScrollbarDragging by remember(
        state.searchQuery,
        state.appListType,
        state.gridDensity,
    ) { mutableStateOf(false) }
    val scrollbarGutterWidth = if (gridScrollbarDragging) {
        ScrollbarDraggingGutterWidth
    } else {
        ScrollbarRestingGutterWidth
    }

    ScrollToTopOnChange(state.searchQuery, state.appListType) {
        gridState.scrollToItem(0)
    }

    BoxWithConstraints(modifier) {
        val gridLayout = appGridLayoutFor(
            constraints.maxWidth,
            metrics,
            LocalDensity.current,
            scrollbarGutterWidth,
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridLayout.columns),
            state = gridState,
            contentPadding = PaddingValues(
                bottom = 100.dp + navigationClearance,
                top = 8.dp,
                end = scrollbarGutterWidth,
            ),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(displayedApps, key = { it.packageName }) { app ->
                AppItemGrid(
                    app = app,
                    isSelected = app.packageName in state.multiSelection,
                    onClick = { onItemClick(app) },
                    onLongClick = { onItemLongClick(app) },
                    metrics = metrics,
                    horizontalInnerPadding = gridLayout.horizontalInnerPadding,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            }
        }
        key(state.searchQuery, state.appListType, state.gridDensity) {
            DraggableLazyScrollbar(
                state = gridState,
                modifier = Modifier.align(Alignment.CenterEnd).padding(bottom = scrollbarBottomInset),
                onDraggingChange = { gridScrollbarDragging = it },
            )
        }
    }
}

@Composable
private fun FreezerAppList(
    state: FreezerUiState,
    displayedApps: List<AppInfo>,
    navigationClearance: androidx.compose.ui.unit.Dp,
    scrollbarBottomInset: androidx.compose.ui.unit.Dp,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: androidx.compose.animation.AnimatedVisibilityScope?,
    onItemClick: (AppInfo) -> Unit,
    onItemLongClick: (AppInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var listScrollbarDragging by remember(
        state.searchQuery,
        state.appListType,
    ) { mutableStateOf(false) }
    val scrollbarGutterWidth = if (listScrollbarDragging) {
        ScrollbarDraggingGutterWidth
    } else {
        ScrollbarRestingGutterWidth
    }

    ScrollToTopOnChange(state.searchQuery, state.appListType) {
        listState.scrollToItem(0)
    }

    Box(modifier) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                bottom = 100.dp + navigationClearance,
                top = 8.dp,
                end = scrollbarGutterWidth,
            ),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(displayedApps, key = { it.packageName }) { app ->
                AppItemList(
                    app = app,
                    isSelected = app.packageName in state.multiSelection,
                    onClick = { onItemClick(app) },
                    onLongClick = { onItemLongClick(app) },
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            }
        }
        key(state.searchQuery, state.appListType) {
            DraggableLazyScrollbar(
                state = listState,
                modifier = Modifier.align(Alignment.CenterEnd).padding(bottom = scrollbarBottomInset),
                onDraggingChange = { listScrollbarDragging = it },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FreezerFloatingActionArea(
    state: FreezerUiState,
    display: FreezerDisplayState,
    hasPrivilege: Boolean,
    freezerPrompt: FreezerPrompt?,
    canAssignProfiles: Boolean,
    navigationClearance: androidx.compose.ui.unit.Dp,
    onAddPromptApp: (String) -> Unit,
    onDismissPrompt: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenProfileAssignment: () -> Unit,
    onRemoveSelectedFromFreezer: () -> Unit,
    onSaveSelectionAsProfile: () -> Unit,
    onOpenManageSheet: () -> Unit,
    onOpenProfilesSheet: () -> Unit,
    onMultiAppAction: (MultiAppAction) -> Unit,
    onBottomToolbarHeightPx: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        FreezerPromptSnackbar(
            visible = freezerPrompt != null,
            appName = freezerPrompt?.appName,
            onAddToFreezer = { freezerPrompt?.let { onAddPromptApp(it.packageName) } },
            onDismiss = onDismissPrompt,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp + navigationClearance),
        )

        if (display.hasSelection) {
            FreezerSelectToolBox(
                selected = display.selectedApps,
                actionOrder = state.multiActionsOrder,
                hiddenActions = state.hiddenMultiActions,
                isRoot = state.isRoot,
                isShizuku = state.isShizuku,
                isDhizuku = state.isDhizuku,
                isWanda = state.isWanda,
                freezerMode = state.freezerMode,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp + navigationClearance)
                    .onSizeChanged { onBottomToolbarHeightPx(it.height) },
                onCancel = onClearSelection,
                onAddToProfiles = if (canAssignProfiles) onOpenProfileAssignment else null,
                onRemoveFromFreezer = onRemoveSelectedFromFreezer,
                onSaveAsProfile = onSaveSelectionAsProfile,
                onMultiAppAction = onMultiAppAction,
            )
        } else {
            HorizontalFloatingToolbar(
                expanded = true,
                colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                    toolbarContainerColor = MaterialTheme.colorScheme.primary,
                    toolbarContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 16.dp + navigationClearance, end = 16.dp)
                    .onSizeChanged { onBottomToolbarHeightPx(it.height) },
                content = {
                    val iconButtonColors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.38f),
                    )
                    IconButton(
                        onClick = {
                            onMultiAppAction(
                                MultiAppAction.Freeze(
                                    display.appsToFreeze,
                                    useSuspend = state.freezerMode == FreezerMode.SUSPEND,
                                )
                            )
                        },
                        enabled = display.hasEnabled && hasPrivilege,
                        colors = iconButtonColors,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.frozen),
                            contentDescription = stringResource(R.string.action_freeze),
                        )
                    }
                    IconButton(
                        onClick = onOpenManageSheet,
                        colors = iconButtonColors,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AddCircle,
                            contentDescription = stringResource(R.string.add_to_freezer),
                        )
                    }
                    IconButton(
                        onClick = onOpenProfilesSheet,
                        colors = iconButtonColors,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.list_alt),
                            contentDescription = stringResource(R.string.freeze_profiles),
                        )
                    }
                    IconButton(
                        onClick = { onMultiAppAction(MultiAppAction.UnFreeze(display.appsToUnfreeze)) },
                        enabled = display.hasDisabled && hasPrivilege,
                        colors = iconButtonColors,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.unfreeze),
                            contentDescription = stringResource(R.string.action_unfreeze),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun FreezerOverlays(
    state: FreezerUiState,
    display: FreezerDisplayState,
    hasPrivilege: Boolean,
    activeOverlay: FreezerSheetOverlay,
    viewModel: FreezerViewModel,
    onOverlayChange: (FreezerSheetOverlay) -> Unit,
    onOpenProfileEditor: (Long, Set<String>, Boolean) -> Unit,
    onCloseProfileEditor: () -> Unit,
    onMultiAppAction: (MultiAppAction) -> Unit,
    onShowNoDisabledAppsToast: () -> Unit,
) {
    when (activeOverlay) {
        FreezerSheetOverlay.None -> Unit

        FreezerSheetOverlay.Manage -> {
            ManageFreezerSheet(
                allApps = state.allInstalledApps,
                freezerPackageNames = state.freezerPackageNames,
                searchQuery = state.manageSheetSearchQuery,
                gridDensity = state.gridDensity,
                onSearchChange = viewModel::updateManageSheetSearch,
                onToggle = { pkg, add -> viewModel.toggleManaged(pkg, add) },
                onDismiss = { onOverlayChange(FreezerSheetOverlay.None) },
            )
        }

        FreezerSheetOverlay.Profiles -> {
            FreezeProfilesSheet(
                profiles = state.profiles,
                allApps = state.allInstalledApps,
                runningRequests = state.runningRequests,
                hasPrivilege = hasPrivilege,
                isWorking = state.profileSaveInFlight || state.profileRemovalRecovery != null,
                onRun = viewModel::runProfile,
                isProfilePinned = viewModel::isProfileShortcutPinned,
                onPin = if (!state.disableShortcuts && viewModel.isPinSupported()) viewModel::pinProfileShortcut else null,
                onKill = { apps ->
                    onOverlayChange(FreezerSheetOverlay.None)
                    onMultiAppAction(MultiAppAction.Kill(apps))
                },
                onCreate = { onOpenProfileEditor(NEW_PROFILE_ID, emptySet(), true) },
                onEdit = { profile -> onOpenProfileEditor(profile.id, emptySet(), true) },
                onDelete = viewModel::deleteProfile,
                onDismiss = { onOverlayChange(FreezerSheetOverlay.None) },
            )
        }

        is FreezerSheetOverlay.ProfileEditor -> {
            val editing: FreezeProfile? = state.profiles.firstOrNull { it.id == activeOverlay.profileId }
            FreezeProfileEditorSheet(
                profile = editing,
                initialSelection = activeOverlay.seed,
                existingNames = state.profiles.map { it.name },
                allApps = state.allInstalledApps,
                searchQuery = state.profileEditorSearchQuery,
                gridDensity = state.gridDensity,
                onSearchChange = viewModel::updateProfileEditorSearch,
                isSaving = state.profileSaveInFlight || state.profileRemovalRecovery != null,
                onSave = { name, packageNames, icon ->
                    if (editing == null) viewModel.createProfile(activeOverlay.session, name, packageNames, icon)
                    else viewModel.updateProfile(activeOverlay.session, editing.id, name, packageNames, icon)
                },
                onDismiss = onCloseProfileEditor,
            )
        }

        FreezerSheetOverlay.Settings -> {
            FreezerSettingsSheet(
                isGrid = state.isGrid,
                autoFreezeEnabled = state.autoFreezeEnabled,
                hasPrivilege = hasPrivilege,
                showImportDisabledApps = display.disabledAppsNotInFreezer.isNotEmpty(),
                appListType = state.appListType,
                combinedAppListsEnabled = state.combinedAppListsEnabled,
                showLauncherPinActions = !state.disableShortcuts && viewModel.isPinSupported(),
                onToggleView = viewModel::toggleGridMode,
                onToggleAutoFreeze = viewModel::setAutoFreezeEnabled,
                freezerMode = state.freezerMode,
                onFreezerModeChange = viewModel::setFreezerMode,
                onDismiss = { onOverlayChange(FreezerSheetOverlay.None) },
                onUnfreezeAll = { onMultiAppAction(MultiAppAction.UnFreeze(state.freezerApps.filter { it.isFrozen })) },
                onPinAllToLauncher = viewModel::pinAllToLauncher,
                pinAllCount = state.freezerApps.count { !it.isSystem },
                onPinFreezeAllShortcut = { viewModel.pinBulkShortcut(freeze = true) },
                onPinUnfreezeAllShortcut = { viewModel.pinBulkShortcut(freeze = false) },
                onImportDisabledApps = {
                    if (display.disabledAppsNotInFreezer.isNotEmpty()) {
                        onOverlayChange(FreezerSheetOverlay.ImportDisabled)
                    } else {
                        onOverlayChange(FreezerSheetOverlay.None)
                        onShowNoDisabledAppsToast()
                    }
                },
                onListTypeChanged = viewModel::updateListType,
            )
        }

        FreezerSheetOverlay.ImportDisabled -> {
            AlertDialog(
                onDismissRequest = {
                    viewModel.markDisabledAppsPromptShown()
                    onOverlayChange(FreezerSheetOverlay.None)
                },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.frozen),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                title = { Text(stringResource(R.string.import_disabled_apps_title)) },
                text = {
                    Text(
                        pluralStringResource(
                            R.plurals.import_disabled_apps_desc,
                            display.disabledAppsNotInFreezer.size,
                            display.disabledAppsNotInFreezer.size,
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.addAppsToFreezer(display.disabledAppsNotInFreezer.map { it.packageName })
                            viewModel.markDisabledAppsPromptShown()
                            onOverlayChange(FreezerSheetOverlay.None)
                        }
                    ) {
                        Text(stringResource(R.string.confirm))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            viewModel.markDisabledAppsPromptShown()
                            onOverlayChange(FreezerSheetOverlay.None)
                        }
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }

    state.profileRemovalRecovery?.let { recovery ->
        ProfileRemovalRecoveryDialog(
            recovery = recovery,
            isWorking = state.profileSaveInFlight,
            onUnfreeze = { viewModel.confirmProfileRemovalRecovery(unfreeze = true) },
            onKeepFrozen = { viewModel.confirmProfileRemovalRecovery(unfreeze = false) },
            onDismiss = viewModel::dismissProfileRemovalRecovery,
        )
    }
}
