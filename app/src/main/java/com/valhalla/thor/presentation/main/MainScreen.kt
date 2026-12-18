// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.main

import com.valhalla.thor.presentation.utils.startExternalActivity
import com.valhalla.thor.presentation.widgets.FixStoreUnavailableDialog

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.snap
import com.valhalla.thor.domain.model.AnimationIntensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import com.valhalla.thor.presentation.navigation.ThorNavigationScaffold
import com.valhalla.thor.presentation.navigation.DockedNavigationBar
import com.valhalla.thor.domain.model.NavigationPlacement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.valhalla.thor.presentation.common.LocalOperationFeedbackTarget
import com.valhalla.thor.presentation.common.OperationFeedbackTarget
import com.valhalla.thor.presentation.common.OperationMessage
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.window.core.layout.WindowSizeClass
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.DialogSceneStrategy
import com.valhalla.thor.util.UiText
import com.valhalla.thor.util.UiTextException
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppClickAction
import com.valhalla.thor.domain.model.DefaultTab
import com.valhalla.thor.domain.model.MultiAppAction
import com.valhalla.thor.domain.model.MultiAppActionLayout
import com.valhalla.thor.domain.model.TaskAction
import com.valhalla.thor.domain.model.TaskQueueKind
import com.valhalla.thor.domain.repository.InstallerLabelResolver
import com.valhalla.thor.domain.repository.TaskActionDispatch
import com.valhalla.thor.domain.repository.TaskQueueRepository
import com.valhalla.thor.domain.repository.TaskUiRoute
import com.valhalla.thor.presentation.appList.AppInfoDetailsScreen
import com.valhalla.thor.presentation.appList.AppListScreen
import com.valhalla.thor.presentation.appList.AppListViewModel
import com.valhalla.thor.presentation.freezer.FreezerScreen
import com.valhalla.thor.presentation.freezer.FreezerViewModel
import com.valhalla.thor.presentation.home.AppDestinations
import com.valhalla.thor.presentation.home.HomeScreen
import com.valhalla.thor.presentation.home.HomeViewModel
import com.valhalla.thor.presentation.navigation.ThorRoute
import com.valhalla.thor.presentation.navigation.TaskActionRouteHost
import com.valhalla.thor.presentation.navigation.TaskNavigationCoordinator
import com.valhalla.thor.presentation.navigation.TaskNavigationEffect
import com.valhalla.thor.presentation.navigation.TaskNavigationTargets
import com.valhalla.thor.presentation.navigation.rememberTaskActionRouteState
import com.valhalla.thor.presentation.queue.ProvisionalTaskIdentityRegistry
import com.valhalla.thor.presentation.queue.QueueScreen
import com.valhalla.thor.presentation.queue.TaskDetailActionResult
import com.valhalla.thor.presentation.queue.TaskDetailScreen
import com.valhalla.asgard.navigation.AsgardNavItem
import com.valhalla.asgard.navigation.AsgardNavigationBar
import com.valhalla.asgard.navigation.AsgardNavigationRail
import com.valhalla.thor.presentation.navigation.navigationConfiguration
import com.valhalla.thor.presentation.permission.PermissionManagerScreen
import com.valhalla.thor.presentation.settings.SettingsCategory
import com.valhalla.thor.presentation.settings.SettingsCategoryScreen
import com.valhalla.thor.presentation.settings.SettingsDetailPlaceholder
import com.valhalla.thor.presentation.settings.SettingsRowId
import com.valhalla.thor.presentation.settings.VisionSettingsScreen
import com.valhalla.thor.presentation.settings.SettingsScreen
import com.valhalla.thor.presentation.settings.SettingsViewModel
import com.valhalla.thor.presentation.backup.AppBackupSheet
import com.valhalla.thor.presentation.backup.ArchiveRestoreSheet
import com.valhalla.thor.presentation.backup.hub.BackupRestoreHubScreen
import com.valhalla.thor.presentation.extension.ExtensionBrowseScreen
import com.valhalla.thor.presentation.extension.ExtensionManagerScreen
import com.valhalla.thor.presentation.settings.customization.AppInfoActionsCustomizationScreen
import com.valhalla.thor.presentation.settings.customization.MultiAppActionsCustomizationScreen
import com.valhalla.thor.presentation.settings.customization.NavigationCustomizationScreen
import com.valhalla.thor.presentation.settings.BillingProcessor
import com.valhalla.thor.presentation.settings.SupportDeveloperHelper
import com.valhalla.thor.presentation.widgets.AffirmationDialog
import com.valhalla.thor.presentation.widgets.ClearAllCacheSheet
import com.valhalla.thor.presentation.widgets.MultiAppAffirmationDialog
import com.valhalla.thor.presentation.widgets.ExportProgressBar
import com.valhalla.thor.presentation.widgets.TermLoggerDialog
import com.valhalla.thor.presentation.widgets.ThankYouDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * Resolves the persisted [DefaultTab] onto the nav bar's [AppDestinations].
 *
 * The single join between the two enums. It lives here rather than on either enum because
 * [DefaultTab] is a domain type and must not see [AppDestinations], which carries `R.string` and
 * `R.drawable` ids.
 */
internal fun DefaultTab.toDestination(): AppDestinations = when (this) {
    DefaultTab.HOME -> AppDestinations.HOME
    DefaultTab.APPS -> AppDestinations.APPS
    DefaultTab.FREEZER -> AppDestinations.FREEZER
    DefaultTab.SETTINGS -> AppDestinations.SETTINGS
}

internal suspend fun resolveTopTaskQueueKind(
    provisionalQueueKind: TaskQueueKind?,
    persistedQueueKind: suspend () -> TaskQueueKind?,
): TaskQueueKind? = provisionalQueueKind ?: try {
    persistedQueueKind()
} catch (exception: CancellationException) {
    throw exception
} catch (_: Exception) {
    null
}

internal fun bringTaskDetailToFront(
    backStack: MutableList<NavKey>,
    taskId: java.util.UUID,
) {
    val route = ThorRoute.TaskDetail(taskId.toString())
    backStack.removeAll { it == route }
    backStack.add(route)
}

internal fun handleTaskDetailActionResult(
    backStack: MutableList<NavKey>,
    route: ThorRoute.TaskDetail,
    result: TaskDetailActionResult,
    onDetailDismissed: (java.util.UUID) -> Unit,
    onRoute: (TaskUiRoute) -> Unit,
) {
    when (val dispatch = result.dispatch) {
        TaskActionDispatch.Applied -> if (result.action == TaskAction.ACKNOWLEDGE) {
            val routeIndex = backStack.indexOfLast { it == route }
            if (routeIndex < 0) return
            val taskId = runCatching { java.util.UUID.fromString(route.taskId) }.getOrNull()
                ?: return
            onDetailDismissed(taskId)
            backStack.removeAt(routeIndex)
        }

        is TaskActionDispatch.Route -> onRoute(dispatch.destination)
        is TaskActionDispatch.Rejected -> Unit
    }
}

