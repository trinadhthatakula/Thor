// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.backup.hub

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.text.input.clearText
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.SubcomposeAsyncImage
import com.valhalla.thor.presentation.widgets.ThorTooltip
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.repository.ArchiveDeleteFailure
import com.valhalla.thor.domain.repository.BackupArchiveSourceKind
import com.valhalla.thor.domain.repository.BackupArchiveItem
import com.valhalla.thor.domain.repository.BackupArchiveKind
import com.valhalla.thor.presentation.home.components.BentoTile
import com.valhalla.thor.presentation.installer.InstallerViewModel
import com.valhalla.thor.presentation.installer.PortableInstaller
import com.valhalla.thor.presentation.utils.ArchiveIconModel
import com.valhalla.thor.presentation.utils.rememberBaseApkSha256
import com.valhalla.thor.presentation.utils.ApkFingerprint
import com.valhalla.thor.presentation.utils.ApkVersionText
import com.valhalla.thor.presentation.utils.apkVersionCode
import com.valhalla.thor.presentation.widgets.AppIcon
import com.valhalla.thor.util.AppLocale
import com.valhalla.thor.util.Logger
import org.koin.androidx.compose.koinViewModel
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupRestoreHubScreen(
    onBack: () -> Unit,
    onOpenBackupSheet: (packageName: String, appLabel: String) -> Unit,
    onOpenRestoreSheet: (uriString: String?) -> Unit,
    viewModel: BackupRestoreHubViewModel = koinViewModel(),
    installerViewModel: InstallerViewModel = koinViewModel(),
) {
    LifecycleResumeEffect(Unit) {
        viewModel.refreshArchives()
        onPauseOrDispose { }
    }

    val state by viewModel.state.collectAsStateWithLifecycle()
    val archiveSearch = rememberTextFieldState(state.archiveQuery)
    LaunchedEffect(archiveSearch, viewModel) {
        snapshotFlow { archiveSearch.text.toString() }.collect { viewModel.setArchiveQuery(it) }
    }
    val context = LocalContext.current
    var showInstallerSheet by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                viewModel.reconnectFolder(uri.toString())
            } catch (_: Exception) {
                viewModel.reportFolderSelectionFailure()
            }
        }
    }
    val chooseFolder = { folderPicker.launch(null) }

    val handleRestoreOrInstall = { item: BackupArchiveItem ->
        if (item.kind == BackupArchiveKind.DATA_BACKUP) {
            onOpenRestoreSheet(item.uriString)
        } else {
            installerViewModel.parsePackage(item.uriString.toUri())
            showInstallerSheet = true
        }
    }

    val safFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val doc = DocumentFile.fromSingleUri(context, uri)
            val name = doc?.name?.lowercase().orEmpty()
            val path = uri.path?.lowercase().orEmpty()
            val isBundle =
                name.endsWith(".apk") || name.endsWith(".xapk") || name.endsWith(".apks") ||
                        path.endsWith(".apk") || path.endsWith(".xapk") || path.endsWith(".apks")
            if (isBundle) {
                installerViewModel.parsePackage(uri)
                showInstallerSheet = true
            } else {
                onOpenRestoreSheet(uri.toString())
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.backup_and_restore),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshArchives() }) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.refresh),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0)
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding)
                .consumeWindowInsets(innerPadding).imePadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "actions") {
                HeroActionCards(
                    onBackupClick = viewModel::showAppPicker,
                    onRestoreClick = { safFilePickerLauncher.launch(arrayOf("*/*")) },
                )
            }
            item(key = "header") {
                BackupsSectionHeader(totalCount = state.archives.size, totalSizeBytes = state.totalSizeBytes)
            }
            item(key = "archive_search") {
                var sortExpanded by remember { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        state = archiveSearch,
                        label = { Text(stringResource(R.string.backup_hub_search_archives)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            if (archiveSearch.text.isNotEmpty()) IconButton(onClick = { archiveSearch.clearText() }) {
                                Icon(painterResource(R.drawable.round_close), stringResource(R.string.cd_clear))
                            }
                        },
                    )
                    Box {
                        OutlinedButton(onClick = { sortExpanded = true }) {
                            Text(stringResource(R.string.sort_by) + ": " + stringResource(
                                if (state.archiveSort == BackupArchiveSort.NEWEST) R.string.backup_hub_newest else R.string.sort_by_name,
                            ))
                        }
                        DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                            BackupArchiveSort.entries.forEach { sort ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (sort == BackupArchiveSort.NEWEST) R.string.backup_hub_newest else R.string.sort_by_name)) },
                                    onClick = { viewModel.setArchiveSort(sort); sortExpanded = false },
                                )
                            }
                        }
                    }
                }
            }
            if (state.showFilterChips) item(key = "filters") {
                DynamicFilterChips(activeFilter = state.activeFilter, onFilterSelect = viewModel::setFilter)
            }
            if (state.isLoading) item(key = "loading") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.scanFailed || state.folderSelectionFailed) item(key = "scan_error") {
                ArchiveRecoveryCard(
                    message = stringResource(if (state.folderSelectionFailed) R.string.backup_hub_folder_failed else R.string.backup_hub_scan_failed),
                    actionLabel = stringResource(if (state.folderSelectionFailed) R.string.backup_hub_choose_folder else R.string.refresh),
                    onAction = if (state.folderSelectionFailed) chooseFolder else viewModel::refreshArchives,
                )
            }
            items(state.unavailableSources, key = { "source_${it.kind}" }) { source ->
                val custom = source.kind == BackupArchiveSourceKind.CUSTOM_FOLDER
                val location = if (custom) {
                    source.uriString?.toUri()?.lastPathSegment ?: stringResource(R.string.backup_hub_custom_folder)
                } else "Downloads/Thor"
                ArchiveRecoveryCard(
                    message = stringResource(R.string.backup_hub_source_unavailable, location),
                    actionLabel = stringResource(if (custom) R.string.backup_hub_choose_folder else R.string.refresh),
                    onAction = if (custom) chooseFolder else viewModel::refreshArchives,
                    supportingText = if (custom) stringResource(R.string.backup_hub_folder_hint) else null,
                )
            }
            state.deletionIssue?.let { issue ->
                item(key = "delete_error") {
                    ArchiveRecoveryCard(
                        message = stringResource(R.string.backup_hub_delete_failed, issue.archive.displayName),
                        supportingText = stringResource(when (issue.reason) {
                            ArchiveDeleteFailure.ACCESS_DENIED -> R.string.backup_hub_delete_access
                            ArchiveDeleteFailure.READ_ONLY -> R.string.backup_hub_delete_read_only
                            ArchiveDeleteFailure.NOT_FOUND -> R.string.backup_hub_delete_missing
                            ArchiveDeleteFailure.UNAVAILABLE -> R.string.backup_hub_delete_unavailable
                        }),
                        actionLabel = stringResource(if (issue.reason == ArchiveDeleteFailure.NOT_FOUND) R.string.refresh else R.string.retry_label),
                        onAction = {
                            if (issue.reason == ArchiveDeleteFailure.NOT_FOUND) {
                                viewModel.dismissDeletionIssue(); viewModel.refreshArchives()
                            } else viewModel.requestDeleteArchive(issue.archive)
                        },
                        onDismiss = viewModel::dismissDeletionIssue,
                    )
                }
            }
            val archives = state.filteredArchives
            if (!state.isLoading && state.archives.isEmpty() &&
                state.unavailableSources.isEmpty() && !state.scanFailed && !state.folderSelectionFailed) {
                item(key = "empty") { EmptyStateKnowledgeCards() }
            } else if (!state.isLoading && state.archives.isNotEmpty() && archives.isEmpty()) {
                item(key = "no_matches") {
                    Column {
                        Text(stringResource(R.string.backup_hub_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { archiveSearch.clearText(); viewModel.setFilter(BackupHubFilter.ALL) }) {
                            Text(stringResource(R.string.cd_settings_search_clear))
                        }
                    }
                }
            }
            items(archives, key = { it.uriString }) { item ->
                ArchiveItemCard(
                    item = item,
                    onRestore = { handleRestoreOrInstall(item) },
                    onShare = {
                        val parsedUri = item.uriString.toUri()
                        val shareUri =
                            if (parsedUri.scheme == "file" && parsedUri.path != null) {
                                try {
                                    FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.provider",
                                        File(parsedUri.path!!)
                                    )
                                } catch (e: Exception) {
                                    Logger.e(
                                        "BackupRestoreHub",
                                        "Failed to get share URI for file",
                                        e
                                    )
                                    Toast.makeText(
                                        context,
                                        R.string.unknown_error_occurred,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    null
                                }
                            } else {
                                parsedUri
                            } ?: return@ArchiveItemCard
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "*/*"
                            putExtra(Intent.EXTRA_STREAM, shareUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(
                            Intent.createChooser(
                                shareIntent,
                                item.displayName
                            )
                        )
                    },
                    onDelete = { viewModel.requestDeleteArchive(item) },
                )
            }
        }
    }

    // Modal App Picker Sheet
    if (state.isAppPickerVisible) {
        AppPickerBottomSheet(
            searchQuery = state.appPickerSearchQuery,
            apps = state.filteredInstalledApps,
            onSearchChange = { viewModel.updateAppPickerSearch(it) },
            onAppSelect = { app ->
                viewModel.hideAppPicker()
                onOpenBackupSheet(app.packageName, app.appName ?: app.packageName)
            },
            onDismiss = { viewModel.hideAppPicker() },
        )
    }

    // Delete Confirmation Dialog
    state.archiveToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteArchive() },
            title = { Text(stringResource(R.string.backup_hub_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.backup_hub_delete_confirm_message,
                        target.displayName,
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmDeleteArchive() }
                ) {
                    Text(
                        stringResource(R.string.backup_hub_action_delete),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDeleteArchive() }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showInstallerSheet) {
        PortableInstaller(
            onDismiss = { showInstallerSheet = false },
            viewModel = installerViewModel,
        )
    }
}

