// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.installer

import com.valhalla.thor.domain.model.ShellTransportDied
import com.valhalla.thor.domain.model.ShellCommandTimedOut
import com.valhalla.thor.domain.model.PrivilegeMode
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.valhalla.thor.data.repository.ReviewedInstallerChoices
import com.valhalla.thor.data.repository.baseApkSha256
import com.valhalla.thor.domain.InstallState
import com.valhalla.thor.domain.InstallerEventBus
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.InstalledPackageRecord
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstallGroup
import com.valhalla.thor.domain.model.AnalyzedPackage
import com.valhalla.thor.domain.model.AppMetadata
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.PrivilegeExecutionException
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.PortablePackage
import com.valhalla.thor.domain.model.isVersionDowngrade
import com.valhalla.thor.domain.model.requiresLowTargetSdkBypass
import com.valhalla.thor.domain.model.supportsLowTargetSdkBypass
import com.valhalla.thor.domain.repository.AppAnalyzer
import com.valhalla.thor.domain.repository.supportsReviewedShellOptions
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.RootRefreshController
import com.valhalla.thor.util.UiText
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.supportsInstallTimePermissionGrants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.koin.core.annotation.KoinViewModel
import org.koin.core.annotation.Named

/** A warning is tied to one request, so an old dialog callback cannot approve another APK. */
internal data class LegacyInstallConfirmation(val id: Long, val meta: AppMetadata)

internal suspend fun runInstallerPresentationBoundary(
    eventBus: InstallerEventBus,
    install: suspend () -> Unit,
) {
    try {
        install()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unresolved: InstallSessionUnresolved) {
        eventBus.emit(InstallState.Error(UiText.DynamicString(requireNotNull(unresolved.message))))
    } catch (_: PrivilegeExecutionException) {
        eventBus.emit(
            InstallState.Error(UiText.StringResource(R.string.unknown_error_occurred))
        )
    }
}

internal data class ReviewedInstallReceipt(
    val options: InstallOptions,
    val record: InstalledPackageRecord,
    val mode: InstallMode,
)

internal fun isSameInstallBuild(
    incomingVersionCode: Long?,
    installedVersionCode: Long?,
    incomingInstallSetSha256s: List<String>?,
    installedInstallSetSha256s: List<String>?,
): Boolean {
    if (incomingVersionCode == null || installedVersionCode == null) return false
    if (incomingVersionCode != installedVersionCode) return false
    if (incomingInstallSetSha256s.isNullOrEmpty() || installedInstallSetSha256s.isNullOrEmpty()) return false
    return incomingInstallSetSha256s.sorted() == installedInstallSetSha256s.sorted()
}

internal enum class GroupStatus { READY, INSTALLING, INSTALLED, FAILED, UNCONFIRMED }

internal data class InstallGroupRow(
    val group: InstallGroup,
    val status: GroupStatus = GroupStatus.READY,
    val allowTest: Boolean = false,
    val error: UiText? = null,
) {
    fun eligible(mode: InstallMode): Boolean {
        val meta = group.analysis?.metadata ?: return false
        return status in setOf(GroupStatus.READY, GroupStatus.FAILED) &&
            (!meta.testOnly || (mode.supportsReviewedShellOptions && allowTest))
    }
}

/** The OS can decide an unknown incoming version on a privileged route. */
private class InstallVersion(incoming: Long?, installed: Long?) {
    val downgrade = installed != null && isVersionDowngrade(incoming, installed)
    private val unknownUpdate = installed != null && incoming == null

    fun requestDowngrade(mode: InstallMode) = mode != InstallMode.NORMAL && (downgrade || unknownUpdate)
}

