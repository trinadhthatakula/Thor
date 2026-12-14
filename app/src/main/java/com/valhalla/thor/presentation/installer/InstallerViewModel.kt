// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.installer

import com.valhalla.thor.domain.model.PrivilegeMode
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.valhalla.thor.data.repository.baseApkSha256
import com.valhalla.thor.domain.InstallState
import com.valhalla.thor.domain.InstallerEventBus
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
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.RootRefreshController
import com.valhalla.thor.util.UiText
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.supportsInstallTimePermissionGrants
import kotlinx.coroutines.CancellationException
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
    )

    private var selectionRevision = 0L
    private var nextConfirmationId = 0L
    private var pendingLegacyRequest: InstallRequest? = null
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

    private var isUpdateOperation: Boolean = false
    private var isDowngrade: Boolean = false

    // True when there IS something installed but we could not read a version code out of the
    // picked file, so we can neither prove nor rule out a downgrade. Distinct from isDowngrade:
    // that one is a verdict (it drives the warning and the NORMAL-mode veto) and must only be
    // true when we can prove one. This one only ever widens the install *permission* — see
    // startInstallation().
    private var versionCodeUnknown: Boolean = false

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
        if (ownsInstall) eventBus.reset()
        // Covers the cancel path this class exists to serve: the user swipes the installer sheet
        // away, the Activity finishes, and nothing else would ever delete the staged copy.
        analyzer.discard(analyzed)
        analyzed = null
        _kernelPackage.value?.staged?.file?.delete()
    }

    fun parsePackage(uri: Uri) {
        parseInput(uri, allowKernel = false)
    }

    /** Rotation keeps this VM; a new process reparses instead of replaying any operation. */
    fun receivePortableIntent(intent: Intent, newIntent: Boolean = false) {
        if ((!newIntent && receivedPortableIntent) || _isInstallCallActive.value || _kernelPackage.value != null) return
        receivedPortableIntent = true
        _canPickDocument.value = false
        val uri = portableInstallerUri(intent)
        if (uri == null) {
            viewModelScope.launch { eventBus.emit(InstallState.Error(UiText.StringResource(R.string.error_parse_package))) }
        } else parseInput(uri, allowKernel = true)
    }

    /** Retry through the picker grant only after a failed local-file analysis; cancel keeps the error. */
    fun receivePickedDocument(uri: Uri?) {
        if (!_canPickDocument.value || uri?.scheme != "content" || _isInstallCallActive.value) return
        parseInput(uri, allowKernel = true)
    }

    private fun parseInput(uri: Uri, allowKernel: Boolean) {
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
                    val existing = withContext(ioDispatcher) {
                        runCatching {
                            packageManager.getPackageInfo(meta.packageName, 0)
                        }.getOrNull()
                    }

                    val installedVersionCode =
                        existing?.let { PackageInfoCompat.getLongVersionCode(it) }

                    val installedDigest = existing?.applicationInfo?.sourceDir?.let { path ->
                        withContext(ioDispatcher) { baseApkSha256(path) }
                    }

                    isUpdateOperation = existing != null
                    // isVersionDowngrade itself gates on a KNOWN version code: the analyzer yields
                    // null when it could not read one out of the file, and any number we
                    // substituted would lose against every installed app.
                    isDowngrade = installedVersionCode != null &&
                        isVersionDowngrade(meta.versionCode, installedVersionCode)
                    versionCodeUnknown = installedVersionCode != null && meta.versionCode == null

                    eventBus.emit(
                        InstallState.ReadyToInstall(
                            meta = meta,
                            isUpdate = isUpdateOperation,
                            isDowngrade = isDowngrade,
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
        if (selected != current) invalidateLegacyConfirmation()
        _installMode.value = selected
    }

    fun setInstallMode(mode: InstallMode) {
        modeSelectedByUser = true
        if (mode != _installMode.value) invalidateLegacyConfirmation()
        _installMode.value = mode
    }

    private fun invalidateLegacyConfirmation() {
        selectionRevision++
        pendingLegacyRequest = null
        _legacyInstallConfirmation.value = null
    }

    fun dismissLegacyInstallConfirmation(confirmationId: Long) {
        if (_legacyInstallConfirmation.value?.id != confirmationId) return
        pendingLegacyRequest = null
        _legacyInstallConfirmation.value = null
    }

    /** Consumes this warning once, without ever changing the saved preference. */
    fun confirmLegacyInstallation(confirmationId: Long) {
        if (_legacyInstallConfirmation.value?.id != confirmationId) return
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

    private suspend fun install(request: InstallRequest, bypassLowTargetSdkBlock: Boolean) {
        _isInstallCallActive.value = true
        try {
            runInstallerPresentationBoundary(eventBus) {
                repository.installPackage(
                    request.analysis.staged, request.uri, request.mode,
                    request.canDowngrade, request.grantAllPermissions,
                    bypassLowTargetSdkBlock = bypassLowTargetSdkBlock,
                )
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

        if (isDowngrade && mode == InstallMode.NORMAL) {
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
        val allowDowngrade = isDowngrade || (versionCodeUnknown && mode != InstallMode.NORMAL)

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
        val request = InstallRequest(selectionRevision, analysis, uri, mode, allowDowngrade, grantAll)
        val legacyInstall = supportsLowTargetSdkBypass(mode, Build.VERSION.SDK_INT) &&
            requiresLowTargetSdkBypass(analysis.metadata.targetSdk, Build.VERSION.SDK_INT)

        installationJob = viewModelScope.launch {
            val automaticallyAllowed = if (legacyInstall) {
                try {
                    withContext(ioDispatcher) { preferenceRepository.shouldAllowLegacyApkInstall() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unreadable setting is not standing consent. The ordinary warning remains
                    // available even if a repository implementation fails outside its read guard.
                    false
                }
            } else false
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
