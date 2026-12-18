// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.backup

import com.valhalla.thor.data.backup.AppArchiveCipher
import com.valhalla.thor.data.gateway.root.TestRootAdmission
import com.valhalla.thor.data.backup.DataArchiveCapabilityCache
import com.valhalla.thor.data.backup.PassphraseVault
import com.valhalla.thor.data.backup.PassphraseVaultStore
import com.valhalla.thor.data.backup.VaultKeyProvider
import com.valhalla.thor.data.backup.job.JobRegistry
import com.valhalla.thor.data.backup.MANIFEST_AUTH_ALGORITHM
import com.valhalla.thor.data.backup.MANIFEST_MAC_BYTES
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.ArchiveAuthentication
import com.valhalla.thor.domain.model.ArchiveBackupRequest
import com.valhalla.thor.domain.model.ArchiveBundleInfo
import com.valhalla.thor.domain.model.ArchiveCompression
import com.valhalla.thor.domain.model.ArchiveHeader
import com.valhalla.thor.domain.model.ArchiveKdf
import com.valhalla.thor.domain.model.ArchiveMember
import com.valhalla.thor.domain.model.ArchiveRestoreRefusal
import com.valhalla.thor.domain.model.ArchiveRestoreRequest
import com.valhalla.thor.domain.model.ArchiveRestoreWarning
import com.valhalla.thor.domain.model.ClassEntries
import com.valhalla.thor.domain.model.DataClass
import com.valhalla.thor.domain.model.DataClassSize
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.THORBAK_BUNDLE_ENTRY
import com.valhalla.thor.domain.model.THORBAK_HEADER_ENTRY
import com.valhalla.thor.domain.model.TarOutcome
import com.valhalla.thor.domain.model.ThorJobKind
import com.valhalla.thor.domain.model.ThorJobProgress
import com.valhalla.thor.domain.model.ThorJobStage
import com.valhalla.thor.domain.repository.AppDataArchiveGateway
import com.valhalla.thor.domain.repository.AppDataProbe
import com.valhalla.thor.domain.repository.ArchiveBreadcrumb
import com.valhalla.thor.domain.repository.ArchiveBreadcrumbStore
import com.valhalla.thor.domain.repository.ArchiveJobLauncher
import com.valhalla.thor.domain.repository.ArchiveOpenOutcome
import com.valhalla.thor.domain.repository.ArchiveSource
import com.valhalla.thor.domain.repository.ArchiveFingerprintReader
import com.valhalla.thor.domain.repository.ArchiveSourceFactory
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.ThorJobStatus
import com.valhalla.thor.domain.usecase.OpenArchiveUseCase
import com.valhalla.thor.domain.usecase.ReadInstalledAppFactsUseCase
import com.valhalla.thor.presentation.FakeAppRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArchiveRestoreViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val cipher = AppArchiveCipher()
    private val salt = ByteArray(16) { it.toByte() }
    private val passphrase = "correct horse"

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    // --- the archive under test ------------------------------------------------------------------

    /**
     * `iterations = 1000`, not [com.valhalla.thor.data.backup.KDF_ITERATIONS].
     *
     * `authenticate` derives with whatever the header declares, so a low count keeps this suite fast — at
     * 210 000 rounds the derivations in these tests would add several seconds. The production floor is
     * Task 4's concern; what this file tests is which *answer* a derivation produces.
     */
    private fun header(
        packageName: String = "com.example.game",
        versionCode: Long = 100L,
        signer: String = SIGNER,
        classes: List<DataClass> = listOf(DataClass.CE, DataClass.DE),
        bundle: ArchiveBundleInfo? = ArchiveBundleInfo(
            bytes = BUNDLE_BYTES.size.toLong(),
            sha256 = BUNDLE_SHA256,
            obbCapture = "present",
            obbCount = 2,
        ),
        schemaVersion: Int = 2,
    ): ArchiveHeader {
        val key = cipher.deriveKey(passphrase.toCharArray(), salt, 1000)
        val authenticatedBundle = bundle?.copy(
            bytes = BUNDLE_BYTES.size.toLong(),
            sha256 = BUNDLE_SHA256,
        )
        val unsigned = ArchiveHeader(
            schemaVersion = 2,
            createdAt = 1_700_000_000_000L,
            thorVersionCode = 1950,
            packageName = packageName,
            versionCode = versionCode,
            versionName = "1.0",
            userId = 0,
            signerSha256 = signer,
            appBundle = authenticatedBundle,
            kdf = ArchiveKdf(iterations = 1000, salt = Base64.getEncoder().encodeToString(salt)),
            verifier = Base64.getEncoder().encodeToString(cipher.verifier(key)),
            authentication = ArchiveAuthentication(
                algorithm = MANIFEST_AUTH_ALGORITHM,
                mac = Base64.getEncoder().encodeToString(ByteArray(MANIFEST_MAC_BYTES)),
            ),
            members = classes.map {
                ArchiveMember(
                    dataClass = it.id,
                    fileName = "${it.id}.tar.gz.enc",
                    nonce = Base64.getEncoder().encodeToString(ByteArray(8)),
                    plainBytes = 2_048L,
                    cipherBytes = 2_068L,
                    chunkCount = 1,
                    compression = ArchiveCompression.GZIP.id,
                )
            },
        )
        return unsigned.copy(
            schemaVersion = schemaVersion,
            authentication = unsigned.authentication!!.copy(
                mac = Base64.getEncoder().encodeToString(cipher.manifestMac(key, unsigned)),
            )
        )
    }

    private companion object {
        val BUNDLE_BYTES = byteArrayOf(1, 2, 3, 4)
        val BUNDLE_SHA256: String = MessageDigest.getInstance("SHA-256").digest(BUNDLE_BYTES)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        const val SIGNER = "abababababababababababababababababababababababababababababababab"
        const val OTHER_SIGNER = "cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd"
        const val URI = "content://com.example.docs/document/1"
    }

    // --- doubles -------------------------------------------------------------------------------

    private class FakeSource(
        private val headerJson: String?,
        override val displayName: String = "com.example.game-100.thorbak",
        private val bundleBytes: ByteArray? = BUNDLE_BYTES,
    ) : ArchiveSource {
        var closed = false
        override fun entryNames(): List<String> = buildList {
            if (headerJson != null) add(THORBAK_HEADER_ENTRY)
            if (bundleBytes != null) add(THORBAK_BUNDLE_ENTRY)
        }
        override fun openEntry(name: String): InputStream? = when (name) {
            THORBAK_HEADER_ENTRY -> headerJson?.encodeToByteArray()?.let(::ByteArrayInputStream)
            THORBAK_BUNDLE_ENTRY -> bundleBytes?.let(::ByteArrayInputStream)
            else -> null
        }

        override fun close() {
            closed = true
        }
    }

    /**
     * @param source null for a URI that produced no container; [failure] then says which of the two
     *   failures that was. Defaulted to [ArchiveOpenOutcome.Unreadable] so the tests that only care
     *   that *something* failed keep reading as they did.
     */
    private class FakeSources(
        val source: FakeSource?,
        private val failure: ArchiveOpenOutcome = ArchiveOpenOutcome.Unreadable,
    ) : ArchiveSourceFactory {
        override suspend fun open(uriString: String): ArchiveOpenOutcome =
            source?.let { ArchiveOpenOutcome.Opened(it) } ?: failure
    }

    /**
     * Two files behind two URIs, recording every open in order.
     *
     * [FakeSources] cannot express either half of what the second file test needs: it ignores the URI
     * it is handed, so a view model that re-reads the *wrong* file and one that reads the right one
     * look identical through it, and it counts nothing, so "opened once" is unobservable.
     *
     * @param failure what a URI with no entry in [byUri] produced. Defaulted to the transient failure
     *   because that is what "this URI is not one of the two" means for the file tests; the re-pick
     *   tests set it, because which of the two failures happened is the whole of what they are about.
     */
    /**
     * Unreadable once, then openable — the transient failure `FILE_UNREADABLE` exists to name.
     *
     * [FakeSources] cannot express it: both of its answers are fixed at construction, so a view model
     * that looks at a file again after a failed open and one that refuses to look at it ever again are
     * indistinguishable through it.
     */
    private class FlakySources(private val source: FakeSource) : ArchiveSourceFactory {
        var opens = 0
            private set

        override suspend fun open(uriString: String): ArchiveOpenOutcome {
            opens++
            return if (opens == 1) {
                ArchiveOpenOutcome.Unreadable
            } else {
                ArchiveOpenOutcome.Opened(source)
            }
        }
    }

    private class CountingSources(
        private val byUri: Map<String, FakeSource>,
        private val failure: ArchiveOpenOutcome = ArchiveOpenOutcome.Unreadable,
    ) : ArchiveSourceFactory {
        val opens = mutableListOf<String>()
        override suspend fun open(uriString: String): ArchiveOpenOutcome {
            opens += uriString
            return byUri[uriString]?.let { ArchiveOpenOutcome.Opened(it) } ?: failure
        }
    }

    /**
     * Like [CountingSources], but the file named in [delays] takes that long to hand back.
     *
     * Needed because [CountingSources] answers instantly, so two reads always finish in launch order
     * and the desync `open` guards against cannot happen through it. The bug is specifically a read
     * that *started* earlier finishing *later*: a big archive picked first, a small one picked while
     * it loads. Only a source that suspends can put the two in that order.
     */
    private class DelayedSources(
        private val byUri: Map<String, FakeSource>,
        private val delays: Map<String, Long> = emptyMap(),
    ) : ArchiveSourceFactory {
        val opens = mutableListOf<String>()
        override suspend fun open(uriString: String): ArchiveOpenOutcome {
            opens += uriString
            delays[uriString]?.let { delay(it) }
            return byUri[uriString]?.let { ArchiveOpenOutcome.Opened(it) }
                ?: ArchiveOpenOutcome.Unreadable
        }
    }

    /**
     * A source whose read for [throwFor] blocks in a way cancellation cannot interrupt, then throws.
     *
     * This models the one late write the cancel in `open` cannot stop, and it is not a contrivance:
     * the real factory copies through a `ContentResolver`, and a blocking read already inside its
     * `withContext` block finishes before it notices the job is gone. When that block fails for a
     * *real* reason the original exception wins over the cancellation, so `onFailure` runs — for an
     * archive the user has already replaced.
     *
     * `NonCancellable` is what makes it deterministic on the JVM. Every ordinary suspension point
     * throws `CancellationException` on resume, which would mean the throw below is never reached and
     * the test would pass against the bug it is here to catch.
     */
    private class LateFailingSources(
        private val byUri: Map<String, FakeSource>,
        private val throwFor: String,
        private val delayMillis: Long = 1_000L,
    ) : ArchiveSourceFactory {
        val opens = mutableListOf<String>()
        override suspend fun open(uriString: String): ArchiveOpenOutcome {
            opens += uriString
            if (uriString == throwFor) {
                withContext(NonCancellable) { delay(delayMillis) }
                throw IOException("the provider went away mid-read")
            }
            return byUri[uriString]?.let { ArchiveOpenOutcome.Opened(it) }
                ?: ArchiveOpenOutcome.Unreadable
        }
    }

    private class FakeProbe(
        val capable: Boolean = true,
        val privateCapable: Boolean = capable,
    ) : AppDataProbe {
        var probes = 0
        var privateProbes = 0

        override suspend fun probePrivateDataCapability(): Boolean {
            privateProbes++
            return privateCapable
        }

        override suspend fun probeDataArchiveCapability(): Boolean {
            probes++
            return capable
        }

        override suspend fun measureDataClass(
            packageName: String,
            dataClass: DataClass,
        ): DataClassSize = DataClassSize.Undetermined
    }

    private class FakePrivilege(initial: PrivilegeState) : PrivilegeStateProvider {
        override val state: StateFlow<PrivilegeState> = MutableStateFlow(initial)
    }

    /** A rooted, resolved state: `hasAnyPrivilege` is true, so the cache calls through to the probe. */
    private fun rooted() = PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true)

    /** Nothing granted: `hasAnyPrivilege` is false, so the cache refuses without probing at all. */
    private fun noPrivilege() = PrivilegeState(isReady = true)

    /**
     * Only [signerSha256] is exercised here; the rest are inert.
     *
     * A third hand-written copy of this fake (Tasks 9 and 14 have the others). Task 18 carries a
     * follow-up row to hoist one shared double — deliberately not done mid-plan, because it would
     * reopen two already-green test files.
     */
    private class FakeArchiveGateway(
        private val signer: String?,
        private val signersByPackage: Map<String, String?> = emptyMap(),
        private val slowSignerFor: String? = null,
        private val slowSignerMillis: Long = 1_000L,
    ) : AppDataArchiveGateway {
        var signerCalls = 0
            private set

        override suspend fun thorUserId(): Int = 0
        override suspend fun externalStorageDir(): String = "/storage/emulated/0"
        override suspend fun stagingFile(name: String): File = File("/tmp/$name")
        override suspend fun privateStagingFile(name: String): File = File("/tmp/private-$name")
        override suspend fun forceStop(packageName: String) = Unit
        override suspend fun listClass(packageName: String, dataClass: DataClass) =
            ClassEntries(kept = emptyList(), skipped = emptyList(), rootAbsent = true)

        override suspend fun tarClass(
            packageName: String,
            dataClass: DataClass,
            entries: List<String>,
            out: File,
            compress: Boolean,
        ): TarOutcome = TarOutcome.Failed("not used in this test")

        override suspend fun extractInto(
            packageName: String,
            dataClass: DataClass,
            tar: File,
            compressed: Boolean,
        ): Boolean = false

        override suspend fun swapStaged(packageName: String, dataClass: DataClass): Boolean = false

        override suspend fun chownClass(
            packageName: String,
            dataClass: DataClass,
            uid: Int,
        ): Boolean = false

        override suspend fun relabelClass(packageName: String, dataClass: DataClass): Boolean = false

        override suspend fun appUid(packageName: String): Int? = null

        /**
         * `getOrElse`, not `?:` — an entry mapped explicitly to `null` means "this package is
         * unsigned", which `?:` would swallow back into the default.
         *
         * [slowSignerFor] parks the lookup under [NonCancellable] so it survives the cancellation
         * of the open it belongs to. An ordinary `delay` would throw on resume and the caller would
         * never reach the line under test.
         */
        override suspend fun signerSha256(packageName: String): String? {
            signerCalls++
            if (packageName == slowSignerFor) {
                withContext(NonCancellable) { delay(slowSignerMillis) }
            }
            return signersByPackage.getOrElse(packageName) { signer }
        }
    }

    private class FakeVaultStore(initial: String? = null) : PassphraseVaultStore {
        private val state = MutableStateFlow(initial)
        override val isSet: Flow<Boolean> = state.map { it != null }
        override suspend fun read(): String? = state.value
        override suspend fun write(value: String?) {
            state.value = value
        }
    }

    /**
     * `copyOf()`, not the argument itself — the copy is load-bearing.
     *
     * `PassphraseVault.remember` zeroes the plaintext array in a `finally` **before** it writes the
     * store. A provider that hands the same array back as its "wrapped" blob therefore stores a run of
     * NUL bytes, and every recall returns a passphrase of NULs that opens nothing. The real
     * Keystore-backed provider returns fresh ciphertext, so only a double that aliases has the
     * problem.
     */
    private class PlainKeyProvider : VaultKeyProvider {
        override fun wrap(plaintext: ByteArray): ByteArray = plaintext.copyOf()
        override fun unwrap(blob: ByteArray): ByteArray = blob.copyOf()
    }

    /**
     * [enqueues] false is a launcher that accepts the request and returns no id — what
     * `ThorJobLauncher` does when key derivation or `enqueue()` itself throws.
     */
    private class FakeLauncher(
        val jobId: UUID = UUID.fromString("00000000-0000-0000-0000-0000deadbeef"),
        val statuses: MutableStateFlow<ThorJobStatus> = MutableStateFlow(ThorJobStatus.Running),
        val running: MutableStateFlow<UUID?> = MutableStateFlow(null),
        val enqueues: Boolean = true,
    ) : ArchiveJobLauncher {
        var started: ArchiveRestoreRequest? = null
        var startedSalt: ByteArray? = null

        /**
         * Recorded rather than ignored because the default is wrong and silent: `deriveKey` falls back
         * to *this build's* `KDF_ITERATIONS`, so a launcher call that omits the archive's own count
         * derives a different key from a correct passphrase and the job reports a damaged archive.
         * `-1` is "never called", which no real count can be confused with.
         */
        var startedIterations: Int = -1

        override suspend fun startBackup(request: ArchiveBackupRequest, passphrase: CharArray): UUID? = null

        override suspend fun startRestore(
            request: ArchiveRestoreRequest,
            passphrase: CharArray,
            salt: ByteArray,
            iterations: Int,
        ): UUID? {
            started = request
            startedSalt = salt
            startedIterations = iterations
            return if (enqueues) jobId else null
        }

        override fun status(jobId: UUID): Flow<ThorJobStatus> = statuses
        override fun runningJobFor(kind: ThorJobKind, target: String): Flow<UUID?> = running
    }

    /**
     * [writeSucceeds] false is the §8.5 store that could not write — the case
     * `RestoreAppArchiveUseCase` turns into a warning rather than a failure.
     */
    private class FakeBreadcrumbs(
        var current: ArchiveBreadcrumb? = null,
        private val writeSucceeds: Boolean = true,
    ) : ArchiveBreadcrumbStore {
        var cleared = false
        override suspend fun write(
            packageName: String,
            appLabel: String,
            includesPrivateData: Boolean,
        ): Boolean {
            if (!writeSucceeds) return false
            current = ArchiveBreadcrumb(packageName, appLabel, startedAt = 1L, includesPrivateData)
            return true
        }

        override suspend fun read(): ArchiveBreadcrumb? = current

        // Re-reads on collection rather than replaying a captured value. Nothing here collects it —
        // the view model takes the one-shot `read()` in `init` on purpose, so that a restore's own
        // breadcrumb does not appear on the screen that is writing it — but a fake that would go
        // stale is a fake that would make the next test lie.
        override fun observe(): Flow<ArchiveBreadcrumb?> = flow { emit(read()) }

        override suspend fun clear() {
            cleared = true
            current = null
        }
    }

    private fun viewModel(
        head: ArchiveHeader? = header(),
        installedApps: List<AppInfo> = listOf(
            AppInfo(packageName = "com.example.game", appName = "Game", versionCode = 100L)
        ),
        signer: String? = SIGNER,
        probe: AppDataProbe = FakeProbe(),
        privilegeState: PrivilegeState = rooted(),
        launcher: ArchiveJobLauncher = FakeLauncher(),
        vaultStore: PassphraseVaultStore = FakeVaultStore(
            Base64.getEncoder().encodeToString(passphrase.encodeToByteArray())
        ),
        breadcrumbs: ArchiveBreadcrumbStore = FakeBreadcrumbs(),
        registry: JobRegistry = JobRegistry(),
        sources: ArchiveSourceFactory = FakeSources(FakeSource(head?.encode())),
        gateway: AppDataArchiveGateway = FakeArchiveGateway(signer),
    ) = ArchiveRestoreViewModel(
        sources = sources,
        openArchive = OpenArchiveUseCase(cipher, dispatcher),
        fingerprints = ArchiveFingerprintReader { _, _ -> null },
        // A real [DataArchiveCapabilityCache] over fake parts, as `AppBackupViewModelTest` and
        // `MeasureAppDataUseCaseTest` both build it. This screen used to call
        // `probeDataArchiveCapability()` directly, which skipped the cache's `hasAnyPrivilege`
        // short-circuit — on a Magisk device with root installed but not granted, that reaches
        // `isRootGranted()` and can raise an `su` prompt the user never asked for. Constructing the
        // real cache here means a regression to the direct call fails
        // `an ungranted privilege state is refused without any probe at all` rather than passing
        // quietly.
        capability = DataArchiveCapabilityCache(probe, FakePrivilege(privilegeState), TestRootAdmission().apply { state.value = privilegeState.rootAvailability }),
        installedFacts = ReadInstalledAppFactsUseCase(
            appRepository = FakeAppRepository(installedApps),
            gateway = gateway,
        ),
        vault = PassphraseVault(vaultStore, PlainKeyProvider()),
        launcher = launcher,
        registry = registry,
        breadcrumbs = breadcrumbs,
    )

    // --- opening the file -----------------------------------------------------------------------

    @Test
    fun `a second file replaces the first and repicking the same file does not reopen it`() =
        runTest(dispatcher) {
            // Both halves of one guard. `LaunchedEffect(uriString)` and a recomposition can both call
            // `open` with the file already open, and re-reading would restart the gate under the user
            // — but the screen's own picker calls it with a *different* URI, and a flat "already
            // opened" guard turns "choose a different file" into a button that does nothing for the
            // rest of the screen's life.
            val other = "content://com.example.docs/document/2"
            val sources = CountingSources(
                mapOf(
                    URI to FakeSource(header().encode()),
                    other to FakeSource(
                        header(packageName = "com.example.other", versionCode = 5L).encode(),
                        displayName = "com.example.other-5.thorbak",
                    ),
                )
            )
            val vm = viewModel(sources = sources)

            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf(URI, URI), sources.opens)
            assertEquals("com.example.game", vm.uiState.value.header?.packageName)

            vm.open(other)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf(URI, URI, other, other), sources.opens)
            assertEquals("com.example.other", vm.uiState.value.header?.packageName)
            assertEquals("com.example.other-5.thorbak", vm.uiState.value.fileName)
        }

    @Test
    fun `a file picked while a slower one is still loading leaves nothing of the first behind`() =
        runTest(dispatcher) {
            // The screen keeps the picked URI in a field and everything else in the state, so two
            // overlapping reads split its identity: the field is always the newest pick, while the
            // header and every answer derived from it belong to whichever read finished *last*. Here
            // the first file is the slow one, so without the cancel the sheet ends up describing the
            // first archive while the request it would build carries the second one's URI — a wrong
            // request with nothing on screen to reveal it. `AppArchiveWorker` refuses that on the
            // package mismatch, so it is not a data-loss path, but the user is told a restore may have
            // left their data incomplete for a job that never started.
            //
            // `advanceTimeBy(1)` first: the read has to be genuinely in flight for this to be the
            // reported race rather than two calls in one frame. Both URIs therefore appear in `opens`
            // — the first read is cancelled, not skipped.
            val other = "content://com.example.docs/document/2"
            val sources = DelayedSources(
                byUri = mapOf(
                    URI to FakeSource(header().encode()),
                    other to FakeSource(
                        header(packageName = "com.example.other", versionCode = 5L).encode(),
                        displayName = "com.example.other-5.thorbak",
                    ),
                ),
                delays = mapOf(URI to 1_000L),
            )
            val vm = viewModel(sources = sources)

            vm.open(URI)
            testScheduler.advanceTimeBy(1)
            vm.open(other)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf(URI, other, other), sources.opens)
            assertEquals("com.example.other", vm.uiState.value.header?.packageName)
            assertEquals("com.example.other-5.thorbak", vm.uiState.value.fileName)
            // Not a leftover of the cancelled read either: the spinner it turned on is the one thing a
            // cancelled coroutine cannot turn off itself, and the replacement read owns it now.
            assertFalse(vm.uiState.value.loading)
        }

    @Test
    fun `a replaced read that fails anyway cannot put its error on the new file's screen`() =
        runTest(dispatcher) {
            // The half of the race cancelling does not reach. Cancellation is cooperative, and the work
            // being cancelled here is blocking I/O this class does not own; when that work fails for a
            // real reason the original exception wins over the cancellation, so `onFailure` still runs.
            // Unguarded, it wrote `loading = false` and FILE_UNREADABLE for the archive the user already
            // replaced — a wrong error, and worse, a `loading = false` that re-enables both pick buttons
            // while the new file is still being read, which re-opens the door the cancel just shut.
            val other = "content://com.example.docs/document/2"
            val sources = LateFailingSources(
                byUri = mapOf(
                    other to FakeSource(
                        header(packageName = "com.example.other", versionCode = 5L).encode(),
                        displayName = "com.example.other-5.thorbak",
                    )
                ),
                throwFor = URI,
            )
            val vm = viewModel(sources = sources)

            vm.open(URI)
            testScheduler.advanceTimeBy(1)
            vm.open(other)
            testScheduler.advanceUntilIdle()

            val state = vm.uiState.value
            assertNull(state.error)
            assertEquals("com.example.other", state.header?.packageName)
            assertEquals("com.example.other-5.thorbak", state.fileName)
            assertFalse(state.loading)
        }

    @Test
    fun `a replaced read cannot leave its app's signer behind the new file's header`() =
        runTest(dispatcher) {
            // The third late write, and the only one that survives every guard the other two use.
            // `installed` is a plain field, not part of the state, so `updateForOpen` does not cover it
            // and there is nothing for a stale generation to decline to write. Ordered wrongly — read,
            // assign, *then* check the generation — the first file's app facts land after the second
            // file's read has finished, and the gate spends the rest of the screen's life comparing the
            // header on screen against the app the previous archive belonged to.
            //
            // The assertion is deliberately after a `toggleClass`, not straight after the opens: the
            // second read runs its own `evaluate()` before the first one resumes, so the state right
            // after `advanceUntilIdle` looks correct either way. Only the next selection change re-reads
            // the corrupted field — which is exactly the shape of the bug on a device, where the user
            // picks a file, picks another, and then unticks a class.
            //
            // `NonCancellable` in the gateway for the same reason `LateFailingSources` needs it: an
            // ordinary `delay` throws on resume into a cancelled coroutine, so the write under test
            // would never be reached and the test would pass against the bug.
            val other = "content://com.example.docs/document/2"
            val sources = CountingSources(
                byUri = mapOf(
                    URI to FakeSource(header().encode()),
                    other to FakeSource(
                        header(
                            packageName = "com.example.other",
                            versionCode = 5L,
                            signer = OTHER_SIGNER,
                        ).encode(),
                        displayName = "com.example.other-5.thorbak",
                    ),
                ),
            )
            val vm = viewModel(
                installedApps = listOf(
                    AppInfo(packageName = "com.example.game", appName = "Game", versionCode = 100L),
                    AppInfo(packageName = "com.example.other", appName = "Other", versionCode = 5L),
                ),
                sources = sources,
                gateway = FakeArchiveGateway(
                    signer = SIGNER,
                    signersByPackage = mapOf(
                        "com.example.game" to SIGNER,
                        "com.example.other" to OTHER_SIGNER,
                    ),
                    slowSignerFor = "com.example.game",
                ),
            )

            vm.open(URI)
            testScheduler.advanceTimeBy(1)
            vm.open(other)
            testScheduler.advanceUntilIdle()

            vm.toggleClass(DataClass.DE)

            val state = vm.uiState.value
            assertEquals("com.example.other", state.header?.packageName)
            // Not SIGNER_MISMATCH: the app on screen is signed with exactly what its header declares.
            // That refusal here would mean the gate is holding `com.example.game`'s signer.
            assertNull(state.refusal)
        }

    @Test
    fun `the header is read and every class it holds is selected`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("com.example.game", state.header?.packageName)
        assertEquals(setOf(DataClass.CE, DataClass.DE), state.selected)
        assertEquals("com.example.game-100.thorbak", state.fileName)
        assertNull(state.error)
    }

    @Test
    fun `the source is closed once the header has been read`() = runTest(dispatcher) {
        // An unclosed ArchiveSource is a leaked ParcelFileDescriptor. The screen only needs the
        // header; the worker opens the container again for itself.
        val source = FakeSource(header().encode())
        val vm = viewModel(sources = FakeSources(source))

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertTrue(source.closed)
    }

    @Test
    fun `a file that is not a thorbak is reported without a gate decision`() = runTest(dispatcher) {
        val vm = viewModel(sources = FakeSources(FakeSource(headerJson = null)))

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        // `FromBelow`, not an id: the reader's sentence names the archive entry that was missing, and
        // that entry name is detail only the reader has. Asserting the type as well as the text is
        // what stops it being re-routed through a fixed string that drops the name.
        val error = vm.uiState.value.error
        assertTrue(error is ArchiveRestoreMessage.FromBelow)
        assertTrue((error as ArchiveRestoreMessage.FromBelow).text.contains(THORBAK_HEADER_ENTRY))
        assertNull(vm.uiState.value.header)
        assertEquals(false, vm.uiState.value.canStart)
    }

    @Test
    fun `a file that cannot be read at all is reported`() = runTest(dispatcher) {
        val vm = viewModel(sources = FakeSources(source = null))

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        // A reason id rather than a sentence: there is no layer below to have produced one — the
        // factory reported an access failure, not a parse failure — so the wording belongs to the
        // screen and lives in `strings_backup.xml`.
        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.FILE_UNREADABLE),
            vm.uiState.value.error,
        )
        assertEquals(false, vm.uiState.value.loading)
    }

    @Test
    fun `a file that is not an archive is a different message from one that cannot be read`() =
        runTest(dispatcher) {
            // The picker offers every file on the device, so this is the ordinary mistake — and the
            // two failures point opposite ways. "Could not read it" tells a user to try the same file
            // again, which is the one thing that will never work here. Both directions are pinned:
            // the reason that arrives, and the reason that must not.
            val vm = viewModel(
                sources = FakeSources(source = null, failure = ArchiveOpenOutcome.NotAnArchive),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(
                ArchiveRestoreMessage.Known(ArchiveRestoreReason.NOT_AN_ARCHIVE),
                vm.uiState.value.error,
            )
            assertEquals(false, vm.uiState.value.loading)
        }

    @Test
    fun `a file that could not be read can be picked again`() = runTest(dispatcher) {
        // The other side of the message above. `FILE_UNREADABLE` says the file may be a perfectly good
        // backup that a full cache volume or an offline provider could not be copied out of, and
        // `ArchiveRestoreReason` states the advice is to try the same one again — so the one thing
        // that must work is exactly what `open`'s same-file guard was refusing. The guard is there to
        // stop a recomposition restarting the gate under a *loaded* header; after a failure there is no
        // header to protect, and the picker did nothing for the only file the user wanted.
        val sources = FlakySources(FakeSource(header().encode()))
        val vm = viewModel(sources = sources)

        vm.open(URI)
        testScheduler.advanceUntilIdle()
        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.FILE_UNREADABLE),
            vm.uiState.value.error,
        )
        assertNull(vm.uiState.value.header)

        // The same document, picked again once the transient cause has cleared.
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(3, sources.opens)
        assertNull(vm.uiState.value.error)
        assertEquals("com.example.game", vm.uiState.value.header?.packageName)
    }

    @Test
    fun `a file that is not an archive is not re-read when it is picked again`() = runTest(dispatcher) {
        // The deliberate other half: `NOT_AN_ARCHIVE` points the user at a *different* file, so
        // re-reading this one would spend a header read to print the sentence already on screen. Only
        // the two "try it again" paths release the remembered URI, and pinning that keeps the release
        // from being widened into an unconditional reset — which would let a slow failure for file A
        // clear a URI that a later `open(B)` had already stored.
        val sources = CountingSources(emptyMap(), failure = ArchiveOpenOutcome.NotAnArchive)
        val vm = viewModel(sources = sources)

        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.NOT_AN_ARCHIVE),
            vm.uiState.value.error,
        )
        assertEquals(listOf(URI), sources.opens)
    }

    @Test
    fun `an incapable privilege state is reported and nothing can start`() = runTest(dispatcher) {
        val vm = viewModel(probe = FakeProbe(capable = false))

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.uiState.value.supported)
        assertEquals(false, vm.uiState.value.canStart)
    }

    @Test
    fun `an ungranted privilege state is refused without any probe at all`() = runTest(dispatcher) {
        // The reason this screen takes `DataArchiveCapabilityCache` rather than `AppDataProbe`. With
        // nothing granted the cache answers false off the privilege state alone; a direct
        // `probeDataArchiveCapability()` would shell out here, and on a device with Magisk installed
        // but not granted that raises an `su` prompt merely because a file was opened.
        val probe = FakeProbe(capable = true)
        val vm = viewModel(probe = probe, privilegeState = noPrivilege())

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.uiState.value.supported)
        assertEquals(0, probe.probes)
    }

    @Test
    fun `two files in a row ask the device once`() = runTest(dispatcher) {
        // The other half of what the cache provides. Opening a second archive re-runs `open()`, and
        // the capability answer is a property of the device, not of the file — memoised on the whole
        // privilege state, so it costs one shell round trip per session rather than one per file.
        val other = "content://com.example.docs/document/2"
        val probe = FakeProbe(capable = true)
        val sources = CountingSources(
            mapOf(
                URI to FakeSource(header().encode()),
                other to FakeSource(header(packageName = "com.example.other").encode()),
            )
        )
        val vm = viewModel(probe = probe, sources = sources)

        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.open(other)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(URI, URI, other, other), sources.opens)
        assertEquals(1, probe.probes)
    }

    // --- the gate, shown before anything destructive ---------------------------------------------

    @Test
    fun `a signer mismatch refuses and no passphrase is even asked for`() = runTest(dispatcher) {
        val vm = viewModel(signer = "CD".repeat(32))

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.SIGNER_MISMATCH, vm.uiState.value.refusal)
        assertEquals(false, vm.uiState.value.canStart)
        // Asking for a passphrase for an archive that will never be read is a question with no
        // purpose, and it invites the user to believe the refusal is about the passphrase.
        assertEquals(false, vm.uiState.value.passphraseNeeded)
    }

    @Test
    fun `an unreadable signer refuses rather than being treated as a match`() = runTest(dispatcher) {
        val vm = viewModel(signer = null)

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.SIGNER_UNVERIFIABLE, vm.uiState.value.refusal)
    }

    @Test
    fun `an absent app with a bundle is allowed and says it will install first`() = runTest(dispatcher) {
        val vm = viewModel(installedApps = emptyList(), signer = null)

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        // signer = null does not matter here: an app that is not installed has no signer to compare,
        // and the gate tests absence *before* the signer for exactly this case.
        assertNull(vm.uiState.value.refusal)
        assertEquals(true, vm.uiState.value.installFirst)
        // The game-data checkbox is withdrawn on this path and only on this path: installing the
        // archive's `.xapk` places its OBB as part of the install, so `restoreObb` reaches nothing
        // in `RestoreAppArchiveUseCase` and a checkbox for it changes nothing on the device. The
        // flag is then set to what will actually happen, so the request does not claim otherwise.
        assertEquals(false, vm.uiState.value.obbOffered)
        assertEquals(true, vm.uiState.value.restoreObb)
    }

    @Test
    fun `an absent app and a data-only archive refuses`() = runTest(dispatcher) {
        val vm = viewModel(head = header(bundle = null), installedApps = emptyList())

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.DATA_ONLY_AND_APP_ABSENT, vm.uiState.value.refusal)
    }

    @Test
    fun `an older installed version warns without refusing`() = runTest(dispatcher) {
        val vm = viewModel(
            head = header(versionCode = 200L),
            installedApps = listOf(AppInfo(packageName = "com.example.game", versionCode = 100L)),
        )

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertNull(vm.uiState.value.refusal)
        assertEquals(
            listOf(ArchiveRestoreWarning.INSTALLED_VERSION_OLDER),
            vm.uiState.value.warnings,
        )
    }

    @Test
    fun `deselecting DE raises the CE-without-DE warning as soon as the box is unticked`() =
        runTest(dispatcher) {
            // The gate is re-run on every selection change, not once at open: its warnings are about
            // the *selection*, and a warning that only appears after the destructive step begins is
            // not a warning.
            val vm = viewModel()
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            assertTrue(vm.uiState.value.warnings.isEmpty())

            vm.toggleClass(DataClass.DE)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf(ArchiveRestoreWarning.CE_WITHOUT_DE), vm.uiState.value.warnings)
        }

    @Test
    fun `unticking everything refuses instead of quietly disabling the button`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.toggleClass(DataClass.CE)
        vm.toggleClass(DataClass.DE)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.NOTHING_SELECTED, vm.uiState.value.refusal)
    }

    @Test
    fun `a refusal takes the warnings it supersedes with it`() = runTest(dispatcher) {
        // A refused restore has no warnings to heed — there is nothing to heed them *about*. Left on
        // screen beside the refusal they read as two problems where there is one, and the stale one
        // is about a selection the user has since emptied.
        val vm = viewModel(
            head = header(versionCode = 200L),
            installedApps = listOf(AppInfo(packageName = "com.example.game", versionCode = 100L)),
        )
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(ArchiveRestoreWarning.INSTALLED_VERSION_OLDER), vm.uiState.value.warnings)

        vm.toggleClass(DataClass.CE)
        vm.toggleClass(DataClass.DE)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.NOTHING_SELECTED, vm.uiState.value.refusal)
        assertTrue(vm.uiState.value.warnings.isEmpty())
    }

    @Test
    fun `an unauthenticated schema version is generically refused before the gate`() = runTest(dispatcher) {
        val gateway = FakeArchiveGateway(SIGNER)
        val vm = viewModel(head = header(schemaVersion = 1), gateway = gateway)

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.AUTHENTICATION_FAILED),
            vm.uiState.value.error,
        )
        assertNull(vm.uiState.value.refusal)
        assertEquals(0, gateway.signerCalls)
    }

    // --- passphrase ----------------------------------------------------------------------------

    @Test
    fun `bad manifest MAC is generically refused before installed facts or gate`() = runTest(dispatcher) {
        val gateway = FakeArchiveGateway(SIGNER)
        val valid = header()
        val badMac = valid.copy(
            authentication = valid.authentication!!.copy(
                mac = Base64.getEncoder().encodeToString(ByteArray(MANIFEST_MAC_BYTES) { 7 }),
            )
        )
        val vm = viewModel(
            head = badMac,
            gateway = gateway,
            sources = FakeSources(FakeSource(badMac.encode())),
        )

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.AUTHENTICATION_FAILED),
            vm.uiState.value.error,
        )
        assertEquals(0, gateway.signerCalls)
        assertNull(vm.uiState.value.refusal)
    }

    @Test
    fun `bad bundle digest is generically refused before installed facts or gate`() = runTest(dispatcher) {
        val gateway = FakeArchiveGateway(SIGNER)
        val head = header()
        val vm = viewModel(
            head = head,
            gateway = gateway,
            sources = FakeSources(
                FakeSource(head.encode(), bundleBytes = byteArrayOf(9, 9, 9, 9))
            ),
        )

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.AUTHENTICATION_FAILED),
            vm.uiState.value.error,
        )
        assertEquals(0, gateway.signerCalls)
        assertNull(vm.uiState.value.refusal)
    }

    @Test
    fun `no installed facts or gate decision are read before archive authentication`() = runTest(dispatcher) {
        val gateway = FakeArchiveGateway(SIGNER)
        val vm = viewModel(gateway = gateway, vaultStore = FakeVaultStore())

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(0, gateway.signerCalls)
        assertNull(vm.uiState.value.refusal)
        assertFalse(vm.uiState.value.unlocked)
        assertTrue(vm.uiState.value.passphraseNeeded)
    }

    @Test
    fun `restore diagnostics omit throwable details`() {
        val source = archiveRestoreViewModelSource()

        assertFalse(
            "archive restore diagnostics pass throwable details to Logger",
            Regex("""Logger\.(?:e|w)\([^,\n]+,\s*"[^"]*",\s*[^)]+\)""")
                .containsMatchIn(source),
        )
    }

    @Test
    fun `an empty vault asks for the passphrase`() = runTest(dispatcher) {
        val vm = viewModel(vaultStore = FakeVaultStore())

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.passphraseNeeded)
        assertEquals(false, vm.uiState.value.unlocked)
    }

    @Test
    fun `a remembered passphrase that opens the archive unlocks it without a prompt`() =
        runTest(dispatcher) {
            val store = FakeVaultStore()
            PassphraseVault(store, PlainKeyProvider()).remember(passphrase.toCharArray())
            val vm = viewModel(vaultStore = store)

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.unlocked)
            assertEquals(false, vm.uiState.value.passphraseNeeded)
        }

    @Test
    fun `a remembered passphrase that does not open this archive prompts, and says nothing about corruption`() =
        runTest(dispatcher) {
            // §5.4. The vault is a cache: the archive was made with whatever passphrase was current
            // then, and "wrong stored passphrase" must never be reported as a damaged backup.
            val store = FakeVaultStore()
            PassphraseVault(store, PlainKeyProvider()).remember("some other one".toCharArray())
            val vm = viewModel(vaultStore = store)

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.passphraseNeeded)
            assertEquals(false, vm.uiState.value.unlocked)
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `a wrong typed passphrase reports itself and leaves the screen usable`() = runTest(dispatcher) {
        val vm = viewModel(vaultStore = FakeVaultStore())
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.submitPassphrase("wrong one".toCharArray())
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.uiState.value.unlocked)
        // `WRONG_PASSPHRASE`, and the distinction is load-bearing: `UNLOCK_CHECK_FAILED` is what a
        // *throw* out of the derivation reports, and the two must not be collapsed — telling a user
        // their passphrase is wrong when the check merely failed sends them to change a passphrase
        // that was never the problem, and §5.4 makes a replaced one unrecoverable.
        assertEquals(
            ArchiveRestoreMessage.Known(ArchiveRestoreReason.WRONG_PASSPHRASE),
            vm.uiState.value.passphraseError,
        )
        assertEquals(true, vm.uiState.value.passphraseNeeded)
        // The spinner `submitPassphrase` now raises must come back down on the refusal path too,
        // otherwise the field the user has to retype in stays disabled behind it.
        assertEquals(false, vm.uiState.value.loading)
    }

    @Test
    fun `a second attempt while the first is still deriving is ignored, not raced`() =
        runTest(dispatcher) {
            // 210,000 PBKDF2 rounds take over a second on a minSdk-28-era device, and the screen
            // clears its field the moment Unlock is pressed — so retyping and pressing again is the
            // ordinary thing to do. With two derivations in flight, completion order decided the
            // outcome: the wrong one landing second overwrote the right one's success.
            val vm = viewModel(vaultStore = FakeVaultStore())
            vm.open(URI)
            testScheduler.advanceUntilIdle()

            val second = "wrong one".toCharArray()
            vm.submitPassphrase(passphrase.toCharArray())
            vm.submitPassphrase(second)
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.unlocked)
            assertNull(vm.uiState.value.passphraseError)
            // Ignored is not dropped: the refused array is wiped before the guard returns, because
            // nothing downstream will ever see it.
            assertTrue(second.all { it == ' ' })
        }

    @Test
    fun `the right typed passphrase unlocks it`() = runTest(dispatcher) {
        val vm = viewModel(vaultStore = FakeVaultStore())
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.unlocked)
        assertNull(vm.uiState.value.passphraseError)
    }

    @Test
    fun `a rejected passphrase is wiped rather than left in the heap`() = runTest(dispatcher) {
        val typed = "wrong one".toCharArray()
        val vm = viewModel(vaultStore = FakeVaultStore())
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.submitPassphrase(typed)
        testScheduler.advanceUntilIdle()

        // Nothing retains a rejected passphrase, so the array the screen handed over is the view
        // model's to clear — the same contract `AppBackupViewModel.beginBackup` keeps.
        assertTrue(typed.all { it == ' ' })
    }

    @Test
    fun `a superseded passphrase is wiped when the next one is accepted`() = runTest(dispatcher) {
        val first = passphrase.toCharArray()
        val second = passphrase.toCharArray()
        val vm = viewModel(vaultStore = FakeVaultStore())
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.submitPassphrase(first)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(second)
        testScheduler.advanceUntilIdle()

        assertTrue(first.all { it == ' ' })
        // The live one is still needed — `beginRestore` has not run yet.
        assertFalse(second.all { it == ' ' })
    }

    @Test
    fun `choosing a different passphrase wipes the one that was held`() = runTest(dispatcher) {
        val typed = passphrase.toCharArray()
        val vm = viewModel(vaultStore = FakeVaultStore())
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(typed)
        testScheduler.advanceUntilIdle()

        vm.useDifferentPassphrase()

        assertTrue(typed.all { it == ' ' })
        assertEquals(false, vm.uiState.value.unlocked)
    }

    // --- starting ------------------------------------------------------------------------------

    @Test
    fun `an unlocked archive still cannot start until the replacement is confirmed`() =
        runTest(dispatcher) {
            // Restore replaces a class wholesale. The confirmation is the only place the user is told
            // that in those words, so it gates the button rather than decorating it.
            val launcher = FakeLauncher()
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()

            assertEquals(false, vm.uiState.value.canStart)
            vm.beginRestore()
            testScheduler.advanceUntilIdle()
            assertNull(launcher.started)

            vm.setConfirmed(true)
            assertEquals(true, vm.uiState.value.canStart)
        }

    @Test
    fun `the request carries the selection, the OBB choice, and the archive's own salt and rounds`() =
        runTest(dispatcher) {
            val launcher = FakeLauncher()
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()
            vm.toggleClass(DataClass.DE)
            vm.setRestoreObb(false)
            vm.setConfirmed(true)

            vm.beginRestore()
            testScheduler.advanceUntilIdle()

            val request = launcher.started!!
            assertEquals(URI, request.uriString)
            assertEquals("com.example.game", request.packageName)
            assertEquals(setOf(DataClass.CE), request.classes)
            assertEquals(false, request.restoreObb)
            // The archive's salt, not a fresh one — a restore derives the key the backup used or it
            // derives the wrong key.
            assertTrue(salt.contentEquals(launcher.startedSalt))
            // And its round count, for the same reason and from the same header. The fixture's 1000 is
            // deliberately not `KDF_ITERATIONS`, so a call that let `deriveKey` default would show up
            // here as this build's constant instead of the archive's.
            assertEquals(1000, launcher.startedIterations)
        }

    @Test
    fun `an enqueue that fails leaves the passphrase usable for a second attempt`() =
        runTest(dispatcher) {
            // Deliberately *not* wiped after `startRestore` returns. A launcher that could not
            // enqueue leaves the user on a usable screen, and a wiped array would make the retry
            // derive a key from spaces — a wrong-passphrase failure with no wrong passphrase in it.
            val typed = passphrase.toCharArray()
            val launcher = FakeLauncher(enqueues = false)
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(typed)
            testScheduler.advanceUntilIdle()
            vm.setConfirmed(true)

            vm.beginRestore()
            testScheduler.advanceUntilIdle()

            // `workerRan = false`: the enqueue threw, so there is no job and nothing on the device was
            // touched. The screen renders the damage sentence off this flag, and the damage sentence
            // ends by telling the user to run a destructive operation again.
            assertEquals(RestoreFinish.Failed(null, workerRan = false), vm.uiState.value.finished)
            assertEquals(false, vm.uiState.value.running)
            assertFalse(typed.all { it == ' ' })
        }

    @Test
    fun `OBB defaults on only when the archive actually holds some`() = runTest(dispatcher) {
        val withObb = viewModel()
        withObb.open(URI)
        testScheduler.advanceUntilIdle()
        assertEquals(true, withObb.uiState.value.restoreObb)

        val withoutObb = viewModel(
            head = header(bundle = ArchiveBundleInfo(bytes = 10L, obbCapture = "none", obbCount = 0))
        )
        withoutObb.open(URI)
        testScheduler.advanceUntilIdle()
        assertEquals(false, withoutObb.uiState.value.restoreObb)
        assertEquals(false, withoutObb.uiState.value.obbOffered)
    }

    @Test
    fun `a refused archive cannot be started even if everything else is ticked`() = runTest(dispatcher) {
        // Every other clause of `canStart` deliberately left true, so `refusal == null` is the only
        // one holding the button. Unlocked through the vault rather than a signer mismatch: a
        // mismatch returns early before the passphrase is ever tried, which leaves `unlocked` false —
        // and a version of this test that never unlocks passes with `refusal == null` deleted, which
        // is how the clause went unconstrained in the first place.
        val store = FakeVaultStore()
        PassphraseVault(store, PlainKeyProvider()).remember(passphrase.toCharArray())
        val launcher = FakeLauncher()
        val vm = viewModel(vaultStore = store, launcher = launcher)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        assertEquals(true, vm.uiState.value.canStart)

        // NOTHING_SELECTED: reachable in one interaction, and the refusal a user is most likely to
        // create by hand.
        vm.toggleClass(DataClass.CE)
        vm.toggleClass(DataClass.DE)
        testScheduler.advanceUntilIdle()

        assertEquals(ArchiveRestoreRefusal.NOTHING_SELECTED, vm.uiState.value.refusal)
        assertEquals(true, vm.uiState.value.unlocked)
        assertEquals(true, vm.uiState.value.confirmed)
        assertEquals(false, vm.uiState.value.canStart)

        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        assertNull(launcher.started)
    }

    // --- progress and outcome ------------------------------------------------------------------

    @Test
    fun `progress reaches the state and a success is reported`() = runTest(dispatcher) {
        val registry = JobRegistry()
        val launcher = FakeLauncher()
        val vm = viewModel(launcher = launcher, registry = registry)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        registry.publish(
            launcher.jobId,
            ThorJobProgress(ThorJobStage.RESTORING, "Game", completed = 1L, total = 4L),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(25, vm.uiState.value.progress?.percent)

        launcher.statuses.value = ThorJobStatus.Succeeded()
        testScheduler.advanceUntilIdle()
        assertEquals(RestoreFinish.Succeeded(), vm.uiState.value.finished)
        assertEquals(false, vm.uiState.value.running)
        assertEquals(true, vm.uiState.value.canOfferSupport)
    }

    @Test
    fun `a restore that finished with warnings carries them to the screen`() = runTest(dispatcher) {
        // The use case's warnings — a failed OBB placement, an archive with no game data in it, a
        // breadcrumb that could not be written — used to reach the log and nothing else. A restore
        // whose game data silently did not land is a game that starts and then crashes.
        val launcher = FakeLauncher()
        val vm = viewModel(launcher = launcher)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        launcher.statuses.value = ThorJobStatus.Succeeded(
            listOf("the game data could not be placed: no space left on device")
        )
        testScheduler.advanceUntilIdle()

        assertEquals(
            RestoreFinish.Succeeded(listOf("the game data could not be placed: no space left on device")),
            vm.uiState.value.finished,
        )
        assertEquals(false, vm.uiState.value.canOfferSupport)
    }

    @Test
    fun `a failure carries the worker's sentence, and says the device was touched`() =
        runTest(dispatcher) {
            // Every FAILED Thor itself produces is `doWork` returning `Result.failure()`, so the damage
            // sentence applies whether or not this watcher happened to see RUNNING first. The fake
            // starts at PENDING precisely so it never does: `workerRan` is read off the status, not
            // off what this screen was lucky enough to observe.
            val launcher = FakeLauncher(statuses = MutableStateFlow(ThorJobStatus.Pending))
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()
            vm.setConfirmed(true)
            vm.beginRestore()
            testScheduler.advanceUntilIdle()

            launcher.statuses.value = ThorJobStatus.Failed("ce was already replaced")
            testScheduler.advanceUntilIdle()

            assertEquals(
                // `FromBelow`: the worker's own sentence names which class was already replaced, and
                // no fixed string on this screen can know that.
                RestoreFinish.Failed(
                    ArchiveRestoreMessage.FromBelow("ce was already replaced"),
                    workerRan = true,
                ),
                vm.uiState.value.finished,
            )
        }

    @Test
    fun `a job cancelled by the chain is its own outcome, not a failure with nothing to say`() =
        runTest(dispatcher) {
            // Nothing in the app calls `cancel`, so a CANCELLED restore is in practice the chain
            // case: `APPEND_OR_REPLACE` queued this behind another job, that job returned
            // `Result.failure()`, and WorkManager cancelled its dependents. Folded into
            // `Failed(null)` it renders as "it stopped without saying why", which is the one thing
            // that is not true here. `workerRan` false is what earns it the "nothing was changed"
            // copy: the job sat PENDING and was cancelled from there, so `doWork` was never called.
            // PENDING is not RUNNING — reading a queue entry as proof of work would put the damage
            // sentence on the one cancel where nothing happened.
            val launcher = FakeLauncher(statuses = MutableStateFlow(ThorJobStatus.Pending))
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()
            vm.setConfirmed(true)
            vm.beginRestore()
            testScheduler.advanceUntilIdle()
            assertEquals(true, vm.uiState.value.queued)

            launcher.statuses.value = ThorJobStatus.Cancelled
            testScheduler.advanceUntilIdle()

            assertEquals(RestoreFinish.Cancelled(workerRan = false), vm.uiState.value.finished)
            assertEquals(false, vm.uiState.value.running)
        }

    @Test
    fun `a cancel that followed a running job does not claim nothing was changed`() =
        runTest(dispatcher) {
            // The other cancel. A job that reached RUNNING had been handed to a built worker, and that
            // worker deletes each class before it writes it — so this one gets the damage sentence, not
            // the reassurance the chain case gets. The two are one observed status apart and read as
            // opposites.
            val launcher = FakeLauncher(statuses = MutableStateFlow(ThorJobStatus.Pending))
            val vm = viewModel(launcher = launcher)
            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()
            vm.setConfirmed(true)
            vm.beginRestore()
            testScheduler.advanceUntilIdle()

            launcher.statuses.value = ThorJobStatus.Running
            testScheduler.advanceUntilIdle()
            launcher.statuses.value = ThorJobStatus.Cancelled
            testScheduler.advanceUntilIdle()

            assertEquals(RestoreFinish.Cancelled(workerRan = true), vm.uiState.value.finished)
        }

    @Test
    fun `a restore already running for this app is picked up on open`() = runTest(dispatcher) {
        val launcher = FakeLauncher()
        launcher.running.value = launcher.jobId
        val vm = viewModel(launcher = launcher)

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.running)
        assertEquals(false, vm.uiState.value.canStart)
    }

    // --- the interruption breadcrumb -------------------------------------------------------------

    @Test
    fun `an interrupted restore is surfaced and is not cleared just by being read`() =
        runTest(dispatcher) {
            // Task 15's launch sweep deliberately leaves the breadcrumb alone. If merely reading it
            // cleared it, a user who rotated the screen would never see the warning again.
            val crumbs = FakeBreadcrumbs(ArchiveBreadcrumb("com.example.other", "Other", startedAt = 7L))
            val vm = viewModel(breadcrumbs = crumbs)

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals("com.example.other", vm.uiState.value.interrupted?.packageName)
            assertFalse(crumbs.cleared)
        }

    @Test
    fun `acknowledging the interruption clears it`() = runTest(dispatcher) {
        val crumbs = FakeBreadcrumbs(ArchiveBreadcrumb("com.example.other", "Other", startedAt = 7L))
        val vm = viewModel(breadcrumbs = crumbs)
        vm.open(URI)
        testScheduler.advanceUntilIdle()

        vm.acknowledgeInterruption()
        testScheduler.advanceUntilIdle()

        assertTrue(crumbs.cleared)
        assertNull(vm.uiState.value.interrupted)
    }

    @Test
    fun `opening no file still reports an interruption`() = runTest(dispatcher) {
        // The Settings entry point arrives with no URI. That is the most likely way a user reaches
        // this screen after a crash, so the notice cannot depend on a file having been picked.
        val crumbs = FakeBreadcrumbs(ArchiveBreadcrumb("com.example.other", "Other", startedAt = 7L))
        val vm = viewModel(breadcrumbs = crumbs)

        testScheduler.advanceUntilIdle()

        assertEquals("com.example.other", vm.uiState.value.interrupted?.packageName)
        assertNull(vm.uiState.value.header)
    }

    // --- the ambiguity in `Gone`, and what a live job closes ---------------------------------------

    @Test
    fun `a job that has not landed yet is not the same as a job that is over`() = runTest(dispatcher) {
        // `Gone` is a null `WorkInfo`, and a row WorkManager has not written yet is null too:
        // `ThorJobLauncher` does not await `enqueue()`. Only the order tells them apart. Reported as
        // terminal, the first one takes the progress bar down a frame after the tap and re-arms a
        // button over a job that is about to start writing.
        val launcher = FakeLauncher(statuses = MutableStateFlow(ThorJobStatus.Gone))
        val vm = viewModel(launcher = launcher)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.running)
        assertNull(vm.uiState.value.finished)

        launcher.statuses.value = ThorJobStatus.Running
        testScheduler.advanceUntilIdle()
        launcher.statuses.value = ThorJobStatus.Gone
        testScheduler.advanceUntilIdle()

        // Same value, opposite meaning: the record went away underneath a live watcher.
        assertEquals(false, vm.uiState.value.running)
        assertNull(vm.uiState.value.finished)
    }

    @Test
    fun `a live restore closes the button behind it`() = runTest(dispatcher) {
        // Everything else the button asks for stays true while the job runs — unlocked, confirmed, a
        // header, no refusal — so `running` is the only thing standing between a double tap and a
        // second enqueue against the same package.
        val launcher = FakeLauncher()
        val vm = viewModel(launcher = launcher)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        assertEquals(true, vm.uiState.value.canStart)

        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.running)
        assertEquals(true, vm.uiState.value.unlocked)
        assertEquals(true, vm.uiState.value.confirmed)
        assertEquals(false, vm.uiState.value.canStart)
    }

    @Test
    fun `a job that was queued stops being queued when it settles`() = runTest(dispatcher) {
        // `queued` drives copy that must not promise a run, so it cannot outlive the job it describes:
        // left set, a finished restore reads as one still waiting its turn.
        val launcher = FakeLauncher(statuses = MutableStateFlow(ThorJobStatus.Pending))
        val vm = viewModel(launcher = launcher)
        vm.open(URI)
        testScheduler.advanceUntilIdle()
        vm.submitPassphrase(passphrase.toCharArray())
        testScheduler.advanceUntilIdle()
        vm.setConfirmed(true)
        vm.beginRestore()
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.queued)

        launcher.statuses.value = ThorJobStatus.Succeeded()
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.uiState.value.queued)
        assertEquals(RestoreFinish.Succeeded(), vm.uiState.value.finished)
    }

    @Test
    fun `non-root opening a CE DE-only archive defaults to empty selection and prevents restore`() =
        runTest(dispatcher) {
            val nonRootProbe = FakeProbe(capable = true, privateCapable = false)
            val vm = viewModel(
                probe = nonRootProbe,
                privilegeState = PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true),
                sources = CountingSources(mapOf(URI to FakeSource(header(classes = listOf(DataClass.CE, DataClass.DE)).encode()))),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(emptySet<DataClass>(), state.selected)
            assertEquals(false, state.canStart)
        }

    @Test
    fun `non-root opening a bundle archive for uninstalled app allows installFirst even when CE DE are excluded`() =
        runTest(dispatcher) {
            val nonRootProbe = FakeProbe(capable = true, privateCapable = false)
            val vm = viewModel(
                probe = nonRootProbe,
                installedApps = emptyList(),
                privilegeState = PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true),
                sources = CountingSources(mapOf(URI to FakeSource(header(classes = listOf(DataClass.CE, DataClass.DE)).encode()))),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(emptySet<DataClass>(), state.selected)
            assertEquals(true, state.installFirst)
            assertEquals(null, state.refusal)
        }

    @Test
    fun `installer-only archive for already installed app allows installBundleOnly with empty selection`() =
        runTest(dispatcher) {
            val vm = viewModel(
                head = header(classes = emptyList()),
                vaultStore = FakeVaultStore(null),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.isInstallerOnly)

            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()
            assertEquals(true, vm.uiState.value.unlocked)
            assertEquals(false, vm.uiState.value.unlockedWithSavedPassphrase)
            assertEquals(true, vm.uiState.value.installBundleOnly)
            assertEquals(false, vm.uiState.value.installFirst)
            assertEquals(null, vm.uiState.value.refusal)

            vm.setConfirmed(true)
            assertEquals(true, vm.uiState.value.canStart)
        }

    @Test
    fun `saved passphrase auto-unlock marks unlockedWithSavedPassphrase true`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.open(URI)
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.uiState.value.unlocked)
        assertEquals(true, vm.uiState.value.unlockedWithSavedPassphrase)
    }

    @Test
    fun `installer-only archive hides OBB checkbox in preview and ignores preview opt-out`() =
        runTest(dispatcher) {
            val installerOnlyWithObb = header(
                classes = emptyList(),
                bundle = ArchiveBundleInfo(bytes = 100L, obbCapture = "present", obbCount = 2),
            )
            val vm = viewModel(
                head = installerOnlyWithObb,
                vaultStore = FakeVaultStore(null),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()

            assertEquals(false, vm.uiState.value.unlocked)
            assertEquals(false, vm.uiState.value.obbOffered)
            assertEquals(true, vm.uiState.value.restoreObb)

            vm.setRestoreObb(false)
            assertEquals(true, vm.uiState.value.restoreObb)

            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.installBundleOnly)
            assertEquals(false, vm.uiState.value.obbOffered)
            assertEquals(true, vm.uiState.value.restoreObb)
        }

    @Test
    fun `deselecting all classes and reselecting CE preserves user restoreObb choice`() =
        runTest(dispatcher) {
            val withCeAndObb = header(
                classes = listOf(DataClass.CE),
                bundle = ArchiveBundleInfo(bytes = 100L, obbCapture = "present", obbCount = 2),
            )
            val vm = viewModel(
                head = withCeAndObb,
                vaultStore = FakeVaultStore(null),
            )

            vm.open(URI)
            testScheduler.advanceUntilIdle()
            vm.submitPassphrase(passphrase.toCharArray())
            testScheduler.advanceUntilIdle()

            assertEquals(true, vm.uiState.value.obbOffered)
            assertEquals(true, vm.uiState.value.restoreObb)

            vm.setRestoreObb(false)
            assertEquals(false, vm.uiState.value.restoreObb)

            // Deselect CE -> refused as NOTHING_SELECTED, hides checkbox without resetting restoreObb
            vm.toggleClass(DataClass.CE)
            assertEquals(ArchiveRestoreRefusal.NOTHING_SELECTED, vm.uiState.value.refusal)
            assertEquals(false, vm.uiState.value.obbOffered)
            assertEquals(false, vm.uiState.value.restoreObb)

            // Reselect CE -> returns to data restore and preserves user's restoreObb=false choice
            vm.toggleClass(DataClass.CE)
            assertNull(vm.uiState.value.refusal)
            assertEquals(true, vm.uiState.value.obbOffered)
            assertEquals(false, vm.uiState.value.restoreObb)
        }

    private fun archiveRestoreViewModelSource(): String {
        var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (directory != null) {
            val source = File(
                directory,
                "app/src/main/java/com/valhalla/thor/presentation/backup/ArchiveRestoreViewModel.kt",
            )
            if (source.isFile) return source.readText()
            directory = directory.parentFile
        }
        error("could not locate ArchiveRestoreViewModel.kt")
    }
}