internal fun replaceRestoredTaskAliases(
    backStacks: Iterable<MutableList<NavKey>>,
    canonicalTaskId: (java.util.UUID) -> java.util.UUID?,
) {
    backStacks.forEach { backStack ->
        var index = backStack.lastIndex
        while (index >= 0) {
            val route = backStack[index] as? ThorRoute.TaskDetail
            val provisionalTaskId = route?.taskId?.let { rawTaskId ->
                runCatching { java.util.UUID.fromString(rawTaskId) }.getOrNull()
            }
            val canonicalTaskId = provisionalTaskId?.let(canonicalTaskId)
            if (canonicalTaskId != null && canonicalTaskId != provisionalTaskId) {
                val canonicalRoute = ThorRoute.TaskDetail(canonicalTaskId.toString())
                val canonicalIndex = backStack.indexOf(canonicalRoute)
                if (canonicalIndex >= 0 && canonicalIndex != index) {
                    backStack.removeAt(index)
                } else {
                    backStack[index] = canonicalRoute
                }
            }
            index--
        }
    }
}

/**
 * @param startDestination the tab to open on, already resolved from `UserPreferences.defaultTab`.
 *   Required rather than defaulted, and resolved by the caller behind the splash gate, because the
 *   first composition is the only chance to pick it: reading the preference from here would compose
 *   Home first and then jump.
 * @param pendingRestoreUri the `.thorbak` this launch was opened on, or null for an ordinary launch.
 *   Required rather than defaulted for the same reason [startDestination] is — a default would
 *   compile at the one call site that has to pass it, and the only symptom would be that opening a
 *   backup file lands on Home.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun MainScreen(
    startDestination: AppDestinations,
    pendingRestoreUri: String?,
    openWadb: Boolean,
    onWadbOpened: () -> Unit,
    mainViewModel: MainViewModel = koinViewModel(),
    homeViewModel: HomeViewModel = koinViewModel(),
    appListViewModel: AppListViewModel = koinViewModel(),
    freezerViewModel: FreezerViewModel = koinViewModel(),
    // Hoisted here rather than resolved inside the two settings entries, and this is load-bearing
    // rather than tidiness. Each nav entry is wrapped in rememberViewModelStoreNavEntryDecorator
    // below, so it owns a ViewModelStore: a koinViewModel<SettingsViewModel>() default on both the
    // index and a category screen resolves to *two* instances. That is two privilege probes — which
    // can spawn `su` — and two divergent copies of the PackageManager-backed any-file-opener state,
    // one of which is showing on the index while the other is the one the switch writes to.
    settingsViewModel: SettingsViewModel = koinViewModel(),
    onExit: () -> Unit,
) {
    val state by mainViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val latestState by rememberUpdatedState(state)
    val snackbarHostState = remember { SnackbarHostState() }
    val supportLabel by rememberUpdatedState(stringResource(R.string.support_thor))
    val feedbackTarget = remember { OperationFeedbackTarget() }
    LaunchedEffect(feedbackTarget.current) {
        mainViewModel.onOperationFeedbackHostChanged(feedbackTarget.current != null)
    }

    // --- Safety Gates (Dialog State) ---
    var pendingMultiAction by remember { mutableStateOf<MultiAppAction?>(null) }
    var pendingSingleAction by remember { mutableStateOf<AppClickAction?>(null) }
    var showExitConfirmation by remember { mutableStateOf(false) }

    // --- Navigation 3 Setup (Multiple Backstacks) ---
    // Seeded from [startDestination], and deliberately *not* keyed on it: rememberSaveable's restored
    // value has to win after a rotation or process death, because the tab the user is standing on
    // beats the tab they chose to open on. Keying it would also re-run the seed — and play
    // NavDisplay's slide transition — every time any unrelated preference changed.
    var activeDestination by rememberSaveable { mutableStateOf(startDestination) }

    val activeTab = when (activeDestination) {
        AppDestinations.HOME -> ThorRoute.Home
        AppDestinations.APPS -> ThorRoute.Apps
        AppDestinations.FREEZER -> ThorRoute.Freezer
        AppDestinations.SETTINGS -> ThorRoute.Settings
    }

    val homeBackStack = rememberNavBackStack(ThorRoute.Home)
    val appsBackStack = rememberNavBackStack(ThorRoute.Apps)
    val freezerBackStack = rememberNavBackStack(ThorRoute.Freezer)
    val settingsBackStack = rememberNavBackStack(ThorRoute.Settings)

    val backStacks = remember {
        mapOf(
            ThorRoute.Home to homeBackStack,
            ThorRoute.Apps to appsBackStack,
            ThorRoute.Freezer to freezerBackStack,
            ThorRoute.Settings to settingsBackStack
        )
    }

    val currentBackStack = backStacks[activeTab] ?: homeBackStack
    fun openVisionSettings() {
        if (currentBackStack.lastOrNull() != ThorRoute.VisionSettings) {
            currentBackStack.add(ThorRoute.VisionSettings)
        }
    }
    LaunchedEffect(openWadb) {
        if (openWadb) openVisionSettings()
    }
    val currentBackStackState by rememberUpdatedState(currentBackStack)
    val taskNavigationTargets: TaskNavigationTargets = koinInject()
    val taskQueueRepository: TaskQueueRepository = koinInject()
    val provisionalIdentityRegistry: ProvisionalTaskIdentityRegistry = koinInject()
    val taskNavigationCoordinator = remember(provisionalIdentityRegistry) {
        TaskNavigationCoordinator(provisionalIdentityRegistry)
    }
    val taskActionRouteState = rememberTaskActionRouteState()
    val handleTaskActionDispatch: (TaskActionDispatch) -> Unit = { dispatch ->
        if (dispatch is TaskActionDispatch.Route) {
            taskActionRouteState.activate(dispatch.destination)
        }
    }

    val openQueue = {
        if (currentBackStack.lastOrNull() != ThorRoute.Queue) {
            currentBackStack.add(ThorRoute.Queue)
        }
    }
    val openTaskDetail: (java.util.UUID) -> Unit = { taskId ->
        bringTaskDetailToFront(currentBackStack, taskId)
    }

    val taskNavigationLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(
        taskNavigationLifecycleOwner,
        taskNavigationTargets,
        taskNavigationCoordinator,
    ) {
        taskNavigationTargets.collectWhileResumed(
            lifecycle = taskNavigationLifecycleOwner.lifecycle,
            onResumed = {
                replaceRestoredTaskAliases(
                    backStacks = backStacks.values,
                    canonicalTaskId = taskNavigationTargets::restoredCanonicalTaskId,
                )
            },
        ) { request ->
            val visibleTaskIds = backStacks.values
                .asSequence()
                .flatten()
                .mapNotNull { key ->
                    (key as? ThorRoute.TaskDetail)?.taskId?.let { rawTaskId ->
                        runCatching { java.util.UUID.fromString(rawTaskId) }.getOrNull()
                    }
                }
                .toSet()
            val topTaskId = (currentBackStackState.lastOrNull() as? ThorRoute.TaskDetail)
                ?.taskId
                ?.let { rawTaskId ->
                    runCatching { java.util.UUID.fromString(rawTaskId) }.getOrNull()
                }
            val topTaskQueueKind = topTaskId?.let { taskId ->
                resolveTopTaskQueueKind(
                    provisionalQueueKind = provisionalIdentityRegistry.current(taskId)?.queueKind,
                    persistedQueueKind = {
                        taskQueueRepository.observe(taskId).first()?.summary?.queueKind
                    },
                )
            }

            when (
                val effect = taskNavigationCoordinator.handle(
                    request = request,
                    visibleTaskIds = visibleTaskIds,
                    topTaskQueueKind = topTaskQueueKind,
                )
            ) {
                is TaskNavigationEffect.Open -> {
                    bringTaskDetailToFront(currentBackStackState, effect.taskId)
                }

                is TaskNavigationEffect.Replace -> {
                    val provisionalRoute = ThorRoute.TaskDetail(
                        effect.provisionalTaskId.toString(),
                    )
                    val canonicalRoute = ThorRoute.TaskDetail(effect.canonicalTaskId.toString())
                    val taskBackStack = backStacks.values.firstOrNull {
                        provisionalRoute in it
                    }
                    val provisionalIndex = taskBackStack?.indexOfLast {
                        it == provisionalRoute
                    } ?: -1
                    if (taskBackStack != null && provisionalIndex >= 0) {
                        val canonicalIndex = taskBackStack.indexOf(canonicalRoute)
                        if (canonicalIndex >= 0 && canonicalIndex != provisionalIndex) {
                            taskBackStack.removeAt(provisionalIndex)
                        } else {
                            taskBackStack[provisionalIndex] = canonicalRoute
                        }
                    }
                }

                TaskNavigationEffect.ShowQueued -> Toast.makeText(
                    context,
                    R.string.task_state_queued,
                    Toast.LENGTH_SHORT,
                ).show()

                TaskNavigationEffect.None -> Unit
            }
        }
    }

    // Consumed once, and the once is counted on `MainViewModel` — NOT in a `rememberSaveable` here.
    // A saveable latch outlives the sheet state it guards, so after process death it would say
    // "already handled" to a fresh ViewModel that has no sheet, and the archive Thor was opened on
    // would be dropped silently. See MainViewModel.openRestoreSheetForLaunchUri.
    //
    // No tab switch any more. This used to jump to Settings and push a route there, because the
    // restore *screen* had to live in some tab's back stack; the sheet is hosted above all four, so
    // the tab the user opened Thor on is left alone.
    LaunchedEffect(pendingRestoreUri) {
        pendingRestoreUri?.let(mainViewModel::openRestoreSheetForLaunchUri)
    }

    val adaptiveInfo = currentWindowAdaptiveInfoV2()

    // One directive, computed here and handed to the strategy, so that "is there a detail pane?"
    // is read off the same object that decides the layout instead of being guessed from a
    // breakpoint. calculatePaneScaffoldDirective allows two horizontal partitions only at Expanded
    // width — Compact *and* Medium both get one — and ListDetailSceneStrategy declines to build a
    // scene at a single partition (shouldHandleSinglePaneLayout defaults to false), so NavDisplay
    // falls through to rendering the top entry alone. isWideScreen (>= 600 dp) is therefore the
    // wrong question to ask: on a 600-839 dp window it is true while no detail pane exists.
    val paneDirective = calculatePaneScaffoldDirective(adaptiveInfo)
    val hasDetailPane = paneDirective.maxHorizontalPartitions > 1

    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(directive = paneDirective)
    val dialogStrategy = remember { DialogSceneStrategy<NavKey>() }

    val isWideScreen =
        adaptiveInfo.windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    val showNavRailLabel = adaptiveInfo.windowSizeClass.isHeightAtLeastBreakpoint(600)

    val configuration = LocalConfiguration.current
    val isLandscapePhone = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.smallestScreenWidthDp < 600

    val selectedDestination = activeDestination

    // Map Thor's AppDestinations (drawable + string resources) onto Asgard's resource-agnostic nav items.
    val navItems = AppDestinations.entries.map { d ->
        AsgardNavItem(
            icon = ImageVector.vectorResource(d.icon),
            selectedIcon = ImageVector.vectorResource(d.selectedIcon),
            label = stringResource(d.label),
            contentDescription = stringResource(d.contentDescription),
        )
    }
    val selectedNavIndex = AppDestinations.entries.indexOf(selectedDestination)

    val handleDestinationSelected = { dest: AppDestinations ->
        val route = when (dest) {
            AppDestinations.HOME -> ThorRoute.Home
            AppDestinations.APPS -> ThorRoute.Apps
            AppDestinations.FREEZER -> ThorRoute.Freezer
            AppDestinations.SETTINGS -> ThorRoute.Settings
        }
        if (activeDestination == dest) {
            val stack = backStacks[route]
            if (stack != null && stack.size > 1) {
                stack.subList(1, stack.size).clear()
            }
        } else {
            activeDestination = dest
        }
    }

    // Bottom bar is only shown on top-level root tabs (Home, Apps, Freezer, Settings).
    // All sub-panels and detail screens hide the navigation bar to maximize content area and focus.
    val showBottomBar = currentBackStack.lastOrNull()?.let {
        it == ThorRoute.Home || it == ThorRoute.Apps || it == ThorRoute.Freezer ||
                it == ThorRoute.Settings
    } ?: true

    // System Back Press Handler: 
    // 1. Pop from the active stack if there are sub-screens (size > 1)
    val canGoBackInActiveTab = (backStacks[activeTab]?.size ?: 0) > 1
    BackHandler(enabled = canGoBackInActiveTab) {
        val stack = backStacks[activeTab]
        if (stack != null && stack.size > 1) {
            stack.removeLastOrNull()
        }
    }

    // 2. Switch to the start tab if at the root of any other tab.
    // Follows [startDestination] rather than a hardcoded HOME: back has to land on the tab the app
    // opens on, or a user whose default is Freezer gets a Home screen they never asked to see and
    // then has to press back a second time to leave.
    val isNonStartRoot =
        activeDestination != startDestination && (backStacks[activeTab]?.size ?: 0) == 1
    BackHandler(enabled = isNonStartRoot) {
        activeDestination = startDestination
    }

    // 3. Show exit confirmation dialog if at the root of the start tab
    val isAtRoot = activeDestination == startDestination && (backStacks[activeTab]?.size ?: 0) == 1
    BackHandler(enabled = isAtRoot) {
        showExitConfirmation = true
    }

    val shareApp = stringResource(R.string.share_app)

    // The request identity survives activity recreation; the pending continuation lives in the VM.
    var uninstallRequestId by rememberSaveable { mutableStateOf<String?>(null) }
    val uninstallLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val completedRequestId = uninstallRequestId
        uninstallRequestId = null
        completedRequestId?.let { requestId ->
            val outcome = if (result.resultCode == Activity.RESULT_OK) Result.success(Unit)
            else Result.failure(UiTextException(
                UiText.StringResource(
                    if (result.resultCode == Activity.RESULT_CANCELED) R.string.task_state_cancelled
                    else R.string.unknown_error_occurred
                )
            ))
            mainViewModel.onBatchUninstallResult(requestId, outcome)
        }
    }

    // 4. Handle Side Effects
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var successMessageJob: Job? = null
            mainViewModel.effect.collect { effect ->
                when (effect) {
                    is MainSideEffect.LaunchApp -> {
                        val intent =
                            context.packageManager.getLaunchIntentForPackage(effect.packageName)
                        val launched = context.startExternalActivity(
                            intent,
                            R.string.cannot_launch_app,
                            showToast = false,
                        )
                        if (launched) {
                            mainViewModel.onLaunchSucceeded(effect.packageName)
                        } else {
                            mainViewModel.onLaunchFailed(effect.packageName)
                        }
                    }

                    is MainSideEffect.OpenAppSettings -> {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = "package:${effect.packageName}".toUri()
                        }
                        context.startExternalActivity(intent)
                    }

                    is MainSideEffect.ShareApp -> {
                        val intent = com.valhalla.thor.presentation.share.ShareIntentFactory
                            .createSingleShare(effect.uri, effect.mime)
                        if (intent != null) {
                            context.startExternalActivity(Intent.createChooser(intent, shareApp))
                        } else {
                            Toast.makeText(context, R.string.task_dialog_share_expired_message, Toast.LENGTH_SHORT).show()
                        }
                    }

                    is MainSideEffect.BatchUninstall -> {
                        uninstallRequestId = effect.requestId
                        try {
                            @Suppress("DEPRECATION")
                            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE).apply {
                                data = "package:${effect.packageName}".toUri()
                                putExtra(Intent.EXTRA_RETURN_RESULT, true)
                            }
                            uninstallLauncher.launch(intent)
                        } catch (e: Exception) {
                            uninstallRequestId = null
                            mainViewModel.onBatchUninstallResult(effect.requestId, Result.failure(e))
                        }
                    }

                    is MainSideEffect.NormalUninstall -> {
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = "package:${effect.packageName}".toUri()
                        }
                        context.startExternalActivity(intent)
                    }

                    is MainSideEffect.Message -> {
                        val foregroundFeedback = feedbackTarget.current
                        if (foregroundFeedback != null) {
                            successMessageJob?.cancel()
                            foregroundFeedback.show(OperationMessage(effect.text, effect.isSuccess))
                        } else if (effect.isSuccess) {
                            // Replace earlier success feedback instead of queuing prompts behind it.
                            successMessageJob?.cancel()
                            successMessageJob = launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = effect.text.asString(context),
                                    actionLabel = supportLabel.takeIf { latestState.canInviteToSupport },
                                    withDismissAction = true,
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed && latestState.canInviteToSupport) {
                                    mainViewModel.openSupportFromSuccess()
                                }
                            }
                        } else {
                            successMessageJob?.cancel()
                            Toast.makeText(context, effect.text.asString(context), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    CompositionLocalProvider(LocalOperationFeedbackTarget provides feedbackTarget) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (isWideScreen) {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = slideInHorizontally(initialOffsetX = { -it }),
                exit = slideOutHorizontally(targetOffsetX = { -it })
            ) {
                AsgardNavigationRail(
                    items = navItems,
                    selectedIndex = selectedNavIndex,
                    onSelect = { handleDestinationSelected(AppDestinations.entries[it]) },
                    configuration = navigationConfiguration(state.prefs.navigationBar, rail = true, railLabelsFit = showNavRailLabel),
                    modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()),
                )
            }
        }

        val floatingNavigation = !isWideScreen &&
            state.prefs.navigationBar.placement == NavigationPlacement.FLOATING
        ThorNavigationScaffold(
            modifier = Modifier.weight(1f),
            floatingNavigation = floatingNavigation,
            navigationBar = {
                if (!isWideScreen) {
                    AnimatedVisibility(
                        visible = showBottomBar,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it })
                    ) {
                        val bar: @Composable () -> Unit = {
                            AsgardNavigationBar(
                                items = navItems,
                                selectedIndex = selectedNavIndex,
                                onSelect = { handleDestinationSelected(AppDestinations.entries[it]) },
                                configuration = navigationConfiguration(
                                    state.prefs.navigationBar,
                                    scaffoldFloating = floatingNavigation,
                                ),
                            )
                        }
                        if (floatingNavigation) bar() else DockedNavigationBar(content = bar)
                    }
                }
            },
            snackbarHost = {
                LaunchedEffect(state.canInviteToSupport) {
                    if (!state.canInviteToSupport) snackbarHostState.currentSnackbarData?.dismiss()
                }
                SnackbarHost(snackbarHostState) { data ->
                    Snackbar(snackbarData = data)
                }
            },
            bottomBar = {
                Column {
                    // Export progress keeps its own bottom slot independently of navigation.
                    // It outlives the screen that started it, so it must stay visible when the
                    // navigation bar is hidden and on wide layouts. It is the cancel affordance.
                    AnimatedVisibility(
                        visible = state.exportProgress != null,
                        enter = slideInVertically(initialOffsetY = { it }),
                        exit = slideOutVertically(targetOffsetY = { it })
                    ) {
                        // Retained across the exit animation so the bar slides out showing its
                        // final numbers instead of blanking the instant the run clears.
                        val lastProgress = remember { mutableStateOf(state.exportProgress) }
                        state.exportProgress?.let { lastProgress.value = it }
                        lastProgress.value?.let { progress ->
                            ExportProgressBar(
                                state = progress,
                                onCancel = { mainViewModel.cancelExport() }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            val spatialSpec = when (state.prefs.animationIntensity) {
                AnimationIntensity.LOW -> snap<IntOffset>()
                AnimationIntensity.MEDIUM,
                AnimationIntensity.HIGH -> MaterialTheme.motionScheme.slowSpatialSpec<IntOffset>()
            }
            val effectsSpec = when (state.prefs.animationIntensity) {
                AnimationIntensity.LOW -> snap<Float>()
                AnimationIntensity.MEDIUM,
                AnimationIntensity.HIGH -> MaterialTheme.motionScheme.slowEffectsSpec<Float>()
            }
            val useSharedTransitions = state.prefs.animationIntensity == AnimationIntensity.HIGH

            SharedTransitionLayout {
                val sharedScope = if (useSharedTransitions) this@SharedTransitionLayout else null
                val entryProvider = entryProvider<NavKey> {
                    entry<ThorRoute.Home> {
                        HomeScreen(
                            onOpenVisionSettings = ::openVisionSettings,
                            viewModel = homeViewModel,
                            onNavigateToApps = {
                                activeDestination = AppDestinations.APPS
                            },
                            onNavigateToFreezer = {
                                activeDestination = AppDestinations.FREEZER
                            },
                            onNavigateToSuspendedApps = {
                                homeBackStack.add(ThorRoute.SuspendedApps)
                            },
                            // No confirmation dialog: the action now scans, then opens a picker that
                            // names every app it would touch. Confirming a list beats confirming a
                            // warning about a list you were never shown.
                            onReinstallAll = { mainViewModel.onAppAction(AppClickAction.ReinstallAll) },
                            // No type argument any more: `pm trim-caches` takes no package list and
                            // PackageManagerService evicts by LRU across the volume, so "user apps only"
                            // was never a promise Thor could keep. The tap opens the confirmation sheet.
                            onClearAllCache = { mainViewModel.requestClearAllCaches() },
                            onFilterByInstaller = { type, installer ->
                                appListViewModel.showAppsFromInstaller(type, installer)
                                activeDestination = AppDestinations.APPS
                            },
                            onNavigateToExtensionManager = {
                                homeBackStack.add(ThorRoute.ExtensionManager)
                            },
                            onNavigateToBackupRestoreHub = {
                                homeBackStack.add(ThorRoute.BackupRestoreHub)
                            },
                            onNavigateToQueue = openQueue,
                        )
                    }

                    entry<ThorRoute.Apps>(
                        metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { AppDetailPlaceholder() })
                    ) {
                        val activeDetailRoute =
                            appsBackStack.lastOrNull() as? ThorRoute.AppInfoDetails
                        if (isLandscapePhone && activeDetailRoute != null) {
                            AppInfoDetailsScreen(
                                packageName = activeDetailRoute.packageName,
                                appName = activeDetailRoute.appName,
                                sharedTransitionScope = sharedScope,
                                onBack = {
                                    if (appsBackStack.size > 1) {
                                        appsBackStack.removeLastOrNull()
                                    }
                                },
                                onNavigateToPermissionManager = { pkg, name ->
                                    appsBackStack.add(ThorRoute.PermissionManager(pkg, name))
                                },
                                onAppAction = { action ->
                                    checkAndProcessAction(action, { pendingSingleAction = it }) {
                                        mainViewModel.onAppAction(it)
                                    }
                                },
                                showOnlyHeaderAndActions = true
                            )
                        } else {
                            AppListScreen(
                                viewModel = appListViewModel,
                                sharedTransitionScope = sharedScope,
                                // Only push the details route where a detail pane can actually show it.
                                // Without a second partition the route does not sit beside the list, it
                                // replaces it full-screen — the jump this whole change exists to remove.
                                // A null callback keeps the tap on AppInfoSheet, which now carries the
                                // same tabbed body anyway.
                                onNavigateToAppInfo = if (hasDetailPane) {
                                    { pkg, name ->
                                        appsBackStack.add(
                                            ThorRoute.AppInfoDetails(
                                                pkg,
                                                name
                                            )
                                        )
                                    }
                                } else {
                                    null
                                },
                                onAppAction = { action ->
                                    if (action is AppClickAction.ManagePermissions) {
                                        appsBackStack.add(
                                            ThorRoute.PermissionManager(
                                                action.appInfo.packageName,
                                                action.appInfo.appName ?: ""
                                            )
                                        )
                                    } else {
                                        checkAndProcessAction(
                                            action,
                                            { pendingSingleAction = it }) {
                                            mainViewModel.onAppAction(it)
                                        }
                                    }
                                },
                                onMultiAppAction = { pendingMultiAction = it },
                                onNavigateToQueue = openQueue,
                            )
                        }
                    }

                    entry<ThorRoute.SuspendedApps> {
                        val suspendedViewModel: AppListViewModel = koinViewModel(key = "suspended-apps")
                        LaunchedEffect(suspendedViewModel) {
                            suspendedViewModel.showSuspendedApps()
                        }
                        AppListScreen(
                            title = stringResource(R.string.suspended),
                            icon = R.drawable.warning,
                            viewModel = suspendedViewModel,
                            onBack = { currentBackStack.removeLastOrNull() },
                            onAppAction = { action ->
                                if (action is AppClickAction.ManagePermissions) {
                                    currentBackStack.add(ThorRoute.PermissionManager(
                                        action.appInfo.packageName, action.appInfo.appName ?: "",
                                    ))
                                } else {
                                    checkAndProcessAction(action, { pendingSingleAction = it }) {
                                        mainViewModel.onAppAction(it)
                                    }
                                }
                            },
                            onMultiAppAction = { pendingMultiAction = it },
                            onNavigateToQueue = openQueue,
                        )
                    }

                    entry<ThorRoute.Freezer>(
                        metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { AppDetailPlaceholder() })
                    ) {
                        // No landscape detail-pane branch here any more: the freezer's only route to
                        // ThorRoute.AppInfoDetails was the sheet's "Details" action, which now expands
                        // the sheet in place instead. Nothing pushes that route onto freezerBackStack.
                        FreezerScreen(
                            viewModel = freezerViewModel,
                            sharedTransitionScope = sharedScope,
                            onAppAction = { action ->
                                if (action is AppClickAction.ManagePermissions) {
                                    freezerBackStack.add(
                                        ThorRoute.PermissionManager(
                                            action.appInfo.packageName,
                                            action.appInfo.appName ?: ""
                                        )
                                    )
                                } else {
                                    checkAndProcessAction(action, { pendingSingleAction = it }) {
                                        mainViewModel.onAppAction(it)
                                    }
                                }
                            },
                            onMultiAppAction = { pendingMultiAction = it },
                            onNavigateToQueue = openQueue,
                        )
                    }

                    entry<ThorRoute.Settings>(
                        metadata = ListDetailSceneStrategy.listPane(
                            detailPlaceholder = { SettingsDetailPlaceholder() }
                        )
                    ) {
                        SettingsScreen(
                            onOpenVisionSettings = ::openVisionSettings,
                            viewModel = settingsViewModel,
                            // Gated on the pane directive, never on isWideScreen — the two are in scope
                            // four lines apart above and the comment there exists because this mistake
                            // has been made once already. On a 600-839 dp window isWideScreen is true
                            // while maxHorizontalPartitions is still 1, so the index would mark a row as
                            // selected while occupying the whole window and showing none of it.
                            selectedCategory = if (hasDetailPane) {
                                (settingsBackStack.lastOrNull() as? ThorRoute.SettingsCategory)
                                    ?.let { SettingsCategory.fromId(it.id) }
                            } else {
                                null
                            },
                            onOpenCategory = { category, focus ->
                                val route = ThorRoute.SettingsCategory(category.id, focus?.name)
                                // Replace, don't stack. Picking a second category is ordinary use of a
                                // two-pane layout — the list stays put and the right-hand side changes —
                                // and stacking would make Back walk every category visited on the way in
                                // before it reaches the index. The hierarchy is two deep by design
                                // (Option C's depth limit); a settings back stack four entries tall means
                                // the index is no longer one Back away, which is the property the split
                                // was for.
                                //
                                // Everything above the index goes, not merely a SettingsCategory sitting
                                // on top. Extensions pushes ExtensionManager, which is *also* a detail
                                // pane, so the index stays visible beside it — the user can pick a second
                                // category at a moment when the top of the stack is not a category, and a
                                // guard that only recognised SettingsCategory appended instead. Truncating
                                // to the index is the only spelling of "replace" that holds for every
                                // route a category can open. Index 0 is ThorRoute.Settings by
                                // construction (rememberNavBackStack above), so size 1 *is* the index.
                                while (settingsBackStack.size > 1) {
                                    settingsBackStack.removeAt(settingsBackStack.lastIndex)
                                }
                                settingsBackStack.add(route)
                            },
                            onNavigateToQueue = openQueue,
                        )
                    }

                    entry<ThorRoute.VisionSettings> {
                        VisionSettingsScreen(
                            openWadb = openWadb,
                            onWadbOpened = onWadbOpened,
                            onBack = { currentBackStack.removeLastOrNull() },
                        )
                    }
                    entry<ThorRoute.Queue> {
                        QueueScreen(
                            onBack = { currentBackStack.removeLastOrNull() },
                            onTaskSelected = openTaskDetail,
                            onActionDispatch = handleTaskActionDispatch,
                        )
                    }

                    entry<ThorRoute.TaskDetail>(
                        metadata = DialogSceneStrategy.dialog(
                            DialogProperties(
                                dismissOnBackPress = true,
                                dismissOnClickOutside = true,
                                usePlatformDefaultWidth = false,
                            ),
                        ),
                    ) { route ->
                        TaskDetailScreen(
                            route = route,
                            onBackground = {
                                taskNavigationCoordinator.onDetailDismissed(
                                    java.util.UUID.fromString(route.taskId),
                                )
                                currentBackStack.removeLastOrNull()
                            },
                            onActionDispatch = { result ->
                                handleTaskDetailActionResult(
                                    backStack = currentBackStack,
                                    route = route,
                                    result = result,
                                    onDetailDismissed = taskNavigationCoordinator::onDetailDismissed,
                                    onRoute = taskActionRouteState::activate,
                                )
                            },
                            showAsDialog = false,
                        )
                    }

                    entry<ThorRoute.SettingsCategory>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) { route ->
                        val popSelf = {
                            if (settingsBackStack.size > 1) {
                                settingsBackStack.removeLastOrNull()
                            }
                            Unit
                        }
                        // Resolved here rather than in the route, because a route holds data and this is
                        // a question only the current build can answer. A persisted back stack outlives
                        // an app update (see ThorRoute.SettingsCategory), so `id` can name a category
                        // this build merged away — null, and the entry shows nothing and pops itself,
                        // which lands the user on the index rather than on a blank screen.
                        //
                        // Unqualified `SettingsCategory` is the settings *enum*; the route of the same
                        // name is nested in ThorRoute and is spelled with that prefix everywhere here.
                        val category = remember(route.id) { SettingsCategory.fromId(route.id) }
                        if (category == null) {
                            LaunchedEffect(route) { popSelf() }
                        } else {
                            SettingsCategoryScreen(
                                category = category,
                                // Same tolerance for the same reason: a row renamed between the save and
                                // the restore is simply no focus, not a crash and not a wrong row.
                                focus = remember(route.focus) {
                                    route.focus?.let { name ->
                                        SettingsRowId.entries.firstOrNull { it.name == name }
                                    }
                                },
                                viewModel = settingsViewModel,
                                onBack = popSelf,
                                onOpenRestore = { mainViewModel.openRestoreSheet() },
                                onNavigateToExtensionManager = {
                                    settingsBackStack.add(ThorRoute.ExtensionManager)
                                },
                                onNavigateToCustomizeAppInfoActions = {
                                    settingsBackStack.add(ThorRoute.AppInfoActionsCustomization)
                                },
                                onNavigateToCustomizeAppListMultiActions = {
                                    settingsBackStack.add(ThorRoute.AppListMultiActionsCustomization)
                                },
                                onNavigateToCustomizeFreezerMultiActions = {
                                    settingsBackStack.add(ThorRoute.FreezerMultiActionsCustomization)
                                },
                                onNavigateToCustomizeNavigation = {
                                    settingsBackStack.add(ThorRoute.NavigationCustomization)
                                },
                            )
                        }
                    }

                    // A shim, and the only thing left of the restore *route*. Restore is a sheet now
                    // (hosted in GLOBAL OVERLAYS below), so nothing pushes this — but a back stack saved
                    // by the previous build can still hold it: `rememberNavBackStack` state is persisted
                    // for task restoration, which survives an app update. Deleting the route outright
                    // would make that stack fail to deserialise, so the entry stays for one release and
                    // forwards to the sheet instead of rendering anything.
                    entry<ThorRoute.ArchiveRestore> { route ->
                        LaunchedEffect(route) {
                            if (currentBackStack.size > 1) {
                                currentBackStack.removeLastOrNull()
                            }
                            mainViewModel.openRestoreSheet(route.uriString)
                        }
                    }

                    entry<ThorRoute.ExtensionManager>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        ExtensionManagerScreen(
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            onBrowse = {
                                currentBackStack.add(ThorRoute.ExtensionBrowse)
                            },
                            onSettingsEditor = { currentBackStack.add(ThorRoute.SettingsEditor) },
                            onKernelFlasher = { currentBackStack.add(ThorRoute.KernelFlasher) },
                        )
                    }

                    entry<ThorRoute.SettingsEditor>(metadata = ListDetailSceneStrategy.detailPane()) {
                        com.valhalla.thor.presentation.settingseditor.SettingsEditorScreen(onBack = {
                            if (currentBackStack.size > 1) currentBackStack.removeLastOrNull()
                        })
                    }

                    entry<ThorRoute.KernelFlasher>(metadata = ListDetailSceneStrategy.detailPane()) {
                        com.valhalla.thor.presentation.kernel.KernelFlasherScreen(
                            onBack = {
                                if (currentBackStack.size > 1) currentBackStack.removeLastOrNull()
                            },
                            // MainScreen already applies this padding to NavDisplay. Let the
                            // flasher handle only the system insets that remain (including its
                            // navigation bar while the main bottom bar is hidden).
                            modifier = Modifier.consumeWindowInsets(innerPadding),
                        )
                    }

                    entry<ThorRoute.ExtensionBrowse>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        ExtensionBrowseScreen(
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            }
                        )
                    }

                    // Use the full window for the editor rather than retaining the settings index.
                    entry<ThorRoute.NavigationCustomization> {
                        val customizationState by settingsViewModel.uiState.collectAsStateWithLifecycle()
                        NavigationCustomizationScreen(
                            preferences = customizationState.prefs.navigationBar,
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            onApply = settingsViewModel::applyNavigationBarPreferences,
                        )
                    }

                    entry<ThorRoute.AppInfoActionsCustomization>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        AppInfoActionsCustomizationScreen(
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            viewModel = settingsViewModel
                        )
                    }

                    entry<ThorRoute.AppListMultiActionsCustomization>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        MultiAppActionsCustomizationScreen(
                            layout = MultiAppActionLayout.APP_LIST,
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            viewModel = settingsViewModel,
                        )
                    }

                    entry<ThorRoute.FreezerMultiActionsCustomization>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        MultiAppActionsCustomizationScreen(
                            layout = MultiAppActionLayout.FREEZER,
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            viewModel = settingsViewModel,
                        )
                    }

                    entry<ThorRoute.BackupRestoreHub>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) {
                        BackupRestoreHubScreen(
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            onOpenBackupSheet = { pkg, label ->
                                mainViewModel.openBackupSheet(pkg, label)
                            },
                            onOpenRestoreSheet = { uriString ->
                                mainViewModel.openRestoreSheet(uriString)
                            },
                        )
                    }

                    entry<ThorRoute.PermissionManager>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) { route ->
                        PermissionManagerScreen(
                            packageName = route.packageName,
                            appName = route.appName,
                            sharedTransitionScope = sharedScope,
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            }
                        )
                    }

                    entry<ThorRoute.AppInfoDetails>(
                        metadata = ListDetailSceneStrategy.detailPane()
                    ) { route ->
                        AppInfoDetailsScreen(
                            packageName = route.packageName,
                            appName = route.appName,
                            sharedTransitionScope = sharedScope,
                            onBack = {
                                if (currentBackStack.size > 1) {
                                    currentBackStack.removeLastOrNull()
                                }
                            },
                            onNavigateToPermissionManager = { pkg, name ->
                                currentBackStack.add(ThorRoute.PermissionManager(pkg, name))
                            },
                            onAppAction = { action ->
                                checkAndProcessAction(action, { pendingSingleAction = it }) {
                                    mainViewModel.onAppAction(it)
                                }
                            },
                            // showOnlyTabs suppresses this screen's top bar *and* its header and action
                            // row, on the understanding that the list pane is rendering those instead
                            // (the isLandscapePhone branch on entry<ThorRoute.Apps>). With no second
                            // partition there is no list pane doing that, and NavDisplay renders this
                            // entry alone — tabs with no title, no actions and no way back. Nothing
                            // pushes the route without a detail pane any more, but a window can still
                            // shrink under a route that is already on the stack (unfolding, resizing a
                            // split-screen window), so the condition has to be checked here too.
                            showOnlyTabs = isLandscapePhone && hasDetailPane
                        )
                    }
                }

                // Decorate entries for each back stack
                val homeDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                    rememberViewModelStoreNavEntryDecorator()
                )
                val homeEntries = rememberDecoratedNavEntries(
                    backStack = homeBackStack,
                    entryDecorators = homeDecorators,
                    entryProvider = entryProvider
                )

                val appsDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                    rememberViewModelStoreNavEntryDecorator()
                )
                val appsEntries = rememberDecoratedNavEntries(
                    backStack = appsBackStack,
                    entryDecorators = appsDecorators,
                    entryProvider = entryProvider
                )

                val freezerDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                    rememberViewModelStoreNavEntryDecorator()
                )
                val freezerEntries = rememberDecoratedNavEntries(
                    backStack = freezerBackStack,
                    entryDecorators = freezerDecorators,
                    entryProvider = entryProvider
                )

                val settingsDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                    rememberViewModelStoreNavEntryDecorator()
                )
                val settingsEntries = rememberDecoratedNavEntries(
                    backStack = settingsBackStack,
                    entryDecorators = settingsDecorators,
                    entryProvider = entryProvider
                )

                val entries =
                    remember(activeTab, homeEntries, appsEntries, freezerEntries, settingsEntries) {
                        when (activeTab) {
                            ThorRoute.Home -> homeEntries
                            ThorRoute.Apps -> appsEntries
                            ThorRoute.Freezer -> freezerEntries
                            ThorRoute.Settings -> settingsEntries
                            else -> homeEntries
                        }
                    }

                Box(
                    modifier = Modifier
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .fillMaxSize()
                ) {
                    NavDisplay(
                        entries = entries,
                        onBack = {
                            (currentBackStack.lastOrNull() as? ThorRoute.TaskDetail)
                                ?.taskId
                                ?.let { taskId ->
                                    runCatching { java.util.UUID.fromString(taskId) }.getOrNull()
                                }
                                ?.let(taskNavigationCoordinator::onDetailDismissed)
                            if (currentBackStack.size > 1) {
                                currentBackStack.removeLastOrNull()
                            }
                        },
                        sceneStrategies = listOf(dialogStrategy, listDetailStrategy),
                        transitionSpec = {
                            (fadeIn(animationSpec = effectsSpec) + slideInHorizontally(
                                initialOffsetX = { it },
                                animationSpec = spatialSpec
                            )) togetherWith (fadeOut(animationSpec = effectsSpec) + slideOutHorizontally(
                                targetOffsetX = { -it },
                                animationSpec = spatialSpec
                            ))
                        },
                        popTransitionSpec = {
                            (fadeIn(animationSpec = effectsSpec) + slideInHorizontally(
                                initialOffsetX = { -it },
                                animationSpec = spatialSpec
                            )) togetherWith (fadeOut(animationSpec = effectsSpec) + slideOutHorizontally(
                                targetOffsetX = { it },
                                animationSpec = spatialSpec
                            ))
                        },
                        predictivePopTransitionSpec = {
                            (fadeIn(animationSpec = effectsSpec) + slideInHorizontally(
                                initialOffsetX = { -it },
                                animationSpec = spatialSpec
                            )) togetherWith (fadeOut(animationSpec = effectsSpec) + slideOutHorizontally(
                                targetOffsetX = { it },
                                animationSpec = spatialSpec
                            ))
                        }
                    )

                    TaskActionRouteHost(state = taskActionRouteState)

                    // --- GLOBAL OVERLAYS ---
                    if (pendingMultiAction != null) {
                        MultiAppAffirmationDialog(
                            multiAppAction = pendingMultiAction!!,
                            onConfirm = {
                                mainViewModel.onMultiAppAction(pendingMultiAction!!)
                                pendingMultiAction = null
                            },
                            onRejected = { pendingMultiAction = null }
                        )
                    }

                    if (pendingSingleAction != null) {
                        val action = pendingSingleAction!!
                        val (title, text, icon) = when (action) {
                            is AppClickAction.Kill -> Triple(
                                stringResource(R.string.kill_app_title),
                                stringResource(
                                    R.string.kill_app_desc,
                                    action.appInfo.appName ?: ""
                                ),
                                R.drawable.danger
                            )

                            else -> Triple(
                                stringResource(R.string.confirm),
                                stringResource(R.string.are_you_sure),
                                R.drawable.thor_mono
                            )
                        }

                        AffirmationDialog(
                            title = title,
                            text = text,
                            icon = icon,
                            onConfirm = {
                                mainViewModel.onAppAction(action)
                                pendingSingleAction = null
                            },
                            onRejected = { pendingSingleAction = null }
                        )
                    }

                    if (state.fixStoreUnavailable) {
                        FixStoreUnavailableDialog(
                            onDismiss = mainViewModel::dismissFixStoreUnavailable,
                        )
                    }

                    state.fixStoreSelection?.let { selection ->
                        val labelResolver: InstallerLabelResolver = koinInject()
                        FixStoreSheet(
                            selection = selection,
                            labelFor = labelResolver::labelFor,
                            onToggle = { mainViewModel.toggleFixStoreTarget(it) },
                            onSetAll = { mainViewModel.setAllFixStoreTargets(it) },
                            onConfirm = { mainViewModel.confirmFixStore() },
                            onDismiss = { mainViewModel.dismissFixStorePicker() }
                        )
                    }

                    if (state.loggerState.isVisible) {
                        TermLoggerDialog(
                            title = state.loggerState.title,
                            logs = state.loggerState.logs,
                            isOperationComplete = state.loggerState.isComplete,
                            isOperationSuccessful = state.loggerState.isSuccessful,
                            onSupport = if (state.canInviteToSupport && state.loggerState.isSuccessful) {
                                { mainViewModel.openSupportFromSuccess() }
                            } else null,
                            isStopping = state.loggerState.isStopping,
                            onStop = if (state.loggerState.canStop) {
                                { mainViewModel.requestStopBatch() }
                            } else {
                                null
                            },
                            onDismiss = { mainViewModel.dismissLogger() }
                        )
                    }

                    // Hosted here rather than in HomeScreen because the clear outlives the screen that
                    // started it: switching tabs mid-operation must not cancel it or lose the byte
                    // count. The state lives in MainViewModel for the same reason.
                    state.cacheClear?.let { cacheClear ->
                        ClearAllCacheSheet(
                            state = cacheClear,
                            // Formatted here, not in the ViewModel: Formatter needs a Context, and the
                            // short form is locale-aware, so it has to be resolved at draw time.
                            // Zero is formatted like any other number rather than being filtered out —
                            // the sheet has a sentence for "there was nothing left", and dropping it to
                            // null here would put a measured zero in the *unmeasured* branch and tell a
                            // user who has usage access to go and grant usage access.
                            formattedFreedBytes = (cacheClear as? CacheClearState.Done)
                                ?.freedBytes
                                ?.let { Formatter.formatShortFileSize(context, it) },
                            onConfirm = { mainViewModel.confirmClearAllCaches() },
                            onDismiss = { mainViewModel.dismissCacheClear() },
                            onSupport = if (state.canInviteToSupport && cacheClear is CacheClearState.Done) {
                                { mainViewModel.openSupportFromSuccess() }
                            } else null,
                        )
                    }

                    // Restore is a sheet, and it is hosted here rather than in a tab's back stack because
                    // a restore outlives the section it was started from: the Settings row, an incoming
                    // `.thorbak`, and a tap on a running restore's notification all open the same one,
                    // and switching tabs mid-restore must not tear it down. This is also what makes the
                    // suppression in ObserveInterruptedRestoreUseCase load-bearing — the Settings section
                    // really is composed underneath, so it must not announce the restore that is on
                    // screen above it.
                    state.restoreSheet?.let { restore ->
                        ArchiveRestoreSheet(
                            uriString = restore.uriString,
                            onDismiss = { mainViewModel.dismissRestoreSheet() }
                        )
                    }

                    // Only ever opened by a notification tap — see [BackupSheetState]. The in-app route
                    // is the copy the app-info surfaces host themselves.
                    state.backupSheet?.let { backup ->
                        AppBackupSheet(
                            packageName = backup.packageName,
                            appLabel = backup.appLabel,
                            onDismiss = { mainViewModel.dismissBackupSheet() }
                        )
                    }

                    state.launchFailureRecovery?.let { recovery ->
                        val stateDetail = recovery.statusDetail?.asString(context)
                            ?: stringResource(
                                when {
                                    recovery.restoreDisable && recovery.restoreSuspend ->
                                        R.string.launch_recovery_state_enabled_and_unsuspended
                                    recovery.restoreDisable ->
                                        R.string.launch_recovery_state_enabled
                                    else ->
                                        R.string.launch_recovery_state_unsuspended
                                },
                                recovery.appName,
                            )
                        AlertDialog(
                            onDismissRequest = mainViewModel::dismissLaunchFailureRecovery,
                            title = { Text(stringResource(R.string.cannot_launch_app)) },
                            text = { Text(stateDetail) },
                            confirmButton = {
                                TextButton(onClick = mainViewModel::restoreLaunchRestriction) {
                                    Text(stringResource(R.string.launch_recovery_restore_action))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = mainViewModel::dismissLaunchFailureRecovery) {
                                    Text(stringResource(R.string.launch_recovery_keep_active))
                                }
                            },
                        )
                    }

                    if (showExitConfirmation) {
                        AffirmationDialog(
                            title = stringResource(R.string.exit_thor_title),
                            text = stringResource(R.string.exit_thor_desc),
                            icon = R.drawable.exit_to_app,
                            onConfirm = {
                                showExitConfirmation = false
                                onExit()
                            },
                            onRejected = { showExitConfirmation = false }
                        )
                    }

                    // Resolved here rather than in MainScreen's parameter defaults: a default argument
                    // is evaluated during the first composition, and instantiating the store flavour's
                    // processor there put the Play billing bind on the first-frame main thread purely
                    // to observe one flag.
                    val billingProcessor: BillingProcessor = koinInject()
                    val showThankYouDialog by billingProcessor.showThankYouDialog.collectAsStateWithLifecycle()
                    if (showThankYouDialog) {
                        ThankYouDialog(
                            onDismiss = { billingProcessor.dismissThankYouDialog() }
                        )
                    }

                    if (state.showSupportDeveloperPrompt) {
                        SupportDeveloperHelper(
                            onDismiss = { mainViewModel.markSupportDeveloperPromptShown() }
                        )
                    }
                }
            }
        }
    }
    }
}

private fun checkAndProcessAction(
    action: AppClickAction,
    onRequireConfirmation: (AppClickAction) -> Unit,
    onExecute: (AppClickAction) -> Unit
) {
    when (action) {
        // ReinstallAll used to be here too. It confirms through its own picker now, which names
        // the apps instead of warning about them.
        is AppClickAction.Kill -> onRequireConfirmation(action)

        else -> onExecute(action)
    }
}

@Composable
private fun AppDetailPlaceholder() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                painter = painterResource(R.drawable.thor_mono),
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.select_app_details),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
