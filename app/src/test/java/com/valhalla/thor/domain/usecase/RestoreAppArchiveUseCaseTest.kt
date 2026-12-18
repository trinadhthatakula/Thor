// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.usecase

import com.valhalla.thor.data.backup.AppArchiveCipher
import com.valhalla.thor.data.privilege.DefaultPackageOperationCoordinator
import com.valhalla.thor.domain.model.ArchiveBundleInfo
import com.valhalla.thor.domain.model.ArchiveCompression
import com.valhalla.thor.domain.model.ArchiveHeader
import com.valhalla.thor.domain.model.ArchiveKdf
import com.valhalla.thor.domain.model.ArchiveMember
import com.valhalla.thor.domain.model.ClassEntries
import com.valhalla.thor.domain.model.DataClass
import com.valhalla.thor.domain.model.ObbPlacement
import com.valhalla.thor.domain.model.ObbPlacementUnresolved
import com.valhalla.thor.domain.model.PackageOperationBusy
import com.valhalla.thor.domain.model.PackageOperationOwner
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.PrivilegeExecutionContext
import com.valhalla.thor.domain.model.PrivilegeExecutionLane
import com.valhalla.thor.domain.model.RootExecutionObserver
import com.valhalla.thor.domain.model.RootJobOutcome
import com.valhalla.thor.domain.model.ShellLaneUnavailable
import com.valhalla.thor.domain.model.TarOutcome
import com.valhalla.thor.domain.model.THORBAK_BUNDLE_ENTRY
import com.valhalla.thor.domain.model.ThorJobProgress
import com.valhalla.thor.domain.model.ThorJobStage
import com.valhalla.thor.domain.repository.AppArchiveInstaller
import com.valhalla.thor.domain.repository.AppDataArchiveGateway
import com.valhalla.thor.domain.repository.ArchiveBundleVerification
import com.valhalla.thor.domain.repository.ArchiveBundleVerifier
import com.valhalla.thor.domain.repository.ArchiveBreadcrumb
import com.valhalla.thor.domain.repository.ArchiveBreadcrumbStore
import com.valhalla.thor.domain.repository.ArchiveInstallOutcome
import com.valhalla.thor.domain.repository.ArchiveInstallResult
import com.valhalla.thor.domain.repository.ArchiveRollbackOutcome
import com.valhalla.thor.domain.repository.ArchiveRollbackReceipt
import com.valhalla.thor.domain.repository.ArchiveSource
import com.valhalla.thor.presentation.FakeSystemRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.SecretKey
import kotlin.time.Duration.Companion.minutes

class RestoreAppArchiveUseCaseTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = AppArchiveCipher()
    private val salt = ByteArray(16) { it.toByte() }
    private val key: SecretKey = cipher.deriveKey("pass".toCharArray(), salt, iterations = 4)

    /** Every gateway call, in order, as `"<verb>:<class>"` — the assertion surface for §8.3's sequence. */
    private val calls = mutableListOf<String>()

    private class FakeSource(private val entries: Map<String, ByteArray>) : ArchiveSource {
        override val displayName = "com.example.app-100.thorbak"
        override fun entryNames() = entries.keys.toList()
        override fun openEntry(name: String): InputStream? = entries[name]?.let(::ByteArrayInputStream)
        override fun close() = Unit
    }

    /**
     * One encrypted member plus the stats the header must record for it.
     *
     * [compression] is a parameter and not the constant it used to be. `BackupAppArchiveUseCase` has a
     * fallback lane — a class whose `tar -czf` fails is retried with `tar -cf` and recorded as
     * [ArchiveCompression.NONE] — so a real archive can hold both kinds at once, and every fixture
     * here claiming `GZIP` meant the restore side's compression handling had one input. The entry name
     * is derived from it rather than passed separately: `memberName` is what decides `.tar.gz.enc`
     * against `.tar.enc`, and a fixture free to disagree with itself would be pinning nothing.
     */
    private fun member(
        dataClass: DataClass,
        body: String = "tar bytes for ${dataClass.id}",
        compression: ArchiveCompression = ArchiveCompression.GZIP,
    ): Pair<ArchiveMember, ByteArray> {
        val nonce = cipher.newNonce()
        val out = ByteArrayOutputStream()
        val name = dataClass.memberName(compressed = compression == ArchiveCompression.GZIP)
        val stats = cipher.encryptMember(
            dataClass.id,
            name,
            ByteArrayInputStream(body.toByteArray()),
            out,
            key,
            nonce,
        )
        return ArchiveMember(
            dataClass = dataClass.id,
            fileName = name,
            nonce = Base64.getEncoder().encodeToString(nonce),
            plainBytes = stats.plainBytes,
            cipherBytes = stats.cipherBytes,
            chunkCount = stats.chunkCount,
            compression = compression.id,
        ) to out.toByteArray()
    }

    /**
     * @param uncompressed the classes to write the way the backup's `tar -czf` fallback writes them.
     *   Defaulted empty, so every existing fixture is unchanged.
     */
    private fun archive(
        classes: List<DataClass>,
        withBundle: Boolean = true,
        uncompressed: Set<DataClass> = emptySet(),
    ): Pair<ArchiveHeader, FakeSource> {
        val built = classes.map { dataClass ->
            member(
                dataClass,
                compression =
                    if (dataClass in uncompressed) ArchiveCompression.NONE else ArchiveCompression.GZIP,
            )
        }
        val entries = built.associate { (m, bytes) -> m.fileName to bytes }.toMutableMap()
        val bundleBytes = "xapk bytes".toByteArray()
        if (withBundle) entries[THORBAK_BUNDLE_ENTRY] = bundleBytes
        val header = ArchiveHeader(
            createdAt = 1_000L,
            thorVersionCode = 1950,
            packageName = "com.example.app",
            versionCode = 100L,
            userId = 0,
            signerSha256 = SIGNER,
            appBundle = if (withBundle) {
                ArchiveBundleInfo(
                    bytes = bundleBytes.size.toLong(),
                    sha256 = MessageDigest.getInstance("SHA-256").digest(bundleBytes)
                        .joinToString("") { "%02x".format(it.toInt() and 0xFF) },
                    obbCapture = "present",
                    obbCount = 2,
                )
            } else {
                null
            },
            kdf = ArchiveKdf(iterations = 4, salt = Base64.getEncoder().encodeToString(salt)),
            verifier = Base64.getEncoder().encodeToString(cipher.verifier(key)),
            members = built.map { it.first },
        )
        return header to FakeSource(entries)
    }

    private inner class FakeGateway(
        private val failOn: String? = null,
        private val uid: Int? = 10123,
        private val signer: String? = SIGNER,
        /** Runs inside [stagingFile], before the file is handed back. The cancellation seam. */
        private val onStagingFile: () -> Unit = {},
        private val beforeExtract: suspend () -> Unit = {},
        /**
         * The staging name to hand back as a **directory**. Opening one for write throws
         * `FileNotFoundException`, which is how a JVM test reaches the ENOSPC path: an
         * `IOException` out of the decrypt is not an `ArchiveIntegrityException` and nothing else
         * catches it.
         */
        private val unwritableStaging: String? = null,
    ) : AppDataArchiveGateway {
        val stagedFiles = mutableListOf<File>()
        val privateStagedFiles = mutableListOf<File>()
        var signerReads = 0
            private set

        /**
         * Every previously handed-out staging file that still had bytes in it when the *next* one was
         * asked for.
         *
         * This is what makes "peak disk is one class" testable rather than merely asserted at the end:
         * a `finally` folded up into `invoke` still deletes every tar eventually, so an end-of-run
         * check alone stays green under exactly the edit the invariant exists to forbid.
         */
        val liveAtHandout = mutableListOf<String>()

        /**
         * What `extractInto` was told about each class's compression.
         *
         * Kept beside [calls] rather than folded into it: the sequence assertions match on
         * `"extract:ce"` exactly, so widening that string would rewrite half the class to pin one
         * boolean. The flag was being discarded by this override, which meant the header field that
         * decides whether the extract shells `tar -xzf` or `tar -xf` reached the gateway unobserved.
         */
        val extractCompressed = mutableMapOf<DataClass, Boolean>()

        override suspend fun thorUserId() = 0
        override suspend fun externalStorageDir() = "/storage/emulated/0"
        override suspend fun stagingFile(name: String): File {
            liveAtHandout += stagedFiles.filter { it.exists() && it.length() > 0L }.map(File::getName)
            onStagingFile()
            val handedOut = "staged-${stagedFiles.size}-$name"
            val file =
                if (name == unwritableStaging) temp.newFolder(handedOut) else temp.newFile(handedOut)
            return file.also(stagedFiles::add)
        }

        override suspend fun privateStagingFile(name: String): File =
            temp.newFile("private-${privateStagedFiles.size}-$name").also(privateStagedFiles::add)

        override suspend fun forceStop(packageName: String) { calls += "force-stop" }
        override suspend fun listClass(packageName: String, dataClass: DataClass) =
            ClassEntries(kept = emptyList(), skipped = emptyList(), rootAbsent = true)

        override suspend fun tarClass(
            packageName: String,
            dataClass: DataClass,
            entries: List<String>,
            out: File,
            compress: Boolean,
        ) = TarOutcome.Succeeded

        override suspend fun appUid(packageName: String) = uid
        override suspend fun signerSha256(packageName: String): String? {
            signerReads++
            return signer
        }

        override suspend fun extractInto(packageName: String, dataClass: DataClass, tar: File, compressed: Boolean): Boolean {
            beforeExtract()
            extractCompressed[dataClass] = compressed
            return record("extract", dataClass)
        }

        override suspend fun swapStaged(packageName: String, dataClass: DataClass) = record("swap", dataClass)
        override suspend fun chownClass(packageName: String, dataClass: DataClass, uid: Int) = record("chown", dataClass)
        override suspend fun relabelClass(packageName: String, dataClass: DataClass) = record("relabel", dataClass)

        private fun record(verb: String, dataClass: DataClass): Boolean {
            val call = "$verb:${dataClass.id}"
            calls += call
            return call != failOn
        }
    }

    private class FakeVerifier(
        private val outcome: ArchiveBundleVerification =
            ArchiveBundleVerification.Verified(listOf("base.apk", "split.apk")),
        private val calls: MutableList<String>? = null,
    ) : ArchiveBundleVerifier {
        override suspend fun verify(
            bundle: File,
            header: ArchiveHeader,
        ): ArchiveBundleVerification {
            calls?.plusAssign("verify")
            return outcome
        }
    }

    private class FakeInstaller(
        private val outcome: ArchiveInstallOutcome = ArchiveInstallOutcome.Installed,
        private val placement: ObbPlacement = ObbPlacement.Placed(2),
        private val calls: MutableList<String>,
        private val rollbackReceipt: ArchiveRollbackReceipt? = null,
        private val rollbackOutcome: ArchiveRollbackOutcome = ArchiveRollbackOutcome.CLEAN,
        private val beforeRollback: suspend () -> Unit = {},
        private val unresolvedObb: Boolean = false,
        private val placementFailure: Throwable? = null,
    ) : AppArchiveInstaller {
        var installExecution: PrivilegeExecutionContext? = null
        var obbExecution: PrivilegeExecutionContext? = null
        var installedBundle: File? = null
        var installSet: List<String>? = null
        val rollbackReceipts = mutableListOf<ArchiveRollbackReceipt>()
        val obbPreflightPackages = mutableListOf<String>()

        override suspend fun installBundle(
            bundle: File,
            packageName: String,
            installSet: List<String>,
            execution: PrivilegeExecutionContext,
        ): ArchiveInstallResult {
            calls += "install"
            installExecution = execution
            installedBundle = bundle
            this.installSet = installSet
            return ArchiveInstallResult(outcome, rollbackReceipt)
        }

        override suspend fun rollbackNewInstall(
            receipt: ArchiveRollbackReceipt,
            execution: PrivilegeExecutionContext,
        ): ArchiveRollbackOutcome {
            calls += "rollback"
            rollbackReceipts += receipt
            beforeRollback()
            return rollbackOutcome
        }

        override suspend fun hasUnresolvedObbPlacement(packageName: String): Boolean {
            obbPreflightPackages += packageName
            return unresolvedObb
        }

        override suspend fun placeBundleObb(
            bundle: File,
            packageName: String,
            onFile: (String, Int, Int) -> Unit,
            execution: PrivilegeExecutionContext,
        ): ObbPlacement {
            calls += "obb"
            obbExecution = execution
            placementFailure?.let { throw it }
            return placement
        }
    }

    /**
     * @param writes false stands in for a full or unwritable `filesDir`.
     * @param calls the *shared* log, when a test needs this store's writes interleaved with the
     *   installer's and the gateway's. [history] on its own cannot answer "before or after the
     *   install", because both orders leave the same entry in it.
     */
    private class RecordingBreadcrumbs(
        private val writes: Boolean = true,
        private val calls: MutableList<String>? = null,
        private val writeResponses: ArrayDeque<Boolean>? = null,
    ) : ArchiveBreadcrumbStore {
        var current: ArchiveBreadcrumb? = null
        val history = mutableListOf<String>()

        override suspend fun write(
            packageName: String,
            appLabel: String,
            includesPrivateData: Boolean,
        ): Boolean {
            history += "write"
            calls?.plusAssign("breadcrumb")
            val ok = if (writeResponses != null && writeResponses.isNotEmpty()) {
                writeResponses.removeFirst()
            } else {
                writes
            }
            if (!ok) return false
            current = ArchiveBreadcrumb(packageName, appLabel, startedAt = 1L, includesPrivateData)
            return true
        }

        override suspend fun read(): ArchiveBreadcrumb? = current

        // Unused by the use case, which writes and clears but never watches. Re-reads rather than
        // replaying, so it stays truthful if a later test does watch it.
        override fun observe(): Flow<ArchiveBreadcrumb?> = flow { emit(read()) }

        override suspend fun clear() {
            current = null
            history += "clear"
        }
    }

    private fun useCase(
        gateway: AppDataArchiveGateway,
        installer: AppArchiveInstaller,
        breadcrumbs: ArchiveBreadcrumbStore,
        coordinator: DefaultPackageOperationCoordinator = DefaultPackageOperationCoordinator(),
        verifier: ArchiveBundleVerifier = FakeVerifier(),
    ) = RestoreAppArchiveUseCase(gateway, installer, verifier, breadcrumbs, cipher, coordinator)

    @Test
    fun `each internal class is extracted, swapped, chowned and relabelled in that order`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = listOf(DataClass.CE, DataClass.DE),
            installFirst = false,
            restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertEquals(
            listOf(
                "force-stop",
                "extract:ce", "swap:ce", "chown:ce", "relabel:ce",
                "extract:de", "swap:de", "chown:de", "relabel:de",
                "force-stop",
            ),
            calls,
        )
    }

    @Test
    fun `external classes are neither chowned nor relabelled`() = runTest {
        // FUSE synthesizes ownership from the caller, so `chown` there changes nothing and
        // `restorecon` has no label to apply. Issuing them anyway would produce two failed commands
        // per class and a restore reported as partial when it was complete.
        val (header, source) = archive(listOf(DataClass.EXTERNAL_DATA, DataClass.EXTERNAL_MEDIA))

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key,
            listOf(DataClass.EXTERNAL_DATA, DataClass.EXTERNAL_MEDIA),
            installFirst = false,
            restoreObb = false,
        )

        // Asserted positively first: an absence alone is satisfied by a restore that failed before
        // the loop and issued no commands at all, which would leave this green over a regression.
        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertTrue(calls.toString(), calls.contains("extract:${DataClass.EXTERNAL_DATA.id}"))
        assertTrue(calls.toString(), calls.contains("swap:${DataClass.EXTERNAL_MEDIA.id}"))
        assertFalse(calls.toString(), calls.any { it.startsWith("chown") || it.startsWith("relabel") })
    }

    /**
     * The extract is told how each member was written, per class, from that member's own header field.
     *
     * `RestoreAppArchiveUseCase` derives it as `fromId(member.compression) == GZIP` and hands it to
     * `extractInto`, where the gateway turns it into `tar -xzf` or `tar -xf`. Getting it wrong is not
     * a cosmetic failure: gzip's magic bytes are two, `tar` refuses the mismatch, and the class is
     * reported as "could not be unpacked" after the archive has already been decrypted.
     *
     * One run carrying both kinds, rather than two runs carrying one each. The mixed archive is the
     * real one — `BackupAppArchiveUseCase` retries a class whose `tar -czf` failed with `tar -cf` and
     * records `NONE` for that class alone — and a single-kind fixture is satisfied by an
     * implementation that reads the *first* member's field, or a constant, and applies it to every
     * class.
     */
    @Test
    fun `each class is unpacked the way its own member was written`() = runTest {
        val (header, source) = archive(
            listOf(DataClass.CE, DataClass.DE),
            uncompressed = setOf(DataClass.DE),
        )
        val gateway = FakeGateway()

        val outcome = useCase(gateway, FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key,
            listOf(DataClass.CE, DataClass.DE),
            installFirst = false,
            restoreObb = false,
        )

        // Positively first: an empty map satisfies every equality below if the run never reached the
        // loop, and a restore that failed early is exactly how that happens.
        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertEquals(mapOf(DataClass.CE to true, DataClass.DE to false), gateway.extractCompressed)
    }

    @Test
    fun `the app is force-stopped before the first destructive call and once more at the end`() = runTest {
        // Twice, not per class: §8.3 steps 2 and 5. The second one is there because a broadcast can
        // wake the app mid-restore, and an app running on top of half-replaced data writes over it.
        val (header, source) = archive(listOf(DataClass.CE))

        useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertEquals(2, calls.count { it == "force-stop" })
        assertEquals("force-stop", calls.first())
        assertEquals("force-stop", calls.last())
    }

    @Test
    fun `the breadcrumb is written before the first destructive call and cleared on success`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertEquals(listOf("write", "clear"), crumbs.history)
        assertNull(crumbs.current)
    }

    @Test
    fun `a failure leaves the breadcrumb in place`() = runTest {
        // This is the whole point of §8.5. Clearing on failure converts "the restore of X was
        // interrupted and its data may be incomplete" into silence, and the user finds out when the
        // app crashes.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(failOn = "swap:ce"), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertNotNull(crumbs.current)
        assertFalse(crumbs.history.toString(), crumbs.history.contains("clear"))
    }

    @Test
    fun `a member that fails integrity leaves its class root untouched`() = runTest {
        // The ordering that matters most: decrypt fully, *then* extract, *then* swap. A corrupt
        // archive discovered after the swap has already deleted the data it was replacing.
        val (header, source) = archive(listOf(DataClass.CE))
        val corrupted = FakeSource(
            source.entryNames().associateWith { name ->
                source.openEntry(name)!!.readBytes().also { if (name.endsWith(".enc")) it[it.size - 1]++ }
            }
        )

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            corrupted, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertFalse(calls.toString(), calls.any { it.startsWith("extract") || it.startsWith("swap") })
    }

    @Test
    fun `a member the container does not hold is a failure, not a silent skip`() = runTest {
        val (header, _) = archive(listOf(DataClass.CE))
        val empty = FakeSource(emptyMap())

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            empty, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        val reason = (outcome as ArchiveRestoreOutcome.Failed).reason
        assertTrue(reason, reason.contains(DataClass.CE.memberName(compressed = true)))
    }

    @Test
    fun `install-first verifies the complete plan before breadcrumb and install`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls)
        val crumbs = RecordingBreadcrumbs(calls = calls)
        val verifier = FakeVerifier(calls = calls)

        val outcome = useCase(
            FakeGateway(),
            installer,
            crumbs,
            verifier = verifier,
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertEquals(listOf("base.apk", "split.apk"), installer.installSet)
        assertTrue(calls.indexOf("verify") < calls.indexOf("breadcrumb"))
        assertTrue(calls.indexOf("verify") < calls.indexOf("install"))
    }

    @Test
    fun `bundle identity refusal happens before breadcrumb install or data writes`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs(calls = calls)

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(calls = calls),
            crumbs,
            verifier = FakeVerifier(ArchiveBundleVerification.Refused, calls),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(listOf("verify"), calls)
        assertNull(crumbs.current)
    }

    @Test
    fun `install-first installs before any data call`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
        )

        // "install came first" is also true of a run that installed and then failed, so the data
        // calls are asserted too — otherwise the ordering is pinned over an empty tail.
        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertEquals("install", calls.first())
        assertTrue(calls.toString(), calls.contains("swap:${DataClass.CE.id}"))
    }

    @Test
    fun `install-first forwards the complete execution context`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls)
        val execution = PrivilegeExecutionContext(
            lane = PrivilegeExecutionLane.ARCHIVE,
            commandClass = PrivilegeCommandClass("archive.restore"),
            packageName = header.packageName,
            workRequestId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        )

        useCase(FakeGateway(), installer, RecordingBreadcrumbs())(
            source = source,
            header = header,
            key = key,
            classes = listOf(DataClass.CE),
            installFirst = true,
            restoreObb = false,
            execution = execution,
        )

        assertSame(execution, installer.installExecution)
    }

    @Test
    fun `an unconfirmed install writes no data and retains its interruption breadcrumb`() = runTest {
        // A timeout does not prove PackageInstaller stopped; keep recovery evidence even though
        // this restore has not started replacing app data.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Unconfirmed, calls = calls),
            crumbs,
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(listOf("install"), calls)
        assertEquals(header.packageName, crumbs.current?.packageName)
    }

    @Test
    fun `an install-first restore records that it started before it installs anything`() = runTest {
        // §8.5's window, and the reason this is an ordering assertion rather than a presence one:
        // both orders leave the same breadcrumb behind on a restore that completes. The case that
        // separates them is the one no test can run — the process is killed between the install
        // returning and the marker being written — and on that path the user is left holding a
        // freshly installed app with no data in it while nothing anywhere says a restore was
        // interrupted. The marker has to be on disk before the irreversible step, not after it.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs(calls = calls)

        useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
        )

        assertTrue(
            "the breadcrumb must be written before the install, not after it: $calls",
            calls.indexOf("breadcrumb") in 0..<calls.indexOf("install"),
        )
    }

    @Test
    fun `a restore that is not install-first still writes the breadcrumb exactly once`() = runTest {
        // The other half of making the write idempotent. The install branch is skipped entirely here,
        // so the marker goes down at the first class swap — and it must go down once, because a
        // second write would restamp `startedAt` and make an interrupted restore look newer than it is.
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE))
        val crumbs = RecordingBreadcrumbs()

        useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE, DataClass.DE),
            installFirst = false, restoreObb = false,
        )

        assertEquals(listOf("write", "clear"), crumbs.history)
    }

    @Test
    fun `an install that outright failed leaves no breadcrumb either`() = runTest {
        // The marker now goes down *before* the install, so every pre-data failure has to take it
        // back off. Without that, a refused install would announce an interrupted restore on the next
        // launch over a device in exactly the state it started in.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Failed("no room on device"), calls = calls),
            crumbs,
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertNull(crumbs.current)
        assertEquals(listOf("write", "clear"), crumbs.history)
    }

    @Test
    fun `a signer that does not match leaves no breadcrumb`() = runTest {
        // Same rule, the other pre-data exit: an install landed, but no data was ever written and the
        // job returns a reason the user is shown. §8.5 answers for restores that never returned.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(signer = "00".repeat(32)),
            FakeInstaller(calls = calls),
            crumbs,
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertNull(crumbs.current)
    }

    @Test
    fun `a restore that never marked itself does not clear another app's breadcrumb`() = runTest {
        // The store holds one breadcrumb for the whole device. This restore fails before it reaches
        // its own irreversible step, so it has nothing to take back — and an unguarded clear here
        // would delete the record of a *different* app's genuinely interrupted restore, silencing the
        // §8.5 notice for an app this run never touched.
        val (header, source) = archive(listOf(DataClass.CE))
        val other = ArchiveBreadcrumb("com.example.other", "Other", startedAt = 1L)
        val crumbs = RecordingBreadcrumbs().apply { current = other }

        val outcome = useCase(FakeGateway(uid = null), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(other, crumbs.current)
    }

    @Test
    fun `an unconfirmed install is not reported as a failed one`() = runTest {
        // `session.commit()` is fire-and-forget, so an install Thor could not confirm may well have
        // succeeded. The reason must say that and not "the app could not be installed", or the user
        // is told a false thing about a package that may be sitting on their device.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Unconfirmed, calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false, appLabel = "Example")

        val reason = (outcome as ArchiveRestoreOutcome.Failed).reason
        assertTrue(reason, reason.contains("could not confirm"))
        assertTrue(reason, reason.contains("Example"))
    }

    @Test
    fun `a failed install reports the platform's own words`() = runTest {
        // The reason on `Failed` is the message the install path put on the bus. Replacing it with a
        // flat sentence throws away the only actionable thing the user will ever see.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(
                outcome = ArchiveInstallOutcome.Failed("INSTALL_FAILED_VERSION_DOWNGRADE"),
                calls = calls
            ),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertEquals(
            "INSTALL_FAILED_VERSION_DOWNGRADE",
            (outcome as ArchiveRestoreOutcome.Failed).reason,
        )
    }

    @Test
    fun `an install that landed without its game data still restores the data, and warns`() =
        runTest {
            // The fourth outcome, added after this task's brief was written. The package is installed and
        // current — only its expansions are missing — so stopping here would leave the user with an
        // installed, empty app and no path forward. The warning has to survive, because a game whose
        // expansions are missing starts and then crashes.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(
                outcome = ArchiveInstallOutcome.InstalledWithoutGameData("no room for the expansions"),
                calls = calls,
            ),
            crumbs,
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(listOf(DataClass.CE), completed.classesRestored)
        assertTrue(
            completed.warnings.toString(),
            completed.warnings.any { it.contains("no room for the expansions") },
        )
        assertTrue(calls.toString(), calls.contains("swap:ce"))
        assertNull(crumbs.current)
    }

    @Test
    fun `authenticated bundle is staged privately while data tar uses shell staging`() = runTest {
        val gateway = FakeGateway()
        val installer = FakeInstaller(calls = calls)
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(gateway, installer, RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertEquals(listOf("private-0-$THORBAK_BUNDLE_ENTRY"), gateway.privateStagedFiles.map(File::getName))
        assertEquals(installer.installedBundle, gateway.privateStagedFiles.single())
        assertTrue(
            gateway.stagedFiles.map(File::getName).toString(),
            gateway.stagedFiles.none { it.name.endsWith(THORBAK_BUNDLE_ENTRY) },
        )
        assertTrue(
            gateway.stagedFiles.map(File::getName).toString(),
            gateway.stagedFiles.any { it.name.endsWith("restore-ce.tar") },
        )
    }

    @Test
    fun `a signer mismatch after the install stops the restore`() = runTest {
        // The gate (Task 11) cannot check an absent app's signer, so this is the only place that check
        // can happen for an install-first restore. Without it, "app not installed" is a hole straight
        // through the one refusal §8.1 allows no override for.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(signer = "CD".repeat(32)),
            FakeInstaller(calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertFalse(calls.toString(), calls.any { it.startsWith("swap") })
    }

    @Test
    fun `an unreadable signer after the install stops the restore`() = runTest {
        // Null is "the question could not be answered", never "it matches". Reading it as a pass is
        // the same defect `installLanded` refuses on the stamp.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(signer = null),
            FakeInstaller(calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(listOf("install"), calls)
    }

    @Test
    fun `data-only restore revalidates a replaced package signer inside the lease before mutation`() = runTest {
        // The worker's gate saw the expected signer before this use case acquired its package lease.
        // A replacement in that gap must be caught here, before force-stop, extraction, or swap.
        val (header, source) = archive(listOf(DataClass.CE), withBundle = false)
        val gateway = FakeGateway(signer = "cd".repeat(32))

        val outcome = useCase(
            gateway,
            FakeInstaller(calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(1, gateway.signerReads)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `an unreadable uid stops the restore before anything is force-stopped`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(FakeGateway(uid = null), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `the staged tar of one class is gone before the next is decrypted`() = runTest {
        // Peak disk is one class, same invariant the backup side holds. A `finally` folded up into the
        // outer `try` breaks this and only this.
        val gateway = FakeGateway()
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE, DataClass.EXTERNAL_DATA))

        useCase(gateway, FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key,
            listOf(DataClass.CE, DataClass.DE, DataClass.EXTERNAL_DATA),
            installFirst = false,
            restoreObb = false,
        )

        // Checked at each hand-out, not only at the end: an end-of-run check alone survives moving
        // the deletion out of the loop, which is exactly the edit this pins.
        assertEquals(emptyList<String>(), gateway.liveAtHandout)
        assertEquals(
            emptyList<File>(),
            gateway.stagedFiles.filter { it.exists() && it.length() > 0L },
        )
    }

    @Test
    fun `a failed restore leaves no staged bundle behind`() = runTest {
        // The bundle is the app's whole download. Leaking one copy of it into Thor's internal cache
        // per failed restore is the same defect the per-class `finally` exists to prevent, one level
        // up.
        val gateway = FakeGateway()
        val (header, source) = archive(listOf(DataClass.CE))

        useCase(
            gateway,
            FakeInstaller(outcome = ArchiveInstallOutcome.Failed("nope"), calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertEquals(
            emptyList<File>(),
            gateway.stagedFiles.filter { it.exists() && it.length() > 0L },
        )
    }

    @Test
    fun `an archive whose bundle entry is missing fails before anything is destroyed`() = runTest {
        // The header's `appBundle` is a claim; the container is the authority. A header that promises
        // a bundle the zip does not hold must not reach the installer with an empty file.
        val (header, _) = archive(listOf(DataClass.CE))
        val noBundle = FakeSource(
            header.members.associate { it.fileName to ByteArray(0) }
        )

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            noBundle, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
        )

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertEquals("this backup could not be authenticated and was not restored", failed.reason)
        assertFalse(failed.reason.contains(THORBAK_BUNDLE_ENTRY))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a container that throws while opening the bundle fails as an outcome, not as a throw`() =
        runTest {
            // A truncated `.thorbak` makes `openEntry` throw rather than answer null. The decrypt's
            // catch was widened for exactly this reason; the bundle path needs the same, or the worker
            // gets a raw `IOException` where the contract promises an `ArchiveRestoreOutcome`.
            val (header, source) = archive(listOf(DataClass.CE))
            val truncated = object : ArchiveSource by source {
                override fun openEntry(name: String): InputStream? =
                    if (name == THORBAK_BUNDLE_ENTRY) throw IOException("unexpected end of stream")
                    else source.openEntry(name)
            }

            val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
                truncated, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
            )

            val failed = outcome as ArchiveRestoreOutcome.Failed
            assertEquals("this backup could not be authenticated and was not restored", failed.reason)
            assertFalse(failed.reason.contains("unexpected end of stream"))
            assertEquals(emptyList<String>(), calls)
        }

    @Test
    fun `previous unresolved OBB placement refuses before any mutation or breadcrumb change`() = runTest {
        for (withBundle in listOf(true, false)) {
            val (header, source) = archive(listOf(DataClass.CE), withBundle = withBundle)
            val gateway = FakeGateway()
            val installer = FakeInstaller(calls = calls, unresolvedObb = true)
            val previous = ArchiveBreadcrumb("com.example.other", "Other", startedAt = 1L)
            val crumbs = RecordingBreadcrumbs().apply { current = previous }

            val outcome = useCase(gateway, installer, crumbs)(
                source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
            )

            val failed = outcome as ArchiveRestoreOutcome.Failed
            assertEquals("Thor could not confirm an earlier game data copy finished, so this restore was not started", failed.reason)
            assertTrue(failed.classesRestored.isEmpty())
            assertNull(failed.classPossiblyCleared)
            assertEquals(listOf(header.packageName), installer.obbPreflightPackages)
            assertTrue(calls.toString(), calls.isEmpty())
            assertTrue(crumbs.history.toString(), crumbs.history.isEmpty())
            assertSame(previous, crumbs.current)
            assertTrue(gateway.stagedFiles.isEmpty())
            assertEquals(if (withBundle) 1 else 0, gateway.privateStagedFiles.size)
            assertTrue(gateway.privateStagedFiles.none { it.exists() })
        }
    }

    @Test
    fun `OBB preflight permits normal restore when no previous writer is unresolved`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls)
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), installer, crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(listOf(header.packageName), installer.obbPreflightPackages)
        assertEquals(listOf(DataClass.CE), completed.classesRestored)
        assertEquals(ObbPlacement.Placed(2), completed.obb)
        assertTrue(calls.contains("swap:ce"))
        assertEquals(listOf("write", "clear"), crumbs.history)
    }

    @Test
    fun `disabling OBB restore skips the previous-writer preflight`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls, unresolvedObb = true)

        val outcome = useCase(FakeGateway(), installer, RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertTrue(installer.obbPreflightPackages.isEmpty())
        assertEquals(listOf(DataClass.CE), completed.classesRestored)
        assertNull(completed.obb)
        assertFalse(calls.contains("obb"))
    }

    @Test
    fun `install-first leaves OBB preflight and placement to the installer`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls, unresolvedObb = true)

        val outcome = useCase(FakeGateway(), installer, RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = true,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertTrue(installer.obbPreflightPackages.isEmpty())
        assertEquals("install", calls.first())
        assertTrue(calls.contains("swap:ce"))
        assertFalse(calls.contains("obb"))
    }

    @Test
    fun `uncertainty from this OBB attempt still throws and keeps the interruption breadcrumb`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val failure = ObbPlacementUnresolved(header.packageName)
        val installer = FakeInstaller(calls = calls, placementFailure = failure)
        val crumbs = RecordingBreadcrumbs()

        val thrown = runCatching {
            useCase(FakeGateway(), installer, crumbs)(
                source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
            )
        }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf(header.packageName), installer.obbPreflightPackages)
        assertTrue(calls.contains("swap:ce"))
        assertEquals("obb", calls.last())
        assertEquals(listOf("write"), crumbs.history)
        assertEquals(header.packageName, crumbs.current?.packageName)
    }

    @Test
    fun `OBB is placed for an already-installed app when asked`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
        )

        assertTrue(calls.toString(), calls.contains("obb"))
        assertEquals(ObbPlacement.Placed(2), (outcome as ArchiveRestoreOutcome.Completed).obb)
    }

    @Test
    fun `OBB restore forwards the complete execution context and provenance`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(calls = calls)
        val observer = object : RootExecutionObserver {
            override suspend fun onOutcome(outcome: RootJobOutcome) = Unit
        }
        val execution = PrivilegeExecutionContext(
            lane = PrivilegeExecutionLane.ARCHIVE,
            commandClass = PrivilegeCommandClass("archive.restore"),
            packageName = header.packageName,
            workRequestId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
            sweepRequestId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
            commandTimeout = 2.minutes,
            rootExecutionObserver = observer,
        )
        execution.provenance.recordDegradedRootFallback()

        val outcome = useCase(FakeGateway(), installer, RecordingBreadcrumbs())(
            source = source,
            header = header,
            key = key,
            classes = listOf(DataClass.CE),
            installFirst = false,
            restoreObb = true,
            execution = execution,
        )

        assertEquals(ObbPlacement.Placed(2), (outcome as ArchiveRestoreOutcome.Completed).obb)
        assertSame(execution, installer.obbExecution)
        assertSame(execution.provenance, installer.obbExecution?.provenance)
        assertTrue(installer.obbExecution!!.provenance.usedDegradedRootFallback)
        assertSame(observer, installer.obbExecution?.rootExecutionObserver)
    }

    @Test
    fun `OBB is not placed twice after an install`() = runTest {
        // The install path places the bundle's expansions itself. Doing it again would re-copy every
        // gigabyte for no change.
        val (header, source) = archive(listOf(DataClass.CE))

        useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = true,
        )

        assertFalse(calls.toString(), calls.contains("obb"))
    }

    @Test
    fun `a failed OBB placement is a warning, not a failed restore`() = runTest {
        // The data landed. Reporting the whole restore as failed would send the user to try it again,
        // which destroys and rewrites the data that is already correct.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(placement = ObbPlacement.Failed("no space"), calls = calls),
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true)

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertTrue(completed.warnings.toString(), completed.warnings.any { it.contains("no space") })
    }

    @Test
    fun `the OBB branch still force-stops and clears the breadcrumb`() = runTest {
        // Its own return path, so §8.3 steps 5 and 6 have to be repeated on it. They were not, once.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
        )

        assertEquals(2, calls.count { it == "force-stop" })
        assertEquals("force-stop", calls.last())
        assertNull(crumbs.current)
    }

    // "A failure reports the classes that did land" lives with the four guard fixtures at the foot
    // of this file, as `a swap that fails names the class whose data may be gone` — one fixture, and
    // both halves of what that failure has to report, rather than two tests over the same setup.

    @Test
    fun `a class the archive does not hold is a failure that keeps the breadcrumb`() = runTest {
        // Reached only when a caller asks for a class the header never recorded. It happens after the
        // breadcrumb is written, so it must take the same exit as any other mid-run failure.
        val (header, source) = archive(listOf(DataClass.CE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE, DataClass.DE), installFirst = false, restoreObb = false,
        )

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertTrue(failed.reason, failed.reason.contains(DataClass.DE.id))
        assertEquals(listOf(DataClass.CE), failed.classesRestored)
        assertNotNull(crumbs.current)
    }

    @Test
    fun `a cancellation between the decrypt and the destructive call stops the restore`() = runTest {
        // The decrypt is the one long stretch of this use case with no suspension point in it, so a
        // cancellation arriving during it is not observed by anything downstream on its own — a
        // `withContext` onto the dispatcher the caller is already on resumes undispatched and does not
        // check. Without the explicit checkpoint, a cancelled restore goes on to replace the class
        // root anyway.
        val (header, source) = archive(listOf(DataClass.CE))
        val job = Job()
        val gateway = FakeGateway(onStagingFile = { job.cancel() })
        val crumbs = RecordingBreadcrumbs()

        val thrown = runCatching {
            withContext(job) {
                useCase(gateway, FakeInstaller(calls = calls), crumbs)(
                    source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false,
                )
            }
        }.exceptionOrNull()

        assertTrue(thrown.toString(), thrown is CancellationException)
        assertFalse(calls.toString(), calls.any { it.startsWith("extract") || it.startsWith("swap") })
        // An interrupted restore is exactly what §8.5's breadcrumb is for; a cancellation must not
        // clear it.
        assertNotNull(crumbs.current)
    }

    @Test
    fun `progress reports an unknown total until the first class lands`() = runTest {
        // The byte counter only moves when a *whole class* lands, so before the first one does,
        // nothing has been measured: that is `total = 0` — an indeterminate bar — not a literal 0 %,
        // which through a multi-gigabyte decrypt is indistinguishable from a stalled job. Asserted on
        // `total` rather than on `percent`, because a *genuine* integer zero later (a 1 KB class out
        // of 10 GB) is a known zero and is allowed.
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE))
        val seen = mutableListOf<ThorJobProgress>()

        useCase(FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE, DataClass.DE),
            installFirst = false, restoreObb = false,
            onProgress = { seen += it },
        )

        assertTrue(seen.isNotEmpty())
        assertEquals(0L, seen.first().total)
        // And it stops being unknown once a class has landed — `total = 0` forever would be the same
        // defect from the other side. Pinned to a RESTORING emission on purpose: the FINISHING one at
        // the end always carries the full total, so an `any {}` over every stage would pass even if
        // the bar stayed indeterminate for the whole restore.
        assertTrue(
            seen.toString(),
            seen.drop(1).any { it.stage == ThorJobStage.RESTORING && it.total > 0L },
        )
    }

    @Test
    fun `a cache that cannot be written fails with the classes that did land`() = runTest {
        // Running out of room in Thor's internal cache is *the* expected failure for a multi-gigabyte
        // restore, and an `IOException` is not an `ArchiveIntegrityException`. Letting it escape as a
        // throw takes `classesRestored` with it — and "CE is already replaced" is the whole difference
        // between a message the user can act on and one they cannot.
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE))
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(unwritableStaging = "restore-${DataClass.DE.id}.tar"),
            FakeInstaller(calls = calls),
            crumbs,
        )(
            source, header, key,
            listOf(DataClass.CE, DataClass.DE),
            installFirst = false,
            restoreObb = false,
        )

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertEquals(listOf(DataClass.CE), failed.classesRestored)
        assertTrue(failed.reason, failed.reason.contains(DataClass.DE.id))
        // CE was replaced before DE's decrypt died, so this is an interrupted restore.
        assertNotNull(crumbs.current)
    }

    @Test
    fun `a data-only archive asked for game data restores the data and warns`() = runTest {
        // "Restore game data" left on over a backup that holds no `.xapk` is not a failure to place —
        // there is nothing to place. Failing here wrote no data at all and told the user the bundle
        // "could not be read" about an archive that never claimed to have one.
        val (header, source) = archive(listOf(DataClass.CE), withBundle = false)
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = true,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(listOf(DataClass.CE), completed.classesRestored)
        assertTrue(completed.warnings.toString(), completed.warnings.any { it.contains("no game data") })
        assertFalse(calls.toString(), calls.contains("obb"))
        assertNull(completed.obb)
        assertNull(crumbs.current)
    }

    @Test
    fun `a breadcrumb that could not be written is a warning, not a silent restore`() = runTest {
        // The restore still runs — refusing it would mean a flag file's failure costs the user their
        // data restore — but §8.5's notice is now unavailable, and saying so is the only way the user
        // learns that an interruption from here on would have gone unreported.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(calls = calls),
            RecordingBreadcrumbs(writes = false),
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false)

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(listOf(DataClass.CE), completed.classesRestored)
        assertTrue(
            completed.warnings.toString(),
            completed.warnings.any { it.contains("interrupted") },
        )
    }

    // --- the four gateway guards after the decrypt ----------------------------------------------
    // One fixture each. Three of them had none, and deleting all three left the suite green — which
    // is how a guard whose failure message contradicts the outcome it produces survives a review.

    @Test
    fun `an extraction that fails replaced nothing`() = runTest {
        // Extraction unpacks into the class root's staging directory, never over the live data, so
        // this failure is the last one that leaves the class exactly as the user left it. The swap
        // must not be reached, and nothing may be reported as at risk.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(failOn = "extract:ce"), FakeInstaller(calls = calls), RecordingBreadcrumbs()
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false)

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertTrue(failed.reason, failed.reason.contains("unpacked"))
        assertEquals(emptyList<DataClass>(), failed.classesRestored)
        assertNull(failed.classPossiblyCleared)
        assertFalse(calls.toString(), calls.any { it.startsWith("swap") })
    }

    @Test
    fun `a swap that fails names the class whose data may be gone`() = runTest {
        // The worst outcome this use case can produce, and the one the result type could not
        // describe: `swapStagedEntriesCommand` deletes the class root's entries and then moves the
        // staged ones in, so a non-zero exit spans "nothing was touched" and "the delete ran and the
        // move did not". Thor cannot tell which and cannot undo either — §8.3 has no undo rung — so
        // the one thing left is to name the class instead of reporting a plain failure over data
        // that may no longer exist.
        val (header, source) = archive(listOf(DataClass.CE, DataClass.DE))

        val outcome = useCase(
            FakeGateway(failOn = "swap:de"), FakeInstaller(calls = calls), RecordingBreadcrumbs()
        )(source, header, key, listOf(DataClass.CE, DataClass.DE), installFirst = false, restoreObb = false)

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertEquals(DataClass.DE, failed.classPossiblyCleared)
        // Not in `classesRestored`: it did not land. Both facts are needed, which is why they are
        // two fields — CE is replaced and DE may be neither replaced nor intact.
        assertEquals(listOf(DataClass.CE), failed.classesRestored)
        // The reason carries it too, because the reason is the part every consumer already shows.
        assertTrue(failed.reason, failed.reason.contains("cannot tell"))
    }

    @Test
    fun `a chown that fails still counts the class as restored`() = runTest {
        // `chownClass` runs *after* the swap: the class root already holds the archive's copy. The
        // KDoc on `classesRestored` says it lists the classes that did land, and excluding this one
        // contradicted that — leaving the user told a restore failed with no hint that their old
        // data is already gone from that class.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(failOn = "chown:ce"), FakeInstaller(calls = calls), RecordingBreadcrumbs()
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false)

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertTrue(failed.reason, failed.reason.contains("ownership"))
        assertEquals(listOf(DataClass.CE), failed.classesRestored)
        // Replaced, not "possibly cleared": the swap succeeded and the data is in place.
        assertNull(failed.classPossiblyCleared)
        assertFalse(calls.toString(), calls.contains("relabel:ce"))
    }

    @Test
    fun `a relabel that fails still counts the class as restored`() = runTest {
        // Same contract as the chown above, and the more likely of the two on a real device: a tree
        // with the right owner and the wrong SELinux context is the classic "restore said it worked
        // and the app crashes on launch".
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(failOn = "relabel:ce"), FakeInstaller(calls = calls), RecordingBreadcrumbs()
        )(source, header, key, listOf(DataClass.CE), installFirst = false, restoreObb = false)

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertTrue(failed.reason, failed.reason.contains("security labels"))
        assertEquals(listOf(DataClass.CE), failed.classesRestored)
        assertNull(failed.classPossiblyCleared)
    }

    @Test
    fun `an install-first restore says so when it places game data the user left out`() = runTest {
        // `installBundle` writes the bundle's OBB as part of the install; there is no install-first
        // path that honours "leave the game data out". The flag used to be dropped in silence behind
        // a checkbox the screen went on offering.
        val (header, source) = archive(listOf(DataClass.CE))

        val outcome = useCase(
            FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs()
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertTrue(
            completed.warnings.toString(),
            completed.warnings.any { it.contains("game data") },
        )
        // Placed by the install, not by the OBB branch, which install-first never enters.
        assertFalse(calls.toString(), calls.contains("obb"))
        assertNull(completed.obb)
    }

    @Test
    fun `an install-first restore over an archive with no game data says nothing about it`() =
        runTest {
            // The warning is about a flag that could not be honoured. An archive whose bundle holds
            // no `.obb` had nothing to leave out, so there is nothing to explain — a warning here
            // would be noise on the ordinary case.
            val (header, source) = archive(listOf(DataClass.CE))
            val noObb = header.copy(appBundle = header.appBundle!!.copy(obbCapture = "none", obbCount = 0))

            val outcome = useCase(
                FakeGateway(), FakeInstaller(calls = calls), RecordingBreadcrumbs()
            )(source, noObb, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

            val completed = outcome as ArchiveRestoreOutcome.Completed
            assertEquals(emptyList<String>(), completed.warnings)
        }

    @Test
    fun `new install rolls back exactly once on signer mismatch before any data swap`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val receipt = ArchiveRollbackReceipt(header.packageName, 2_000L)
        val installer = FakeInstaller(calls = calls, rollbackReceipt = receipt)

        val outcome = useCase(
            FakeGateway(signer = "CD".repeat(32)),
            installer,
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertEquals(listOf(receipt), installer.rollbackReceipts)
        assertEquals(1, calls.count { it == "rollback" })
        assertFalse(calls.toString(), calls.any { it.startsWith("swap") })
    }

    @Test
    fun `new install rolls back after each later restore failure`() = runTest {
        data class FailureCase(val name: String, val gateway: FakeGateway)
        val cases = listOf(
            FailureCase("uid", FakeGateway(uid = null)),
            FailureCase("extract", FakeGateway(failOn = "extract:ce")),
            FailureCase("swap", FakeGateway(failOn = "swap:ce")),
            FailureCase("ownership", FakeGateway(failOn = "chown:ce")),
            FailureCase("restorecon", FakeGateway(failOn = "relabel:ce")),
        )

        cases.forEachIndexed { index, case ->
            calls.clear()
            val (header, source) = archive(listOf(DataClass.CE))
            val receipt = ArchiveRollbackReceipt(header.packageName, 2_000L + index)
            val installer = FakeInstaller(calls = calls, rollbackReceipt = receipt)

            val outcome = useCase(case.gateway, installer, RecordingBreadcrumbs())(
                source,
                header,
                key,
                listOf(DataClass.CE),
                installFirst = true,
                restoreObb = false,
            )

            assertTrue("${case.name}: $outcome", outcome is ArchiveRestoreOutcome.Failed)
            assertEquals(case.name, listOf(receipt), installer.rollbackReceipts)
            assertEquals(case.name, 1, calls.count { it == "rollback" })
        }
    }

    @Test
    fun `rollback failure keeps the primary reason and adds only a generic warning`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val primary = "the installed app is not signed by the key this archive was made from"
        val installer = FakeInstaller(
            calls = calls,
            rollbackReceipt = ArchiveRollbackReceipt(header.packageName, 2_000L),
            rollbackOutcome = ArchiveRollbackOutcome.FAILED,
        )

        val outcome = useCase(
            FakeGateway(signer = "CD".repeat(32)),
            installer,
            RecordingBreadcrumbs(),
        )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)

        val reason = (outcome as ArchiveRestoreOutcome.Failed).reason
        assertTrue(reason, reason.startsWith(primary))
        assertTrue(reason, reason.contains("could not safely remove"))
        assertTrue(reason.length <= primary.length + 80)
        assertFalse(reason, reason.contains(header.packageName))
        assertFalse(reason, reason.contains("2000"))
    }

    @Test
    fun `cancellation after a new install rolls back and rethrows the original cancellation`() = runTest {
        val job = Job()
        val (header, source) = archive(listOf(DataClass.CE))
        val receipt = ArchiveRollbackReceipt(header.packageName, 2_000L)
        val installer = FakeInstaller(calls = calls, rollbackReceipt = receipt)
        val crumbs = RecordingBreadcrumbs()

        val thrown = runCatching {
            withContext(job) {
                useCase(
                    FakeGateway(onStagingFile = { job.cancel() }),
                    installer,
                    crumbs,
                )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)
            }
        }.exceptionOrNull()

        assertTrue(thrown.toString(), thrown is CancellationException)
        assertEquals(listOf(receipt), installer.rollbackReceipts)
        assertNotNull(crumbs.current)
    }

    @Test
    fun `unexpected failure after a new install rolls back and preserves the original throwable`() = runTest {
        val failure = ShellLaneUnavailable(PrivilegeExecutionLane.ARCHIVE)
        val (header, source) = archive(listOf(DataClass.CE))
        val receipt = ArchiveRollbackReceipt(header.packageName, 2_000L)
        val installer = FakeInstaller(calls = calls, rollbackReceipt = receipt)

        val thrown = runCatching {
            useCase(
                FakeGateway(beforeExtract = { throw failure }),
                installer,
                RecordingBreadcrumbs(),
            )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)
        }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf(receipt), installer.rollbackReceipts)
        assertEquals(1, calls.count { it == "rollback" })
    }

    @Test
    fun `rollback completes inside the outer lease and the lease releases afterwards`() = runTest {
        val coordinator = DefaultPackageOperationCoordinator()
        val enteredRollback = CompletableDeferred<Unit>()
        val releaseRollback = CompletableDeferred<Unit>()
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(
            calls = calls,
            rollbackReceipt = ArchiveRollbackReceipt(header.packageName, 2_000L),
            beforeRollback = {
                enteredRollback.complete(Unit)
                releaseRollback.await()
            },
        )
        val restore = async {
            useCase(
                FakeGateway(signer = "CD".repeat(32)),
                installer,
                RecordingBreadcrumbs(),
                coordinator,
            )(source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false)
        }
        enteredRollback.await()

        val mutations = ManageAppUseCase(FakeSystemRepository(), coordinator)
        val duringRollback = mutations.forceStop(header.packageName)
        releaseRollback.complete(Unit)
        val outcome = restore.await()
        val afterRollback = mutations.forceStop(header.packageName)

        val busy = duringRollback.exceptionOrNull()
        assertTrue(busy.toString(), busy is PackageOperationBusy)
        assertEquals(PackageOperationOwner.ARCHIVE_RESTORE, (busy as PackageOperationBusy).owner)
        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertTrue(afterRollback.toString(), afterRollback.isSuccess)
        assertEquals(1, calls.count { it == "rollback" })
    }

    @Test
    fun `successful restore discards rollback authority without uninstalling`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE))
        val installer = FakeInstaller(
            calls = calls,
            rollbackReceipt = ArchiveRollbackReceipt(header.packageName, 2_000L),
        )

        val outcome = useCase(FakeGateway(), installer, RecordingBreadcrumbs())(
            source, header, key, listOf(DataClass.CE), installFirst = true, restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
        assertTrue(installer.rollbackReceipts.isEmpty())
        assertFalse(calls.toString(), calls.contains("rollback"))
    }

    @Test
    fun `restore owns one package lease while an archive phase is blocked`() = runTest {
        val coordinator = DefaultPackageOperationCoordinator()
        val enteredExtract = CompletableDeferred<Unit>()
        val releaseExtract = CompletableDeferred<Unit>()
        val (header, source) = archive(listOf(DataClass.CE))
        val restore = async {
            useCase(
                FakeGateway(
                    beforeExtract = {
                        enteredExtract.complete(Unit)
                        releaseExtract.await()
                    },
                ),
                FakeInstaller(calls = calls),
                RecordingBreadcrumbs(),
                coordinator,
            )(
                source,
                header,
                key,
                listOf(DataClass.CE),
                installFirst = false,
                restoreObb = false,
            )
        }
        enteredExtract.await()

        val mutations = ManageAppUseCase(FakeSystemRepository(), coordinator)
        val samePackage = mutations.forceStop("com.example.app")
        val otherPackage = mutations.forceStop("com.example.other")
        releaseExtract.complete(Unit)
        val outcome = restore.await()

        val busy = samePackage.exceptionOrNull()
        assertTrue(busy.toString(), busy is PackageOperationBusy)
        assertEquals(PackageOperationOwner.ARCHIVE_RESTORE, (busy as PackageOperationBusy).owner)
        assertTrue(otherPackage.toString(), otherPackage.isSuccess)
        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Completed)
    }

    @Test
    fun `restore preserves a typed archive failure and releases its package lease`() = runTest {
        val coordinator = DefaultPackageOperationCoordinator()
        val failure = ShellLaneUnavailable(PrivilegeExecutionLane.ARCHIVE)
        val (header, source) = archive(listOf(DataClass.CE))

        val thrown = runCatching {
            useCase(
                FakeGateway(beforeExtract = { throw failure }),
                FakeInstaller(calls = calls),
                RecordingBreadcrumbs(),
                coordinator,
            )(
                source,
                header,
                key,
                listOf(DataClass.CE),
                installFirst = false,
                restoreObb = false,
            )
        }.exceptionOrNull()

        assertSame(failure, thrown)
        val mutation = ManageAppUseCase(FakeSystemRepository(), coordinator)
            .forceStop("com.example.app")
        assertTrue(mutation.toString(), mutation.isSuccess)
    }

    @Test
    fun `restore fails closed when classes are empty without installFirst or installBundleOnly`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = false,
            restoreObb = false,
        )

        assertTrue(outcome.toString(), outcome is ArchiveRestoreOutcome.Failed)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `restore with installBundleOnly installs the bundle without touching app data`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = true,
            restoreObb = false,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(emptyList<DataClass>(), completed.classesRestored)
        assertEquals(listOf("install"), calls)
        assertNull(crumbs.current)
        assertEquals(listOf("write", "clear"), crumbs.history)
    }

    @Test
    fun `installer-only restore preserves another app's unacknowledged breadcrumb`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val other = ArchiveBreadcrumb("com.example.other", "Other App", startedAt = 42L)
        val crumbs = RecordingBreadcrumbs().apply { current = other }

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = true,
            restoreObb = false,
        )

        assertTrue(outcome is ArchiveRestoreOutcome.Completed)
        assertEquals("com.example.other", crumbs.current?.packageName)
        assertEquals("Other App", crumbs.current?.appLabel)
    }

    @Test
    fun `unconfirmed installer-only restore keeps its interruption breadcrumb`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val crumbs = RecordingBreadcrumbs()

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Unconfirmed, calls = calls),
            crumbs,
        )(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = true,
            restoreObb = false,
            appLabel = "Example",
        )

        assertTrue(outcome is ArchiveRestoreOutcome.Failed)
        assertEquals("com.example.app", crumbs.current?.packageName)
    }

    @Test
    fun `failed breadcrumb write does not clear another app's existing breadcrumb`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE), withBundle = false)
        val other = ArchiveBreadcrumb("com.example.other", "Other App", startedAt = 42L)
        val crumbs = RecordingBreadcrumbs(writes = false).apply { current = other }

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = listOf(DataClass.CE),
            installFirst = false,
            restoreObb = false,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals("com.example.other", crumbs.current?.packageName)
        assertEquals(listOf("write"), crumbs.history)
        assertTrue(completed.warnings.any { it.contains("could not record") })
    }

    @Test
    fun `unconfirmed installer-only restore preserves another app's existing breadcrumb`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val other = ArchiveBreadcrumb("com.example.other", "Other App", startedAt = 42L)
        val crumbs = RecordingBreadcrumbs().apply { current = other }

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Unconfirmed, calls = calls),
            crumbs,
        )(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = true,
            restoreObb = false,
        )

        val failed = outcome as ArchiveRestoreOutcome.Failed
        assertTrue(failed.unconfirmedInstall)
        assertTrue(failed.reason, failed.reason.contains("verify the installed app before trying again"))
        assertEquals("com.example.other", crumbs.current?.packageName)
        assertEquals(emptyList<String>(), crumbs.history)
    }

    @Test
    fun `unconfirmed empty-class installFirst preserves another app's existing breadcrumb`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val other = ArchiveBreadcrumb("com.example.other", "Other App", startedAt = 42L)
        val crumbs = RecordingBreadcrumbs().apply { current = other }

        val outcome = useCase(
            FakeGateway(),
            FakeInstaller(outcome = ArchiveInstallOutcome.Unconfirmed, calls = calls),
            crumbs,
        )(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = true,
            installBundleOnly = false,
            restoreObb = false,
        )

        assertTrue(outcome is ArchiveRestoreOutcome.Failed)
        assertEquals("com.example.other", crumbs.current?.packageName)
        assertEquals(emptyList<String>(), crumbs.history)
    }

    @Test
    fun `installer-only restore preserves same package's unresolved private-data breadcrumb`() = runTest {
        val (header, source) = archive(emptyList(), withBundle = true)
        val privateNotice = ArchiveBreadcrumb(
            packageName = "com.example.app",
            appLabel = "Example App",
            startedAt = 42L,
            includesPrivateData = true,
        )
        val crumbs = RecordingBreadcrumbs().apply { current = privateNotice }

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = emptyList(),
            installFirst = false,
            installBundleOnly = true,
            restoreObb = false,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(privateNotice, crumbs.current)
        assertEquals(emptyList<String>(), crumbs.history)
        assertTrue(completed.warnings.any { it.contains("private-data") })
    }

    @Test
    fun `failed foreign breadcrumb restore preserves prior notice reference and warns caller`() = runTest {
        val (header, source) = archive(listOf(DataClass.CE), withBundle = false)
        val other = ArchiveBreadcrumb("com.example.other", "Other App", startedAt = 42L)
        // First write (acquiring lock slot) succeeds; second write (restoring foreign notice) fails.
        val crumbs = RecordingBreadcrumbs(
            writeResponses = ArrayDeque(listOf(true, false)),
        ).apply { current = other }

        val outcome = useCase(FakeGateway(), FakeInstaller(calls = calls), crumbs)(
            source = source,
            header = header,
            key = key,
            classes = listOf(DataClass.CE),
            installFirst = false,
            restoreObb = false,
        )

        val completed = outcome as ArchiveRestoreOutcome.Completed
        assertEquals(listOf("write", "write"), crumbs.history)
        assertTrue(completed.warnings.any { it.contains("Other App") && it.contains("could not restore") })
    }

    private companion object {
        const val SIGNER = "AB"
    }
}