@Composable
internal fun HeroActionCards(
    onBackupClick: () -> Unit,
    onRestoreClick: () -> Unit,
) {
    val backupTitle = stringResource(R.string.backup_hub_hero_backup_title)
    val backupDesc = stringResource(R.string.backup_hub_hero_backup_desc)
    val restoreTitle = stringResource(R.string.backup_hub_hero_restore_title)
    val restoreDesc = stringResource(R.string.backup_hub_hero_restore_desc)
    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackVertically = remember(
            maxWidth, density.fontScale, density.density, backupTitle, restoreTitle, titleStyle,
        ) {
            if (density.fontScale >= 1.3f || maxWidth < 340.dp) {
                true
            } else {
                val halfTileInnerPx = with(density) {
                    (((maxWidth - 12.dp) / 2f) - 36.dp).coerceAtLeast(0.dp).roundToPx()
                }
                val backupFits = textMeasurer.measure(backupTitle, titleStyle, maxLines = 1).size.width <= halfTileInnerPx
                val restoreFits = textMeasurer.measure(restoreTitle, titleStyle, maxLines = 1).size.width <= halfTileInnerPx
                !(backupFits && restoreFits)
            }
        }
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BentoTile(
                    title = backupTitle,
                    subtitle = backupDesc,
                    icon = R.drawable.settings_backup_restore,
                    isPrimary = true,
                    showSubtitle = true,
                    onClick = onBackupClick,
                    modifier = Modifier.fillMaxWidth(),
                )
                BentoTile(
                    title = restoreTitle,
                    subtitle = restoreDesc,
                    icon = R.drawable.apk_install,
                    isPrimary = false,
                    showSubtitle = true,
                    onClick = onRestoreClick,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BentoTile(
                    title = backupTitle,
                    subtitle = backupDesc,
                    icon = R.drawable.settings_backup_restore,
                    isPrimary = true,
                    showSubtitle = true,
                    onClick = onBackupClick,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )

                BentoTile(
                    title = restoreTitle,
                    subtitle = restoreDesc,
                    icon = R.drawable.apk_install,
                    isPrimary = false,
                    showSubtitle = true,
                    onClick = onRestoreClick,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun BackupsSectionHeader(
    totalCount: Int,
    totalSizeBytes: Long,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.backup_hub_saved_archives),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )

        if (totalCount > 0) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = "$totalCount (${
                        Formatter.formatShortFileSize(
                            context,
                            totalSizeBytes
                        )
                    })",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DynamicFilterChips(
    activeFilter: BackupHubFilter,
    onFilterSelect: (BackupHubFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = activeFilter == BackupHubFilter.ALL,
            onClick = { onFilterSelect(BackupHubFilter.ALL) },
            label = { Text(stringResource(R.string.backup_hub_filter_all)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        FilterChip(
            selected = activeFilter == BackupHubFilter.DATA_BACKUPS,
            onClick = { onFilterSelect(BackupHubFilter.DATA_BACKUPS) },
            label = { Text(stringResource(R.string.backup_hub_filter_backups)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        FilterChip(
            selected = activeFilter == BackupHubFilter.APP_BUNDLES,
            onClick = { onFilterSelect(BackupHubFilter.APP_BUNDLES) },
            label = { Text(stringResource(R.string.backup_hub_filter_bundles)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ArchiveItemCard(
    item: BackupArchiveItem,
    onRestore: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val formattedSize =
        remember(item.sizeBytes) { Formatter.formatShortFileSize(context, item.sizeBytes) }
    // The locale comes off this Context's Configuration, not from Locale.getDefault() — below API 33
    // the process default is the *device's* language whatever the in-app picker chose, which would put
    // an English date next to the size above it, formatted by android.text.format.Formatter from this
    // same Context. See AppLocale.localeOf and AppInfoDetailsScreen.formatTime.
    val locale = AppLocale.localeOf(context)
    val formattedDate = remember(item.dateModifiedEpochSec, locale) {
        if (item.dateModifiedEpochSec > 0) {
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
                .format(Date(item.dateModifiedEpochSec * 1000))
        } else {
            ""
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SubcomposeAsyncImage(
                    model = ArchiveIconModel(
                        uriString = item.uriString,
                        packageName = item.packageName,
                        displayName = item.displayName,
                        sizeBytes = item.sizeBytes,
                        lastModifiedEpochSec = item.dateModifiedEpochSec,
                    ),
                    contentDescription = null,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    loading = {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            LoadingIndicator(
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    },
                    error = {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (item.kind == BackupArchiveKind.DATA_BACKUP) {
                                        R.drawable.settings_backup_restore
                                    } else {
                                        R.drawable.apk_install
                                    }
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(26.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )

                // App Name, Package / File Name, Size
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.appName ?: item.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subLabel = if (item.appName != null) {
                        item.packageName ?: item.displayName
                    } else {
                        item.packageName
                    }
                    if (!subLabel.isNullOrBlank()) {
                        Text(
                            text = subLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val subtitleText = if (formattedDate.isNotBlank()) {
                        "$formattedSize · $formattedDate"
                    } else {
                        formattedSize
                    }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }

                // Leading Type Tag
                val isDataBackup = item.kind == BackupArchiveKind.DATA_BACKUP && !item.isInstallerOnly
                val isInstallerOnlyBackup = item.kind == BackupArchiveKind.DATA_BACKUP && item.isInstallerOnly
                Surface(
                    shape = CircleShape,
                    color = if (isDataBackup) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ) {
                    Text(
                        text = when {
                            isDataBackup -> stringResource(R.string.backup_hub_badge_data_backup)
                            isInstallerOnlyBackup -> stringResource(R.string.backup_hub_badge_installer_only)
                            else -> stringResource(R.string.backup_hub_badge_app_bundle)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isDataBackup) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            // Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ThorTooltip(stringResource(R.string.backup_hub_action_share)) {
                        IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.share),
                                contentDescription = stringResource(R.string.backup_hub_action_share),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ThorTooltip(stringResource(R.string.backup_hub_action_delete)) {
                        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.delete),
                                contentDescription = stringResource(R.string.backup_hub_action_delete),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                FilledTonalButton(
                    onClick = onRestore,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Icon(
                        painter = painterResource(
                            if (item.kind == BackupArchiveKind.DATA_BACKUP && !item.isInstallerOnly) {
                                R.drawable.settings_backup_restore
                            } else {
                                R.drawable.apk_install
                            }
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (item.kind == BackupArchiveKind.DATA_BACKUP && !item.isInstallerOnly) {
                                R.string.restore_start
                            } else {
                                R.string.install_action_install
                            }
                        ),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyStateKnowledgeCards() {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Main Header Banner
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.settings_backup_restore),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = stringResource(R.string.backup_hub_empty_saved_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = stringResource(R.string.backup_hub_empty_saved_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Educational Knowledge Tip Cards
        TipCard(
            title = stringResource(R.string.backup_hub_tip_thorbak_title),
            desc = stringResource(R.string.backup_hub_tip_thorbak_desc),
            iconRes = R.drawable.settings_backup_restore,
        )

        TipCard(
            title = stringResource(R.string.backup_hub_tip_bundle_title),
            desc = stringResource(R.string.backup_hub_tip_bundle_desc),
            iconRes = R.drawable.apk_install,
        )

        TipCard(
            title = stringResource(R.string.backup_hub_tip_discovery_title),
            desc = stringResource(R.string.backup_hub_tip_discovery_desc),
            iconRes = R.drawable.clear_all,
        )
    }
}

@Composable
private fun TipCard(
    title: String,
    desc: String,
    iconRes: Int,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier
                    .size(20.dp)
                    .padding(top = 2.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPickerBottomSheet(
    searchQuery: String,
    apps: List<AppInfo>,
    onSearchChange: (String) -> Unit,
    onAppSelect: (AppInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(
            SheetValue.Hidden, SheetValue.Expanded
        )
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.backup_hub_pick_app_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            val appSearch = rememberTextFieldState(searchQuery)
            LaunchedEffect(appSearch) {
                snapshotFlow { appSearch.text.toString() }.collect { onSearchChange(it) }
            }
            OutlinedTextField(
                state = appSearch,
                placeholder = { Text(stringResource(R.string.backup_hub_search_apps_placeholder)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.round_search),
                        contentDescription = null,
                    )
                },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
                lineLimits = TextFieldLineLimits.SingleLine,
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(apps, key = { it.packageName }) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onAppSelect(app) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AppIcon(
                            packageName = app.packageName,
                            isEnabled = app.enabled,
                            isSuspended = app.isSuspended,
                            size = 40.dp,
                        )

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.appName ?: app.packageName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            ApkVersionText(
                                version = app.versionName,
                                versionCode = apkVersionCode(app.versionCode),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ApkFingerprint(rememberBaseApkSha256(app), label = "SHA-256", copy = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveRecoveryCard(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    supportingText: String? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message, style = MaterialTheme.typography.titleSmall)
            supportingText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onAction) { Text(actionLabel) }
                onDismiss?.let { dismiss ->
                    TextButton(onClick = dismiss) { Text(stringResource(R.string.dismiss)) }
                }
            }
        }
    }
}
