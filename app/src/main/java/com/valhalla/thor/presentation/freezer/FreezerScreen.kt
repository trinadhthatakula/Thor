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
import androidx.compose.runtime.saveable.listSaver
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
import com.valhalla.thor.domain.model.importableDisabledApps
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
                CurrentUserFreezerScreen(
                    Modifier, viewModel, sharedTransitionScope, onAppAction, onMultiAppAction, onNavigateToQueue,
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
private fun CurrentUserFreezerScreen(
    modifier: Modifier,
    viewModel: FreezerViewModel,
    sharedTransitionScope: SharedTransitionScope?,
    onAppAction: (AppClickAction) -> Unit,
    onMultiAppAction: (MultiAppAction) -> Unit,
    onNavigateToQueue: () -> Unit,
    userPicker: @Composable () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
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
    var showManageSheet by rememberSaveable { mutableStateOf(false) }
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showProfilesSheet by rememberSaveable { mutableStateOf(false) }

    // The freeze-profile editor. null closes it; NEW_PROFILE_ID opens it on a fresh profile.
    // An id rather than the FreezeProfile itself so the whole thing survives a config change —
    // the row is re-resolved from state.profiles, which is also what keeps the editor honest if
    // the profile changed underneath it.
    var editorProfileId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editorSeed by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() })
    ) { mutableStateOf(emptySet<String>()) }
    // Whether closing the editor should land back on the profiles list. True when the editor was
    // opened from it; false for "save selection as profile", which starts from the app grid and
    // should return there.
    var editorReturnsToList by rememberSaveable { mutableStateOf(false) }
    // Identifies the *current* editor, not the profile it edits. A save that lands after its own
    // editor was dismissed by hand must not close whatever editor replaced it — see
    // FreezerEvent.ProfileSaveSucceeded. Saved with the rest of the editor state so the comparison
    // still holds across a config change mid-save.
    var editorSession by rememberSaveable { mutableIntStateOf(0) }

    // Every open goes through here so the session can never be forgotten at a new entry point —
    // there are three today, and the failure mode of a missed increment is silent (two editors
    // sharing an id, which is exactly the bug the id exists to prevent).
    val openProfileEditor = { profileId: Long, seed: Set<String>, returnsToList: Boolean ->
        editorSeed = seed
        editorReturnsToList = returnsToList
        editorSession++
        editorProfileId = profileId
    }

    // Cancel and a confirmed save unwind identically — the only difference is whether a write was
    // issued first — so the teardown lives in one place rather than being kept in step by hand.
    // Declared up here rather than beside the sheet because the event observer below closes on it.
    val closeProfileEditor = {
        editorProfileId = null
        // The picker's query is VM state so it survives the sheet; clear it or the next open
        // starts filtered by a search the user has forgotten making.
        viewModel.updateProfileEditorSearch("")
        showProfilesSheet = editorReturnsToList
    }

    var showImportDialog by rememberSaveable { mutableStateOf(false) }
    var hasCheckedAutoPrompt by rememberSaveable { mutableStateOf(false) }

    // Transient "Add to Freezer" prompt — driven by one-off events, not durable UiState, so it is
    // never replayed on recomposition. Deliberately not rememberSaveable: a one-off shouldn't
    // survive a config change.
    var freezerPrompt by remember { mutableStateOf<FreezerPrompt?>(null) }

    // Candidates for the import prompt below. The rule lives in the domain rather than inline here
    // because it is pure list logic that was silently wrong — a blanket `!isSystem` clause skipped
    // every system app Thor had frozen — and a filter written inside a Composable has nowhere to be
    // tested from. See importableDisabledApps for why each of its four conditions is there.
    val disabledAppsNotInFreezer = remember(state.allInstalledApps, state.freezerPackageNames) {
        importableDisabledApps(state.allInstalledApps, state.freezerPackageNames)
    }

    LaunchedEffect(state.isLoading, state.hasShownDisabledAppsPrompt, disabledAppsNotInFreezer) {
        if (!state.isLoading && !state.hasShownDisabledAppsPrompt && !hasCheckedAutoPrompt && disabledAppsNotInFreezer.isNotEmpty()) {
            showImportDialog = true
            hasCheckedAutoPrompt = true
        }
    }

    val displayedApps = remember(state.freezerApps, state.searchQuery, state.appListType) {
        val filteredByType =
            state.freezerApps.filter(state.appListType::includes)
        val filtered = if (state.searchQuery.isBlank()) filteredByType
        else filteredByType.filter {
            it.appName?.contains(state.searchQuery, ignoreCase = true) == true ||
                    it.packageName.contains(state.searchQuery, ignoreCase = true)
        }
        filtered.sortedBy { it.appName }
    }

    // The bottom toolbar stays over the list; reserve its measured height for the thumb so it
    // remains draggable at the end of a long list. The minimum avoids a one-frame overlap while
    // the selected toolbar is first measured.
    val navigationClearance = LocalFloatingNavigationClearance.current
    val hasSelection = state.multiSelection.isNotEmpty()
    var bottomToolbarHeightPx by remember(hasSelection) { mutableIntStateOf(0) }
    val scrollbarBottomInset = maxOf(
        if (hasSelection) 120.dp else 64.dp,
        with(LocalDensity.current) { bottomToolbarHeightPx.toDp() }
    ) + 24.dp + navigationClearance

    // Apps the "Freeze all" / "Unfreeze all" toolbar acts on. These route through the
    // shared batch action (MultiAppAction), which owns durable task navigation; the unsafe/UAD
    // eligibility skip is applied once, centrally, by
    // MainViewModel.performCountedFreeze. Unfreeze restores by each app's actual state.
    // "Active" = freezable (enabled & not suspended); "frozen" = disabled OR suspended (GH#239).
    val appsToFreeze = remember(state.freezerApps) { state.freezerApps.filter { it.isActive } }
    val appsToUnfreeze = remember(state.freezerApps) { state.freezerApps.filter { it.isFrozen } }
    val hasEnabled = appsToFreeze.isNotEmpty()
    val hasDisabled = appsToUnfreeze.isNotEmpty()


    ObserveAsEvents(viewModel.events) { event ->
        when (event) {
            is FreezerEvent.ShowToast ->
                operationFeedback.show(
                    OperationMessage(event.message, event.isSuccess),
                    allowSupport = freezerPrompt == null && state.multiSelection.isEmpty(),
                )

            is FreezerEvent.ShowFreezerPrompt ->
                freezerPrompt = FreezerPrompt(event.packageName, event.appName)

            // Two guards, for the two things a hand-dismissed editor can do to a write still in
            // flight. The null check keeps an already-closed sheet from unwinding again and
            // re-opening the profiles list underneath it. The session check keeps a *replacement*
            // editor from being closed by the previous one's write, which would throw away a draft
            // the user is in the middle of typing.
            is FreezerEvent.ProfileSaveSucceeded ->
                if (editorProfileId != null && event.editorSession == editorSession) {
                    closeProfileEditor()
                }
        }
    }

    BackHandler(state.multiSelection.isNotEmpty()) {
        viewModel.clearSelection()
    }

    Scaffold(
        snackbarHost = {
            OperationFeedbackHost(
                operationFeedback,
                enabled = freezerPrompt == null && state.multiSelection.isEmpty(),
                modifier = Modifier.padding(bottom = navigationClearance),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {

                // --- Header ---
                if (state.multiSelection.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = displayedApps.isNotEmpty() && displayedApps.all { it.packageName in state.multiSelection },
                            onCheckedChange = { checked ->
                                if (checked) viewModel.selectAll(displayedApps.map { it.packageName }) else viewModel.clearSelection()
                            }
                        )
                        Text(
                            text = stringResource(
                                R.string.selected_count,
                                state.multiSelection.size
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 8.dp)
                        )
                        FilledTonalIconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(
                                painterResource(R.drawable.round_close),
                                stringResource(R.string.cd_close)
                            )
                        }
                    }
                } else {
                    // Title + Freeze All
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.frozen),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary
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
                                    .basicMarquee()
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            QueueNavigationButton(onClick = onNavigateToQueue)
                            AppTypeFilter(
                                selection = state.appListType,
                                onSelectionChanged = viewModel::updateListType,
                                multiSelectEnabled = state.combinedAppListsEnabled,
                            )
                        }
                    }

                    userPicker()

                    // Search bar — config icon opens settings sheet
                    AppSearchBar(
                        query = state.searchQuery,
                        onQueryChange = viewModel::updateSearchQuery,
                        onOpenConfig = { showSettingsSheet = true }
                    )
                }

                // --- App List / Empty State ---
                val animatedVisibilityScope = LocalNavAnimatedContentScope.current
                if (displayedApps.isEmpty() && !state.isLoading) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.frozen),
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                            Spacer(Modifier.size(12.dp))
                            Text(
                                if (state.freezerApps.isEmpty()) stringResource(R.string.no_apps_in_freezer)
                                else stringResource(R.string.no_matching_apps_freezer),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (state.freezerApps.isEmpty()) {
                                Text(
                                    stringResource(R.string.add_to_freezer_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                                // The other half of the discoverability fix: say what profiles
                                // are, while there is room to. Only the truly-empty branch gets
                                // this — a user who has filtered a populated watchlist down to
                                // nothing is not being onboarded — and only while they have no
                                // profiles, since past that it explains something they know.
                                if (state.profiles.isEmpty()) {
                                    Spacer(Modifier.size(24.dp))
                                    Text(
                                        stringResource(R.string.no_profiles_yet),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        stringResource(R.string.no_profiles_yet_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                            alpha = 0.7f
                                        ),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 32.dp)
                                    )
                                }
                            }
                        }
                    }
                } else if (state.isGrid) {
                    val metrics = gridMetricsFor(state.gridDensity)
                    val gridState = rememberLazyGridState()
                    var gridScrollbarDragging by remember(
                        state.searchQuery, state.appListType, state.gridDensity
                    ) { mutableStateOf(false) }
                    val scrollbarGutterWidth = if (gridScrollbarDragging) {
                        ScrollbarDraggingGutterWidth
                    } else {
                        ScrollbarRestingGutterWidth
                    }

                    ScrollToTopOnChange(state.searchQuery, state.appListType) {
                        gridState.scrollToItem(0)
                    }

                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val gridLayout = appGridLayoutFor(
                            constraints.maxWidth, metrics, LocalDensity.current, scrollbarGutterWidth
                        )
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(gridLayout.columns),
                            state = gridState,
                            contentPadding = PaddingValues(
                                bottom = 100.dp + navigationClearance, top = 8.dp, end = scrollbarGutterWidth
                            ),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(
                                displayedApps,
                                key = { it.packageName }) { app ->
                                AppItemGrid(
                                    app = app,
                                    isSelected = app.packageName in state.multiSelection,
                                    onClick = {
                                        if (state.multiSelection.isNotEmpty())
                                            viewModel.toggleSelection(app.packageName)
                                        else
                                            selectedPackageName = app.packageName
                                    },
                                    onLongClick = { viewModel.toggleSelection(app.packageName) },
                                    metrics = metrics,
                                    horizontalInnerPadding = gridLayout.horizontalInnerPadding,
                                    sharedTransitionScope = sharedTransitionScope,
                                    animatedVisibilityScope = animatedVisibilityScope
                                )
                            }
                        }
                        key(state.searchQuery, state.appListType, state.gridDensity) {
                            DraggableLazyScrollbar(
                                state = gridState,
                                modifier = Modifier.align(Alignment.CenterEnd).padding(bottom = scrollbarBottomInset),
                                onDraggingChange = { gridScrollbarDragging = it }
                            )
                        }
                    }
                } else {
                    val listState = rememberLazyListState()
                    var listScrollbarDragging by remember(
                        state.searchQuery, state.appListType
                    ) { mutableStateOf(false) }
                    val scrollbarGutterWidth = if (listScrollbarDragging) {
                        ScrollbarDraggingGutterWidth
                    } else {
                        ScrollbarRestingGutterWidth
                    }

                    ScrollToTopOnChange(state.searchQuery, state.appListType) {
                        listState.scrollToItem(0)
                    }

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                bottom = 100.dp + navigationClearance, top = 8.dp, end = scrollbarGutterWidth
                            ),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(
                                displayedApps,
                                key = { it.packageName }) { app ->
                                AppItemList(
                                    app = app,
                                    isSelected = app.packageName in state.multiSelection,
                                    onClick = {
                                        if (state.multiSelection.isNotEmpty())
                                            viewModel.toggleSelection(app.packageName)
                                        else
                                            selectedPackageName = app.packageName
                                    },
                                    onLongClick = { viewModel.toggleSelection(app.packageName) },
                                    sharedTransitionScope = sharedTransitionScope,
                                    animatedVisibilityScope = animatedVisibilityScope
                                )
                            }
                        }
                        key(state.searchQuery, state.appListType) {
                            DraggableLazyScrollbar(
                                state = listState,
                                modifier = Modifier.align(Alignment.CenterEnd).padding(bottom = scrollbarBottomInset),
                                onDraggingChange = { listScrollbarDragging = it }
                            )
                        }
                    }
                }
            }

            // Frozen prompt snackbar
            FreezerPromptSnackbar(
                visible = freezerPrompt != null,
                appName = freezerPrompt?.appName,
                onAddToFreezer = {
                    freezerPrompt?.let { viewModel.addToFreezer(it.packageName) }
                    freezerPrompt = null
                },
                onDismiss = { freezerPrompt = null },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp + navigationClearance)
            )

            // Floating multi-select toolbar
            if (state.multiSelection.isNotEmpty()) {
                val selectedApps = remember(state.freezerApps, state.multiSelection) {
                    state.freezerApps.filter { it.packageName in state.multiSelection }
                }
                FreezerSelectToolBox(
                    selected = selectedApps,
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
                        .onSizeChanged { bottomToolbarHeightPx = it.height },
                    onCancel = { viewModel.clearSelection() },
                    onAddToProfiles = if (assignmentState.profiles.isNotEmpty() && !assignmentState.profilesLoadFailed) {
                        { profileAssignment.open(selectedApps) }
                    } else null,
                    onRemoveFromFreezer = {
                        viewModel.removeFromFreezer(state.multiSelection)
                    },
                    onSaveAsProfile = {
                        openProfileEditor(NEW_PROFILE_ID, state.multiSelection, false)
                        // Clear the selection only once the editor has the seed: the editor is a
                        // separate sheet, so leaving the Freezer in multi-select behind it means
                        // backing out lands on a toolbar for a selection the user has moved on from.
                        viewModel.clearSelection()
                    },
                    onMultiAppAction = { action ->
                        viewModel.clearSelection()
                        onMultiAppAction(action)
                    }
                )
            }

            // Floating toolbar for Add, Freeze, Unfreeze
            if (state.multiSelection.isEmpty()) {
                HorizontalFloatingToolbar(
                    expanded = true,
                    colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                        toolbarContainerColor = MaterialTheme.colorScheme.primary,
                        toolbarContentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 16.dp + navigationClearance, end = 16.dp)
                        .onSizeChanged { bottomToolbarHeightPx = it.height },
                    content = {
                        val iconButtonColors = IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.38f)
                        )
                        IconButton(
                            onClick = {
                                onMultiAppAction(
                                    MultiAppAction.Freeze(
                                        appsToFreeze,
                                        useSuspend = state.freezerMode == FreezerMode.SUSPEND
                                    )
                                )
                            },
                            enabled = hasEnabled && hasPrivilege,
                            colors = iconButtonColors
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.frozen),
                                contentDescription = stringResource(R.string.action_freeze)
                            )
                        }
                        IconButton(
                            onClick = { showManageSheet = true },
                            colors = iconButtonColors
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AddCircle,
                                contentDescription = stringResource(R.string.add_to_freezer)
                            )
                        }
                        // Not privilege-gated: browsing, creating and editing profiles is
                        // ordinary list-keeping. The run buttons inside the sheet are the ones
                        // that need root/Shizuku/Dhizuku, and they gate themselves.
                        IconButton(
                            onClick = { showProfilesSheet = true },
                            colors = iconButtonColors
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.list_alt),
                                contentDescription = stringResource(R.string.freeze_profiles)
                            )
                        }
                        IconButton(
                            onClick = { onMultiAppAction(MultiAppAction.UnFreeze(appsToUnfreeze)) },
                            enabled = hasDisabled && hasPrivilege,
                            colors = iconButtonColors
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.unfreeze),
                                contentDescription = stringResource(R.string.action_unfreeze)
                            )
                        }
                    }
                )
            }
        }
    }

    // AppInfoSheet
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
            // Dismissing here is not optional, and this is the only action it's true of.
            // selectedAppInfo is resolved out of state.freezerApps, which is the watchlist
            // (`allApps.filter { it.packageName in pkgSet }`), so leaving the freezer drops this app
            // from that list and the sheet would go with it on the next emission. Doing it
            // ourselves, now, makes the teardown deliberate instead of a race with the flow.
            onToggleFreezerMembership = {
                viewModel.toggleManaged(
                    app.packageName,
                    add = app.packageName !in state.freezerPackageNames
                )
                selectedPackageName = null
            },
            onAppAction = { action ->
                // No clears below, same as the Apps tab: AppInfoSheet calls onDismiss() itself for
                // every terminal action, and the rest — suspend, force-stop, clear cache, share,
                // settings — are meant to leave the sheet up so you can see the result.
                //
                // Permissions used to be listed as one of those, which is what hid the bug: it is
                // the one action in that group that pushes a destination
                // (ThorRoute.PermissionManager, added to freezerBackStack in MainScreen), so the
                // sheet has to go with it. AppInfoSheet dismisses on it now.
                // Freezing and unfreezing don't touch membership, so neither can pull this app out
                // of state.freezerApps.
                when (action) {
                    is AppClickAction.Freeze ->
                        viewModel.freezeSingleApp(
                            app.packageName,
                            app.appName,
                            inFreezer = app.packageName in state.freezerPackageNames
                        )

                    is AppClickAction.UnFreeze ->
                        viewModel.unfreezeSingleApp(app.packageName, app.appName)

                    is AppClickAction.AddToHomeScreen -> {
                        viewModel.pinAppToLauncher(app)
                        selectedPackageName = null
                    }

                    else -> onAppAction(action)
                }
            }
        )
    }

    if (showManageSheet) {
        ManageFreezerSheet(
            allApps = state.allInstalledApps,
            freezerPackageNames = state.freezerPackageNames,
            searchQuery = state.manageSheetSearchQuery,
            gridDensity = state.gridDensity,
            onSearchChange = viewModel::updateManageSheetSearch,
            onToggle = { pkg, add -> viewModel.toggleManaged(pkg, add) },
            onDismiss = { showManageSheet = false }
        )
    }

    if (showProfilesSheet) {
        FreezeProfilesSheet(
            profiles = state.profiles,
            allApps = state.allInstalledApps,
            runningRequests = state.runningRequests,
            hasPrivilege = hasPrivilege,
            isWorking = state.profileSaveInFlight || state.profileRemovalRecovery != null,
            onRun = viewModel::runProfile,
            isProfilePinned = viewModel::isProfileShortcutPinned,
            onPin = if (!state.disableShortcuts && viewModel.isPinSupported()) viewModel::pinProfileShortcut else null,
            // Dismissed first: the kill lands in MainScreen's confirm dialog and then its progress
            // log, and neither is worth reading through a sheet that can no longer say anything
            // about the run. Freeze and unfreeze keep the sheet because their report *is* the row.
            onKill = { apps ->
                showProfilesSheet = false
                onMultiAppAction(MultiAppAction.Kill(apps))
            },
            onCreate = {
                openProfileEditor(NEW_PROFILE_ID, emptySet(), true)
                // Swap the editor in for the list rather than stacking it: two modal sheets at
                // once leaves the lower one's scrim eating the upper one's dismiss gesture.
                showProfilesSheet = false
            },
            onEdit = { profile ->
                openProfileEditor(profile.id, emptySet(), true)
                showProfilesSheet = false
            },
            onDelete = viewModel::deleteProfile,
            onDismiss = { showProfilesSheet = false }
        )
    }

    editorProfileId?.let { id ->
        // Re-resolved from state, so a profile deleted from another surface while the editor is
        // open falls back to create rather than editing a row that no longer exists.
        val editing = state.profiles.firstOrNull { it.id == id }
        FreezeProfileEditorSheet(
            profile = editing,
            initialSelection = editorSeed,
            existingNames = state.profiles.map { it.name },
            allApps = state.allInstalledApps,
            searchQuery = state.profileEditorSearchQuery,
            gridDensity = state.gridDensity,
            onSearchChange = viewModel::updateProfileEditorSearch,
            isSaving = state.profileSaveInFlight || state.profileRemovalRecovery != null,
            // No close here. The sheet comes down on FreezerEvent.ProfileSaveSucceeded, so a write
            // the database refuses — a duplicate name, a foreign key — leaves the draft on screen
            // to be corrected instead of reporting itself into the void.
            // The session is captured here, at the tap, rather than read when the answer arrives —
            // by then it may already name a different editor.
            onSave = { name, packageNames, icon ->
                if (editing == null) viewModel.createProfile(editorSession, name, packageNames, icon)
                else viewModel.updateProfile(editorSession, editing.id, name, packageNames, icon)
            },
            onDismiss = { closeProfileEditor() }
        )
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

    if (showSettingsSheet) {
        FreezerSettingsSheet(
            isGrid = state.isGrid,
            autoFreezeEnabled = state.autoFreezeEnabled,
            hasPrivilege = hasPrivilege,
            showImportDisabledApps = disabledAppsNotInFreezer.isNotEmpty(),
            appListType = state.appListType,
            combinedAppListsEnabled = state.combinedAppListsEnabled,
            showLauncherPinActions = !state.disableShortcuts && viewModel.isPinSupported(),
            onToggleView = viewModel::toggleGridMode,
            onToggleAutoFreeze = viewModel::setAutoFreezeEnabled,
            freezerMode = state.freezerMode,
            onFreezerModeChange = viewModel::setFreezerMode,
            onDismiss = { showSettingsSheet = false },
            onUnfreezeAll = { onMultiAppAction(MultiAppAction.UnFreeze(appsToUnfreeze)) },
            onPinAllToLauncher = viewModel::pinAllToLauncher,
            pinAllCount = state.freezerApps.count { !it.isSystem },
            onPinFreezeAllShortcut = { viewModel.pinBulkShortcut(freeze = true) },
            onPinUnfreezeAllShortcut = { viewModel.pinBulkShortcut(freeze = false) },
            onImportDisabledApps = {
                showSettingsSheet = false
                if (disabledAppsNotInFreezer.isNotEmpty()) {
                    showImportDialog = true
                } else {
                    Toast.makeText(
                        context,
                        noDisabledAppsFoundMessage,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onListTypeChanged = viewModel::updateListType
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = {
                viewModel.markDisabledAppsPromptShown()
                showImportDialog = false
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.frozen),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text(stringResource(R.string.import_disabled_apps_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.import_disabled_apps_desc,
                        disabledAppsNotInFreezer.size,
                        disabledAppsNotInFreezer.size
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.addAppsToFreezer(disabledAppsNotInFreezer.map { it.packageName })
                        viewModel.markDisabledAppsPromptShown()
                        showImportDialog = false
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.markDisabledAppsPromptShown()
                        showImportDialog = false
                    }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