@KoinViewModel
class InstallerViewModel(
    private val repository: InstallerRepository,
    private val analyzer: AppAnalyzer,
    private val eventBus: InstallerEventBus,
    private val packageManager: PackageManager,
    private val privilegeState: PrivilegeStateProvider,
    private val rootRefresh: RootRefreshController,
    private val preferenceRepository: PreferenceRepository,
    @Named("io") private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    val installState = eventBus.events
    private val _kernelPackage = MutableStateFlow<PortablePackage.Kernel?>(null)
    val kernelPackage = _kernelPackage.asStateFlow()
    private val _canPickDocument = MutableStateFlow(false)
    val canPickDocument = _canPickDocument.asStateFlow()
    private var receivedPortableIntent = false
    private val _isInstallCallActive = MutableStateFlow(false)
    val isInstallCallActive: StateFlow<Boolean> = _isInstallCallActive.asStateFlow()

    private val _installMode = MutableStateFlow(InstallMode.NORMAL)
    val installMode: StateFlow<InstallMode> = _installMode.asStateFlow()

    private val _availableModes = MutableStateFlow(listOf(InstallMode.NORMAL))
    val availableModes: StateFlow<List<InstallMode>> = _availableModes.asStateFlow()

    private val _allowTestOnly = MutableStateFlow(false)
    val allowTestOnly = _allowTestOnly.asStateFlow()

    private val _options = MutableStateFlow(InstallOptions())
    val options = _options.asStateFlow()
    private val _installedRecord = MutableStateFlow<ReviewedInstallReceipt?>(null)
    internal val installedRecord = _installedRecord.asStateFlow()

    suspend fun installerSources(target: FreezerUser?) = try {
        repository.installerSources(_installMode.value, target)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun installTargets(): List<FreezerUser> {
        val input = analyzed ?: return emptyList()
        return try {
            repository.installTargets(_installMode.value, input.staged)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setOptions(options: InstallOptions) {
        if (_isInstallCallActive.value || !_installMode.value.supportsReviewedShellOptions) return
        invalidateLegacyConfirmation()
        _options.value = options
    }

    fun setAllowTestOnly(enabled: Boolean) {
        if (_isInstallCallActive.value || analyzed?.metadata?.testOnly != true || !_installMode.value.supportsReviewedShellOptions) return
        invalidateLegacyConfirmation()
        _allowTestOnly.value = enabled
    }

    // The user's answer *for this install* to the GH#445 grant, or null while they have not given
    // one. Null rather than a copy of the setting seeded at construction, so that until the box is
    // touched it tracks Settings live rather than showing whatever the setting happened to say when
    // this screen opened.
    private val _grantAllOverride = MutableStateFlow<Boolean?>(null)

    private val _legacyInstallConfirmation = MutableStateFlow<LegacyInstallConfirmation?>(null)
    internal val legacyInstallConfirmation = _legacyInstallConfirmation.asStateFlow()

    // Display only. The install decision reads the repository directly, never this potentially
    // unsubscribed StateFlow's initial value or an old snapshot from when the sheet opened.
    val allowLegacyApkInstall: StateFlow<Boolean> = preferenceRepository.userPreferences
        .map { it.allowLegacyApkInstall }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private data class InstallRequest(
        val revision: Long,
        val analysis: AnalyzedPackage,
        val uri: Uri,
        val mode: InstallMode,
        val canDowngrade: Boolean,
        val grantAllPermissions: Boolean?,
        val allowTestOnly: Boolean,
        val options: InstallOptions,
    )

    private var selectionRevision = 0L
    private var nextConfirmationId = 0L
    private var pendingLegacyRequest: InstallRequest? = null
    private var batchLegacyAnswer: CompletableDeferred<Boolean>? = null
    private var installationJob: Job? = null

    /**
     * Whether this install will grant every runtime permission the package declares — the state of
     * the installer's own checkbox.
     *
     * Starts at the saved setting and stays with it until the user ticks or unticks the box; from
     * then on their answer wins for this screen and this screen only. Nothing here writes back to
     * [PreferenceRepository], deliberately: a one-off decision about one APK must not silently
     * become the default for every install that follows.
     */
    val grantAllPermissions: StateFlow<Boolean> =
        combine(preferenceRepository.userPreferences, _grantAllOverride) { prefs, override ->
            override ?: prefs.grantAllPermissionsOnInstall
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            // `false` is the right initial value and not merely a placeholder: it is
            // UserPreferences' own default for this flag, so the box cannot flash ticked during
            // the first DataStore read and mislead someone who installs before it lands.
            initialValue = false,
        )

    private val _batch = MutableStateFlow<List<InstallGroupRow>>(emptyList())
    internal val batch = _batch.asStateFlow()

    private fun clearBatch() {
        _batch.value.forEach { analyzer.discard(it.group.analysis) }
        _batch.value = emptyList()
    }

    internal fun allowGroupTest(index: Int, enabled: Boolean) {
        if (_isInstallCallActive.value || !_installMode.value.supportsReviewedShellOptions) return
        _batch.value = _batch.value.mapIndexed { i, row ->
            if (i == index && row.group.analysis?.metadata?.testOnly == true) row.copy(allowTest = enabled) else row
        }
    }

    internal fun installBatch(retry: Boolean) {
        if (_isInstallCallActive.value || installationJob?.isActive == true) return
        val mode = _installMode.value
        if (mode !in _availableModes.value) return
        val targets = _batch.value.indices.filter { i ->
            val row = _batch.value[i]
            row.eligible(mode) && (row.status == GroupStatus.FAILED) == retry
        }
        if (targets.isEmpty()) return
        modeSelectedByUser = true
        val revision = selectionRevision
        _isInstallCallActive.value = true
        installationJob = viewModelScope.launch {
            try {
                for (i in targets) {
                    // A provider can disappear while the previous package waits for Android.
                    // Leave unstarted rows for a fresh review of their route and consent.
                    if (selectionRevision != revision || mode !in _availableModes.value) break
                    val row = _batch.value[i]
                    if (!row.eligible(mode)) continue
                    val apk = requireNotNull(row.group.analysis)
                    fun update(status: GroupStatus, error: UiText? = null) {
                        _batch.value = _batch.value.toMutableList().apply { this[i] = this[i].copy(status = status, error = error) }
                    }
                    try {
                        val meta = apk.metadata
                        val installedCode = installedPackage(meta.packageName)?.let(PackageInfoCompat::getLongVersionCode)
                        val version = InstallVersion(meta.versionCode, installedCode)
                        if (selectionRevision != revision) break
                        if (version.downgrade && mode == InstallMode.NORMAL) {
                            update(GroupStatus.FAILED, UiText.StringResource(R.string.error_downgrade_privilege))
                            continue
                        }
                        val legacy = requiresLegacyOverride(meta, mode)
                        if (legacy && !legacyAllowedBySetting()) {
                            if (selectionRevision != revision) break
                            if (!awaitBatchLegacyConsent(meta)) continue
                        }
                        val options = resolveInstallOptions(mode, InstallOptions())
                        if (selectionRevision != revision) break
                        update(GroupStatus.INSTALLING)
                        var installed = false
                        val error = eventBus.captureInstallError {
                            ReviewedInstallerChoices.duringInstall(packageManager, meta.packageName, options, { installed = true }) { onCommitted ->
                                repository.installPackage(apk.staged, Uri.EMPTY, mode,
                                    canDowngrade = version.requestDowngrade(mode),
                                    bypassLowTargetSdkBlock = legacy,
                                    onInstallSucceeded = onCommitted,
                                    allowTestOnly = row.allowTest && apk.metadata.testOnly,
                                    options = options,
                                )
                            }
                        }
                        if (installed) update(GroupStatus.INSTALLED)
                        else update(GroupStatus.FAILED, error ?: UiText.StringResource(R.string.unknown_error_occurred))
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (unknown: InstallSessionUnresolved) {
                        update(GroupStatus.UNCONFIRMED, UiText.DynamicString(unknown.message.orEmpty()))
                    } catch (error: Exception) {
                        val status = if (error is ShellTransportDied || error is ShellCommandTimedOut) {
                            GroupStatus.UNCONFIRMED
                        } else GroupStatus.FAILED
                        update(status, error.localizedMessage?.let(UiText::DynamicString)
                            ?: UiText.StringResource(R.string.unknown_error_occurred))
                    }
                }
            } finally {
                _isInstallCallActive.value = false
            }
        }
    }

    var currentPackageName: String? = null
        private set

    private var pendingUri: Uri? = null

    // The one copy of the picked file, made by the analyzer and installed as-is. This ViewModel
    // owns its lifetime: the analyzer stages it and never deletes it again, so every way out of
    // this screen — a new pick, or teardown — has to discard it or a full-size copy of the file
    // is stranded in the cache.
    private var analyzed: AnalyzedPackage? = null

    // The in-flight analyze(), so a superseding pick can cancel it. Without this the discard in
    // parsePackage() only reclaims a copy that has already been *handed over* — a parse still
    // running owns a copy this class cannot see, and would assign it to `analyzed` after the
    // discard had already run.
    private var analysisJob: Job? = null

    private var reviewedVersion = InstallVersion(null, null)

    private suspend fun installedPackage(name: String): PackageInfo? = withContext(ioDispatcher) {
        try {
            packageManager.getPackageInfo(name, 0)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    // True once THIS ViewModel has driven a parse/install on the shared @Single bus. Only an
    // owning VM may reset the bus in onCleared(), so tearing down a non-owning installer screen
    // (e.g. one that merely observed the bus) can't clobber a terminal Success / ReadyToInstall
    // that a different, still-alive InstallerViewModel is displaying.
    private var ownsInstall = false
    private var modeSelectionReady = false
    private var modeSelectedByUser = false

    init {
        viewModelScope.launch {
            privilegeState.state.filter { it.isReady }.collect { privileges ->
                if (modeSelectionReady) updateAvailableModes(privileges)
            }
        }
    }

    fun resetState() {
        if (_isInstallCallActive.value) return
        analysisJob?.cancel()
        clearBatch()
        analyzer.discard(analyzed)
        analyzed = null
        pendingUri = null
        _allowTestOnly.value = false
        _options.value = InstallOptions()
        _installedRecord.value = null
        _canPickDocument.value = false
        invalidateLegacyConfirmation()
        _kernelPackage.value?.staged?.file?.delete()
        _kernelPackage.value = null
        viewModelScope.launch { eventBus.emit(InstallState.Idle) }
    }

    override fun onCleared() {
        // The event bus is app-scoped (@Single) and holds replay = 1. Without a reset it would
        // retain the last emitted state past this ViewModel's lifetime — e.g. a ReadyToInstall
        // carrying a decoded Bitmap, or a terminal Success — leaking it for the rest of the
        // process and replaying stale state onto a future installer screen. Only reset when THIS
        // VM owns the flow, so we don't wipe a state another live InstallerViewModel (sharing this
        // @Single bus) is still showing. The viewModelScope is already cancelled here, so use the
        // synchronous reset() rather than resetState().
        // A cancelled installer can still be closing streams or draining a committed session.
        val stagedGroups = _batch.value
        val discardGroups = { stagedGroups.forEach { analyzer.discard(it.group.analysis) } }
        installationJob?.invokeOnCompletion { discardGroups() } ?: discardGroups()
        if (ownsInstall) eventBus.reset()
        // Covers the cancel path this class exists to serve: the user swipes the installer sheet
        // away, the Activity finishes, and nothing else would ever delete the staged copy.
        analyzer.discard(analyzed)
        analyzed = null
        _kernelPackage.value?.staged?.file?.delete()
    }

    fun parsePackage(uri: Uri) {
        if (!_isInstallCallActive.value) parseInput(uri, allowKernel = false)
    }

    /** Rotation keeps this VM; a new process reparses instead of replaying any operation. */
    fun receivePortableIntent(intent: Intent, newIntent: Boolean = false) {
        if ((!newIntent && receivedPortableIntent) || _isInstallCallActive.value || _kernelPackage.value != null) return
        receivedPortableIntent = true
        _canPickDocument.value = false
        receiveSelection(portableInstallerSelection(intent))
    }

    fun receivePickedDocument(uri: Uri?) = receivePickedDocuments(listOfNotNull(uri))

    fun receivePickedDocuments(uris: List<Uri>) {
        if (!_canPickDocument.value || uris.isEmpty() || uris.any { it.scheme != "content" } || _isInstallCallActive.value) return
        receiveSelection(uris.distinct())
    }

    private fun receiveSelection(uris: List<Uri>) {
        uris.singleOrNull()?.let { uri ->
            parseInput(uri, allowKernel = true)
            return
        }
        analysisJob?.cancel()
        analyzer.discard(analyzed)
        analyzed = null
        pendingUri = null
        clearBatch()
        modeSelectionReady = false
        modeSelectedByUser = false
        invalidateLegacyConfirmation()
        _canPickDocument.value = false
        _allowTestOnly.value = false
        _options.value = InstallOptions()
        _installedRecord.value = null
        ownsInstall = true
        analysisJob = viewModelScope.launch {
            if (uris.isEmpty()) {
                eventBus.emit(InstallState.Error(UiText.StringResource(R.string.error_parse_package)))
                return@launch
            }
            eventBus.emit(InstallState.Parsing)
            try {
                _batch.value = analyzer.analyzeSelection(uris).map(::InstallGroupRow)
                modeSelectionReady = true
                updateAvailableModes(privilegeState.state.value)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                eventBus.emit(InstallState.Error(UiText.StringResource(R.string.error_parse_package)))
            }
        }
    }

    private fun parseInput(uri: Uri, allowKernel: Boolean) {
        clearBatch()
        _canPickDocument.value = false
        _kernelPackage.value?.staged?.file?.delete()
        _kernelPackage.value = null
        modeSelectionReady = false
        modeSelectedByUser = false
        pendingUri = uri
        ownsInstall = true
        // A new package is a new question. Without this the box stays ticked from the previous
        // pick, and "grant everything" carries from an APK the user trusted to one they have not
        // looked at yet — this VM outlives a single pick (BackupRestoreHubScreen parses through
        // one instance repeatedly), so that is the ordinary path, not an edge case. Back to null
        // rather than false: the saved setting is what an unanswered install follows.
        _allowTestOnly.value = false
        _options.value = InstallOptions()
        _installedRecord.value = null
        _grantAllOverride.value = null
        invalidateLegacyConfirmation()
        // A second pick replaces the first; the first's copy has no further use. Two things can
        // hold that copy, and both have to be released here.
        //
        // The *finished* parse hands its copy over in `analyzed` — discard reclaims it.
        //
        // The *still-running* parse does not: `analyzed` is assigned only when analyze() returns,
        // so a discard that lands mid-parse finds null and reclaims nothing, and the older parse
        // then completes and overwrites the newer one's `analyzed` — stranding a full-size copy
        // in the cache until the hourly sweep. Cancelling is what releases that one: analyze()
        // deletes its own staged file when it observes cancellation (AppAnalyzerImpl `!isActive`),
        // and a cancelled coroutine never reaches the `analyzed = analysis` assignment below.
        analysisJob?.cancel()
        analyzer.discard(analyzed)
        analyzed = null
        analysisJob = viewModelScope.launch {
            eventBus.emit(InstallState.Parsing)
            val result = if (allowKernel) analyzer.analyzePortable(uri)
                else analyzer.analyze(uri).map { PortablePackage.App(it) }

            result.fold(
                onSuccess = { input ->
                    if (input is PortablePackage.Kernel) {
                        acceptKernel(input)
                        return@fold
                    }
                    val analysis = (input as PortablePackage.App).analysis
                    analyzed = analysis
                    val meta = analysis.metadata
                    currentPackageName = meta.packageName

                    // Reuse the shared startup result. A direct root probe can be busy while
                    // Shizuku or Dhizuku is available, so parsing must not run its own probes.
                    // Slow startup must not prevent the ordinary Android installer from being
                    // offered. The collector still adds privileged modes if readiness arrives later.
                    val privileges = withTimeoutOrNull(10_000) {
                        privilegeState.state.first { it.isReady }
                    }
                    updateAvailableModes(privileges ?: PrivilegeState())
                    modeSelectionReady = true

                    // PackageManager is synchronous binder IPC; keep it off the main thread.
                    val existing = installedPackage(meta.packageName)
                    val installedVersionCode =
                        existing?.let { PackageInfoCompat.getLongVersionCode(it) }

                    val installedPaths = existing?.applicationInfo?.let { app ->
                        listOfNotNull(app.sourceDir) + app.splitSourceDirs?.toList().orEmpty()
                    }.orEmpty()
                    val installedDigests = if (installedPaths.isEmpty()) {
                        emptyList()
                    } else {
                        withContext(ioDispatcher) { installedPaths.map { baseApkSha256(it) } }
                    }
                    val installedDigest = installedDigests.firstOrNull()
                    val completeInstalledDigests = installedDigests.takeIf { digests ->
                        digests.isNotEmpty() && digests.none { it == null }
                    }?.filterNotNull()

                    reviewedVersion = InstallVersion(meta.versionCode, installedVersionCode)
                    val isReinstall = existing != null && isSameInstallBuild(
                        incomingVersionCode = meta.versionCode,
                        installedVersionCode = installedVersionCode,
                        incomingInstallSetSha256s = meta.installSetSha256s,
                        installedInstallSetSha256s = completeInstalledDigests,
                    )

                    eventBus.emit(
                        InstallState.ReadyToInstall(
                            meta = meta,
                            isUpdate = existing != null,
                            isDowngrade = reviewedVersion.downgrade,
                            isReinstall = isReinstall,
                            oldVersion = existing?.versionName,
                            oldVersionCode = installedVersionCode,
                            oldBaseApkSha256 = installedDigest,
                        )
                    )
                },
                onFailure = {
                    // Let staging try direct/privileged access first. A picker grant can recover
                    // an unreadable file without a separate permission probe before the copy.
                    _canPickDocument.value = allowKernel && uri.scheme == "file"
                    eventBus.emit(InstallState.Error(UiText.StringResource(R.string.error_parse_package)))
                }
            )
        }
    }

    private suspend fun acceptKernel(input: PortablePackage.Kernel) {
        try {
            // Root eligibility is shared by Home and external VIEW/SEND. A remembered privilege
            // or another provider cannot open Bolt; its controller rechecks before importing too.
            val refreshed = rootRefresh.refreshAndAwait()
            if (refreshed.canAdmitRoot && rootRefresh.state.value.canAdmitRoot) {
                _kernelPackage.value = input
            } else {
                eventBus.emit(InstallState.Error(UiText.StringResource(R.string.kernel_root_required)))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            eventBus.emit(InstallState.Error(UiText.StringResource(R.string.kernel_root_required)))
        } finally {
            // The analyzer has handed ownership over. Rejection or cancellation while checking
            // root must reclaim this copy even though it never reached the Bolt UI.
            if (_kernelPackage.value !== input) input.staged.file.delete()
        }
    }

    private fun updateAvailableModes(privileges: PrivilegeState) {
        val modes = mutableListOf(InstallMode.NORMAL)
        if (privileges.root) modes.add(InstallMode.ROOT)
        if (privileges.shizuku) modes.add(InstallMode.SHIZUKU)
        if (privileges.dhizuku) modes.add(InstallMode.DHIZUKU)
        if (privileges.wanda) modes.add(InstallMode.WANDA)

        _availableModes.value = modes
        // Keep an explicit choice while it remains usable. EXTERNAL is the separate hand-off
        // action and does not require any of Thor's privilege providers.
        val current = _installMode.value
        val selected = if (modeSelectedByUser && (current in modes || current == InstallMode.EXTERNAL)) {
            current
        } else {
            modeSelectedByUser = false
            when {
                privileges.active == PrivilegeMode.WANDA && privileges.wanda -> InstallMode.WANDA
                modes.contains(InstallMode.DHIZUKU) -> InstallMode.DHIZUKU
                modes.contains(InstallMode.SHIZUKU) -> InstallMode.SHIZUKU
                modes.contains(InstallMode.ROOT) -> InstallMode.ROOT
                else -> InstallMode.NORMAL
            }
        }
        if (selected != current) {
            _allowTestOnly.value = false
            _options.value = InstallOptions()
            _batch.value = _batch.value.map { it.copy(allowTest = false) }
            invalidateLegacyConfirmation()
        }
        _installMode.value = selected
    }

    fun setInstallMode(mode: InstallMode) {
        if (_isInstallCallActive.value) return
        modeSelectedByUser = true
        if (mode != _installMode.value) {
            _allowTestOnly.value = false
            _options.value = InstallOptions()
            _batch.value = _batch.value.map { it.copy(allowTest = false) }
            invalidateLegacyConfirmation()
        }
        _installMode.value = mode
    }

    private fun invalidateLegacyConfirmation() {
        selectionRevision++
        pendingLegacyRequest = null
        _legacyInstallConfirmation.value = null
        batchLegacyAnswer?.complete(false)
    }

    fun dismissLegacyInstallConfirmation(confirmationId: Long) {
        if (_legacyInstallConfirmation.value?.id != confirmationId) return
        pendingLegacyRequest = null
        _legacyInstallConfirmation.value = null
        batchLegacyAnswer?.complete(false)
    }

    /** Consumes this warning once, without ever changing the saved preference. */
    fun confirmLegacyInstallation(confirmationId: Long) {
        if (_legacyInstallConfirmation.value?.id != confirmationId) return
        batchLegacyAnswer?.let { answer ->
            answer.complete(true)
            return
        }
        val request = pendingLegacyRequest ?: return
        dismissLegacyInstallConfirmation(confirmationId)
        if (!requestIsCurrent(request)) return
        installationJob = viewModelScope.launch {
            if (requestIsCurrent(request)) install(request, bypassLowTargetSdkBlock = true)
        }
    }

    private fun requestIsCurrent(request: InstallRequest): Boolean =
        request.revision == selectionRevision && request.analysis === analyzed &&
            request.uri == pendingUri && request.mode == _installMode.value

    private suspend fun resolveInstallOptions(mode: InstallMode, options: InstallOptions): InstallOptions {
        if (options.installer != null || !mode.supportsReviewedShellOptions) return options
        val pkg = preferenceRepository.userPreferences.first().preferredInstallerPackage ?: return options
        return options.copy(installer = InstallerSource(pkg, pkg))
    }

    private suspend fun install(request: InstallRequest, bypassLowTargetSdkBlock: Boolean) {
        _isInstallCallActive.value = true
        try {
            runInstallerPresentationBoundary(eventBus) {
                val options = resolveInstallOptions(request.mode, request.options)
                if (!requestIsCurrent(request)) return@runInstallerPresentationBoundary
                var committed = false
                ReviewedInstallerChoices.duringInstall(packageManager, request.analysis.metadata.packageName, options, { committed = true }) { onCommitted ->
                    repository.installPackage(
                        request.analysis.staged, request.uri, request.mode,
                        request.canDowngrade, request.grantAllPermissions,
                        bypassLowTargetSdkBlock = bypassLowTargetSdkBlock,
                        allowTestOnly = request.allowTestOnly,
                        options = options,
                        onInstallSucceeded = onCommitted,
                    )
                }
                if (committed) {
                    val meta = request.analysis.metadata
                    val record = try {
                        repository.installedRecord(request.mode, options.target, meta.packageName)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    if (record != null && (meta.versionCode == null || record.versionCode == meta.versionCode)) {
                        _installedRecord.value = ReviewedInstallReceipt(options, record, request.mode)
                    } else if (options.customized) {
                        eventBus.emit(InstallState.Error(UiText.StringResource(R.string.install_readback_failed)))
                    }
                }
            }
        } finally {
            // APK installation may emit Success before archive game data has been placed.
            _isInstallCallActive.value = false
        }
    }

    /**
     * Records the user's answer for this install only. Does not touch the saved setting.
     */
    fun setGrantAllPermissions(enabled: Boolean) {
        if (enabled != _grantAllOverride.value) invalidateLegacyConfirmation()
        _grantAllOverride.value = enabled
    }

    private fun requiresLegacyOverride(meta: AppMetadata, mode: InstallMode): Boolean =
        supportsLowTargetSdkBypass(mode, Build.VERSION.SDK_INT) &&
            requiresLowTargetSdkBypass(meta.targetSdk, Build.VERSION.SDK_INT)

    private suspend fun legacyAllowedBySetting(): Boolean = try {
        withContext(ioDispatcher) { preferenceRepository.shouldAllowLegacyApkInstall() }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        false
    }

    private suspend fun awaitBatchLegacyConsent(meta: AppMetadata): Boolean {
        val answer = CompletableDeferred<Boolean>()
        batchLegacyAnswer = answer
        _legacyInstallConfirmation.value = LegacyInstallConfirmation(++nextConfirmationId, meta)
        return try {
            answer.await()
        } finally {
            batchLegacyAnswer = null
            _legacyInstallConfirmation.value = null
        }
    }

    fun startInstallation() {
        // Repeated taps must not queue installs while the preference read or an install is active.
        if (installationJob?.isActive == true || pendingLegacyRequest != null) return
        val uri = pendingUri ?: return
        // No staged copy means no analysis succeeded, and installing would mean reading the URI
        // a second time — the very thing the staging exists to prevent. There is nothing to
        // install here: the sheet only offers Install from ReadyToInstall.
        val analysis = analyzed ?: return
        ownsInstall = true
        val mode = _installMode.value

        if (reviewedVersion.downgrade && mode == InstallMode.NORMAL) {
            viewModelScope.launch {
                eventBus.emit(InstallState.Error(UiText.StringResource(R.string.error_downgrade_privilege)))
            }
            return
        }

        // The downgrade *permission* is deliberately wider than the downgrade *verdict*. It ends up
        // as `pm install -d` / setRequestDowngrade(true), which is permissive-only — a no-op when
        // the install turns out not to be a downgrade — so it is also the right flag when we could
        // not read a version code at all: withholding it would let the OS reject the install with
        // an opaque INSTALL_FAILED_VERSION_DOWNGRADE the user cannot override. Widened only on a
        // privileged path; in NORMAL mode the flag needs a privilege we do not have, so it would
        // buy nothing and merely put a reflective setRequestDowngrade call on the unprivileged
        // happy path for the first time.
        val allowDowngrade = reviewedVersion.requestDowngrade(mode)

        // The override, not `grantAllPermissions.value`. They agree whenever the user has touched
        // the box, and where they differ the override is the safe one: [grantAllPermissions] is a
        // WhileSubscribed StateFlow, so with no collector it holds its `false` initial value, and
        // sending that would turn "the user never answered" into "the user said no" and override a
        // setting that said yes. Passing null hands that resolution to the repository, which reads
        // the setting itself.
        val grantAll = if (supportsInstallTimePermissionGrants(mode)) {
            _grantAllOverride.value
        } else {
            false
        }
        // Tapping Install accepts the displayed mode, even when it was selected automatically.
        // A newly available provider must not supersede its preference read or confirmation.
        modeSelectedByUser = true
        val allowTest = analysis.metadata.testOnly && mode.supportsReviewedShellOptions && _allowTestOnly.value
        if (analysis.metadata.testOnly && !allowTest && mode != InstallMode.EXTERNAL) return
        val options = _options.value
        val request = InstallRequest(selectionRevision, analysis, uri, mode,
            allowDowngrade && options.target == null, grantAll, allowTest, options)
        val legacyInstall = requiresLegacyOverride(analysis.metadata, mode)

        installationJob = viewModelScope.launch {
            val automaticallyAllowed = legacyInstall && legacyAllowedBySetting()
            // The read may suspend while a new APK, mode, permission answer or dismissal supersedes
            // this request. Never publish an old warning or install the old staged copy afterwards.
            if (!requestIsCurrent(request)) return@launch
            if (legacyInstall && !automaticallyAllowed) {
                pendingLegacyRequest = request
                _legacyInstallConfirmation.value = LegacyInstallConfirmation(
                    ++nextConfirmationId, analysis.metadata,
                )
            } else {
                install(request, bypassLowTargetSdkBlock = legacyInstall)
            }
        }
    }
}
