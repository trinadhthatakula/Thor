// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.data.wanda.WandaConnection
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.R
import com.valhalla.thor.data.backup.DataArchiveCapabilityCache
import com.valhalla.thor.data.privilege.DefaultPackageOperationCoordinator
import com.valhalla.thor.data.gateway.DhizukuSystemGateway
import com.valhalla.thor.data.gateway.root.TestRootAdmission
import com.valhalla.thor.data.gateway.RootSystemGateway
import com.valhalla.thor.data.gateway.ShizukuSystemGateway
import com.valhalla.thor.data.gateway.root.RootCommand
import com.valhalla.thor.data.gateway.root.RootCommandExecutor
import com.valhalla.thor.data.gateway.root.RootCommandResult
import com.valhalla.thor.data.source.local.dhizuku.DhizukuReflector
import com.valhalla.thor.data.source.local.shizuku.ShizukuReflector
import com.valhalla.thor.data.source.local.shizuku.Shizuku as ShizukuHelper
import com.valhalla.thor.data.source.local.shizuku.ShizukuCommandResult
import com.valhalla.thor.data.util.ApksMetadataGenerator
import com.valhalla.thor.domain.InstallState
import com.valhalla.thor.domain.InstallerEventBus
import com.valhalla.thor.domain.model.BundleFormat
import com.valhalla.thor.domain.model.DataClass
import com.valhalla.thor.domain.model.DataClassSize
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.ObbFile
import com.valhalla.thor.domain.model.ObbProbe
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.PrivilegeExecutionLane
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.ShellCommandCancelled
import com.valhalla.thor.domain.model.ShellCommandTimedOut
import com.valhalla.thor.domain.model.ShellLaneBusy
import com.valhalla.thor.domain.model.ShellLaneDegraded
import com.valhalla.thor.domain.model.ShellTransportDied
import com.valhalla.thor.domain.model.StagedPackage
import com.valhalla.thor.domain.model.UserPreferences
import com.valhalla.thor.domain.repository.ArchiveInstallOutcome
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.presentation.FakePreferenceRepository
import com.valhalla.thor.presentation.FakePrivilegeStateProvider
import com.valhalla.thor.presentation.FakeStorageStatsProvider
import com.valhalla.thor.presentation.FakeSystemRepository
import com.valhalla.thor.presentation.userApp
import com.valhalla.thor.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PrivilegeExecutionProductionPathTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `SystemRepositoryImpl OBB probe keeps every execution failure identity`() = runTest {
        allExecutionFailures().forEach { failure ->
            val repository = systemRepository(failure)

            val caught = caught { repository.probeObb("com.example.game") }

            assertSame(failure, caught)
        }
    }

    @Test
    fun `SystemRepositoryImpl OBB probe keeps ordinary undetermined fallback`() = runTest {
        val repository = systemRepository(IllegalStateException("ordinary probe failure"))

        assertEquals(
            ObbProbe.Undetermined("ordinary probe failure"),
            repository.probeObb("com.example.game"),
        )
    }

    @Test
    fun `SystemRepositoryImpl measures private data through the archive lane`() = runTest {
        val executor = RecordingMeasureExecutor()
        val repository = systemRepository(executor)

        val size = repository.measureDataClass("com.example.private", DataClass.CE)

        assertEquals(DataClassSize.Empty, size)
        assertEquals(1, executor.commands.size)
        with(executor.commands.single().execution) {
            assertEquals(PrivilegeExecutionLane.ARCHIVE, lane)
            assertEquals(PrivilegeCommandClass("archive.measure"), commandClass)
            assertEquals("com.example.private", packageName)
            assertEquals(null, commandTimeout)
        }
    }

    @Test
    fun `capability probe cannot adopt a newer preferred provider before its state mirror updates`() = runTest {
        val preferences = FakePreferenceRepository(UserPreferences(preferredPrivilegeMode = PrivilegeMode.SHIZUKU))
        var rootCommands = 0
        val executor = object : RootCommandExecutor {
            override suspend fun execute(command: RootCommand): RootCommandResult {
                rootCommands++
                return RootCommandResult(0, listOf("THOR_OK"), emptyList())
            }
        }
        val repository = systemRepository(executor, preferences)
        val mirror = FakePrivilegeStateProvider(PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true))
        val cache = DataArchiveCapabilityCache(repository, mirror, TestRootAdmission())
        preferences.setPrivilegeMode(PrivilegeMode.ROOT)

        // The unavailable Shizuku transport stays unknown. Root's successful probe must not be
        // returned or cached as proof of the captured Shizuku provider's capability.
        assertTrue(runCatching { cache.isSupported() }.isFailure)
        assertEquals(0, rootCommands)
        assertEquals(PrivilegeMode.SHIZUKU, mirror.state.value.active)
        assertTrue(repository.probePrivateDataCapability(PrivilegeMode.ROOT))
        assertEquals(1, rootCommands)
    }

    @Test
    fun `AppBundleBuilderImpl OBB copy keeps every execution failure identity`() = runTest {
        allExecutionFailures().forEach { failure ->
            val system = FakeSystemRepository().apply {
                obbProbe = ObbProbe.Present(
                    listOf(ObbFile("main.1.com.example.game.obb", 1L)),
                    otherEntryCount = 0
                )
                shellCommandFailure = failure
            }
            val builder = bundleBuilder(system)

            val outcome = runCatching {
                builder.build(bundleApp(), "obb-copy", BundleFormat.XAPK).getOrThrow()
            }

            assertSame(failure, outcome.exceptionOrNull())
            assertEquals(1, system.calls.count { it.startsWith("executeShellCommand:") })
        }
    }

    @Test
    fun `AppBundleBuilderImpl OBB copy keeps ordinary null-copy fallback`() = runTest {
        val ordinary = IllegalStateException("ordinary OBB copy failure")
        val system = FakeSystemRepository().apply {
            obbProbe = ObbProbe.Present(
                listOf(ObbFile("main.1.com.example.game.obb", 1L)),
                otherEntryCount = 0
            )
            shellCommandFailure = ordinary
        }

        val outcome = bundleBuilder(system)
            .build(bundleApp(), "obb-copy-generic", BundleFormat.XAPK)

        assertFalse(outcome.isSuccess)
        assertNotSame(ordinary, outcome.exceptionOrNull())
        assertEquals(
            "this app's game data could not be read, so the .xapk would be incomplete",
            outcome.exceptionOrNull()?.message,
        )
    }

    @Test
    fun `AppBundleBuilderImpl root-copy fallback keeps every execution failure identity`() =
        runTest {
            allExecutionFailures().forEach { failure ->
                val system = FakeSystemRepository().apply { rootCopyFailure = failure }
                val builder = bundleBuilder(system)

                val outcome = runCatching {
                    builder.build(missingSourceApp(), "root-copy", BundleFormat.APK).getOrThrow()
                }

                assertSame(failure, outcome.exceptionOrNull())
                assertEquals(1, system.calls.count { it.startsWith("copyFileWithRoot:") })
            }
        }

    @Test
    fun `AppBundleBuilderImpl root-copy keeps ordinary false fallback`() = runTest {
        val ordinary = IllegalStateException("ordinary root copy failure")
        val system = FakeSystemRepository().apply { rootCopyFailure = ordinary }

        val outcome = bundleBuilder(system)
            .build(missingSourceApp(), "root-copy-generic", BundleFormat.APK)

        assertFalse(outcome.isSuccess)
        assertNotSame(ordinary, outcome.exceptionOrNull())
        assertEquals("Failed to copy base APK", outcome.exceptionOrNull()?.message)
    }

    @Test
    fun `InstallerRepositoryImpl root install keeps every execution failure identity`() = runTest {
        allExecutionFailures().forEach { failure ->
            val fixture = installerRepository(failure)

            val caught = caught {
                fixture.repository.installPackage(
                    staged = fixture.staged,
                    uri = Uri.fromFile(fixture.staged.file),
                    mode = InstallMode.ROOT,
                )
            }

            assertSame(failure, caught)
            assertEquals(1, fixture.executor.installCalls)
        }
    }

    @Test
    fun `production installer corroborates only actual shell success before publishing completion`() = runTest {
        for (result in listOf("success", "failure", "cancel")) {
            val trace = mutableListOf<String>()
            val preferences = FakePreferenceRepository()
            val bus = InstallerEventBus()
            val commands = object : RootCommandExecutor {
                override suspend fun execute(command: RootCommand): RootCommandResult {
                    trace += "installer:$result"
                    if (result == "cancel") throw CancellationException("installer cancelled")
                    return RootCommandResult(if (result == "success") 0 else 1, emptyList(), emptyList())
                }
            }
            val root = RootSystemGateway(context, commands, preferences, Dispatchers.Unconfined, TestRootAdmission()).also {
                it.userIdProvider = { 0 }
            }
            val repository = InstallerRepositoryImpl(
                context, bus, root, ShizukuReflector(context), preferences,
                ObbInstaller(context, FakeSystemRepository(), Dispatchers.Unconfined),
                DefaultPackageOperationCoordinator(), Dispatchers.Unconfined, Dispatchers.Unconfined,
            )
            val staged = StagedPackage(temporaryFolder.newFile("callback-$result.apk").apply { writeText("apk") }, "base.apk")
            val caught = runCatching {
                repository.installPackage(
                    staged, Uri.fromFile(staged.file), InstallMode.ROOT,
                    onInvocationStarted = { trace += "entry" },
                    onInstallSucceeded = {
                        assertEquals("installer:success", trace.last())
                        assertEquals(InstallState.Installing(0.5f), bus.latest)
                        trace += "corroborated"
                    },
                )
            }
            assertEquals(
                listOf("entry", "installer:$result") + if (result == "success") listOf("corroborated") else emptyList(),
                trace,
            )
            if (result == "cancel") assertTrue(caught.exceptionOrNull() is CancellationException)
            else assertTrue(caught.isSuccess)
        }
    }

    @Test
    fun `InstallerRepositoryImpl root install keeps ordinary error state`() = runTest {
        val ordinary = IllegalStateException("ordinary root install failure")
        val fixture = installerRepository(ordinary)

        fixture.repository.installPackage(
            staged = fixture.staged,
            uri = Uri.fromFile(fixture.staged.file),
            mode = InstallMode.ROOT,
        )

        assertEquals(
            InstallState.Error(UiText.DynamicString("ordinary root install failure")),
            fixture.bus.latest,
        )
        assertEquals(1, fixture.executor.installCalls)
    }

    @Test
    fun `unsupported low target bypass is refused before installer invocation`() = runTest {
        for (mode in listOf(InstallMode.NORMAL, InstallMode.DHIZUKU, InstallMode.EXTERNAL)) {
            val fixture = installerRepository(IllegalStateException("root must not run"))
            var invocationStarted = false

            fixture.repository.installPackage(
                staged = fixture.staged,
                uri = Uri.fromFile(fixture.staged.file),
                mode = mode,
                bypassLowTargetSdkBlock = true,
                onInvocationStarted = { invocationStarted = true },
            )

            assertFalse("$mode must not begin an install", invocationStarted)
            assertEquals(0, fixture.executor.installCalls)
            assertEquals(
                InstallState.Error(UiText.StringResource(R.string.legacy_install_unsupported)),
                fixture.bus.latest,
            )
        }
    }

    @Test
    @Config(sdk = [33])
    fun `pre Android 14 low target bypass is refused before root side effects`() = runTest {
        val fixture = installerRepository(IllegalStateException("root must not run"))
        var invocationStarted = false

        fixture.repository.installPackage(
            staged = fixture.staged,
            uri = Uri.fromFile(fixture.staged.file),
            mode = InstallMode.ROOT,
            bypassLowTargetSdkBlock = true,
            onInvocationStarted = { invocationStarted = true },
        )

        assertFalse(invocationStarted)
        assertEquals(0, fixture.executor.installCalls)
        assertEquals(
            InstallState.Error(UiText.StringResource(R.string.legacy_install_unsupported)),
            fixture.bus.latest,
        )
    }

    @Test
    fun `opted in Shizuku shell failure is terminal and keeps raw pm reason`() = runTest {
        val rawPmReason = "Failure [INSTALL_FAILED_DEPRECATED_SDK_VERSION: App package must target at least SDK 23]"
        var shellCalls = 0
        val fixture = installerRepository(
            failure = IllegalStateException("root must not run"),
            executeShizukuInstall = {
                shellCalls++
                ShizukuCommandResult(1, "", rawPmReason)
            },
        )

        fixture.repository.installPackage(
            staged = fixture.staged,
            uri = Uri.fromFile(fixture.staged.file),
            mode = InstallMode.SHIZUKU,
            bypassLowTargetSdkBlock = true,
        )

        assertEquals(1, shellCalls)
        assertEquals(0, fixture.executor.installCalls)
        assertEquals(InstallState.Error(UiText.DynamicString(rawPmReason)), fixture.bus.latest)
    }

    @Test
    fun `test-only Shizuku timeout with partial output leaves the install unconfirmed`() = runTest {
        var shellCalls = 0
        val fixture = installerRepository(
            failure = IllegalStateException("root must not run"),
            executeShizukuInstall = { command ->
                assertTrue(command.contains(" -t"))
                assertTrue(command.contains("pm install-commit"))
                shellCalls++
                ShizukuCommandResult(-1, "Writing APK", "", timedOut = true)
            },
        )

        val failure = caught {
            fixture.repository.installPackage(
                staged = fixture.staged,
                uri = Uri.fromFile(fixture.staged.file),
                mode = InstallMode.SHIZUKU,
                allowTestOnly = true,
            )
        }

        assertTrue(failure is InstallSessionUnresolved)
        assertEquals(1, shellCalls)
        assertEquals(0, fixture.executor.installCalls)
        assertFalse(fixture.bus.latest is InstallState.Error)
    }

    @Test
    fun `opted in root single APK uses the bypass-capable session route`() = runTest {
        val preferences = FakePreferenceRepository()
        val executor = SuccessfulRecordingExecutor()
        val root = RootSystemGateway(context, executor, preferences, Dispatchers.Unconfined, TestRootAdmission()).also {
            it.userIdProvider = { 0 }
        }
        val repository = InstallerRepositoryImpl(
            context = context,
            eventBus = InstallerEventBus(),
            rootGateway = root,
            shizukuReflector = ShizukuReflector(context),
            preferenceRepository = preferences,
            obbInstaller = ObbInstaller(context, FakeSystemRepository(), Dispatchers.Unconfined),
            packageOperationCoordinator = DefaultPackageOperationCoordinator(),
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
        )
        val staged = StagedPackage(
            temporaryFolder.newFile("root-bypass.apk").apply { writeText("apk") },
            "base.apk",
        )

        repository.installPackage(
            staged = staged,
            uri = Uri.fromFile(staged.file),
            mode = InstallMode.ROOT,
            bypassLowTargetSdkBlock = true,
        )

        val command = executor.commands.single().text
        assertEquals(1, Regex("--bypass-low-target-sdk-block").findAll(command).count())
        assertTrue(command.contains("pm install-create"))
    }

    @Test
    fun `AppArchiveInstallerImpl keeps every execution failure identity`() = runTest {
        allExecutionFailures().forEach { failure ->
            val fixture = archiveInstaller(failure)

            val caught = caught {
                fixture.installer.installBundle(
                    fixture.bundle,
                    "com.example.game",
                    listOf("base.apk"),
                    com.valhalla.thor.domain.model.PrivilegeExecutionContext(),
                )
            }

            assertSame(failure, caught)
            assertEquals(1, fixture.repository.calls)
        }
    }

    @Test
    fun `cancellation at installer dispatcher entry cannot roll back an unrelated install`() = runTest {
        val packageName = "com.example.concurrent"
        val entryDispatcher = QueuedDispatcher()
        val repository = EntryGatedInstallerRepository(entryDispatcher)
        val system = FakeSystemRepository()
        val shadowPackageManager = shadowOf(context.packageManager)
        shadowPackageManager.removePackage(packageName)
        val installer = AppArchiveInstallerImpl(
            context = context,
            installerRepository = repository,
            systemRepository = system,
            eventBus = InstallerEventBus(),
            obbInstaller = ObbInstaller(context, system, Dispatchers.Unconfined),
            privilegeState = FakePrivilegeStateProvider(
                PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true)
            ),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val bundle = temporaryFolder.newFile("cancel-gap.apk").apply { writeText("apk") }

        val restore = launch(start = CoroutineStart.UNDISPATCHED) {
            installer.installBundle(
                bundle = bundle,
                packageName = packageName,
                installSet = listOf("base.apk"),
                execution = com.valhalla.thor.domain.model.PrivilegeExecutionContext(),
            )
        }
        assertEquals(1, repository.calls)
        assertFalse(repository.invocationEntered)
        shadowPackageManager.installPackage(
            installedPackage(packageName, lastUpdateTime = 2_000L)
        )
        try {
            restore.cancel()
            entryDispatcher.runPending()
            restore.join()

            assertTrue("archive install cancellation must remain structured", restore.isCancelled)
            assertFalse("cancelled dispatcher entry must not invoke the installer", repository.invocationEntered)
            assertEquals(
                2_000L,
                context.packageManager.getPackageInfo(packageName, 0).lastUpdateTime,
            )
            assertFalse(
                "cancellation before installer entry must not roll back an unrelated install",
                system.calls.contains("uninstallApp:$packageName"),
            )
        } finally {
            shadowPackageManager.removePackage(packageName)
        }
    }

    @Test
    fun `cancellation during preflight retains external install after invocation entered`() = runTest {
        val packageName = "com.example.external.preflight"
        val entered = CompletableDeferred<Unit>()
        val preflight = CompletableDeferred<Unit>()
        var thorInstallCalls = 0
        val repository = object : InstallerRepository {
            override suspend fun installPackage(
                staged: StagedPackage,
                uri: Uri,
                mode: InstallMode,
                canDowngrade: Boolean,
                grantAllPermissions: Boolean?,
                execution: com.valhalla.thor.domain.model.PrivilegeExecutionContext,
                onInvocationStarted: () -> Unit,
                onInstallSucceeded: () -> Unit,
                bypassLowTargetSdkBlock: Boolean,
                packageLeaseHeldFor: String?,
                allowTestOnly: Boolean,
                options: InstallOptions,
            ) {
                onInvocationStarted()
                entered.complete(Unit)
                // Same boundary as InstallerRepositoryImpl's suspending OBB preflight.
                preflight.await()
                thorInstallCalls++
            }
        }
        val system = FakeSystemRepository()
        val packages = shadowOf(context.packageManager)
        packages.removePackage(packageName)
        val bus = InstallerEventBus()
        val installer = AppArchiveInstallerImpl(
            context = context,
            installerRepository = repository,
            systemRepository = system,
            eventBus = bus,
            obbInstaller = ObbInstaller(context, system, Dispatchers.Unconfined),
            privilegeState = FakePrivilegeStateProvider(
                PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true)
            ),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val bundle = temporaryFolder.newFile("cancel-preflight.apk").apply { writeText("apk") }
        val restore = launch(start = CoroutineStart.UNDISPATCHED) {
            installer.installBundle(
                bundle, packageName, listOf("base.apk"),
                com.valhalla.thor.domain.model.PrivilegeExecutionContext(),
            )
        }
        entered.await()
        packages.installPackage(installedPackage(packageName, lastUpdateTime = 4_000L))
        // An unrelated install may also publish success on this process-global bus.
        bus.emit(InstallState.Success)
        try {
            restore.cancel()
            restore.join()
            assertTrue(restore.isCancelled)
            assertEquals(0, thorInstallCalls)
            assertEquals(4_000L, context.packageManager.getPackageInfo(packageName, 0).lastUpdateTime)
            assertEquals("unknown ownership must not authorize uninstall", emptyList<String>(), system.calls)
        } finally {
            packages.removePackage(packageName)
        }
    }

    @Test
    fun `cancellation after operation-local installer success rolls back the exact new install`() = runTest {
        val packageName = "com.example.cancelled.install"
        val system = FakeSystemRepository()
        val shadowPackageManager = shadowOf(context.packageManager)
        shadowPackageManager.removePackage(packageName)
        val repository = CancellingAfterEntryInstallerRepository {
            shadowPackageManager.installPackage(
                installedPackage(packageName, lastUpdateTime = 3_000L)
            )
        }
        val installer = AppArchiveInstallerImpl(
            context = context,
            installerRepository = repository,
            systemRepository = system,
            eventBus = InstallerEventBus(),
            obbInstaller = ObbInstaller(context, system, Dispatchers.Unconfined),
            privilegeState = FakePrivilegeStateProvider(
                PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true)
            ),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val bundle = temporaryFolder.newFile("cancel-after-entry.apk").apply { writeText("apk") }

        val restore = launch(start = CoroutineStart.UNDISPATCHED) {
            installer.installBundle(
                bundle = bundle,
                packageName = packageName,
                installSet = listOf("base.apk"),
                execution = com.valhalla.thor.domain.model.PrivilegeExecutionContext(),
            )
        }
        try {
            restore.join()

            assertTrue(restore.isCancelled)
            assertTrue(repository.invocationEntered)
            assertEquals(listOf("uninstallApp:$packageName"), system.calls)
        } finally {
            shadowPackageManager.removePackage(packageName)
        }
    }

    @Test
    fun `AppArchiveInstallerImpl diagnostics omit throwable and outcome details`() {
        val source = archiveInstallerSource()

        assertFalse(
            "archive installer diagnostics pass throwable details to Logger",
            Regex("""Logger\.e\(TAG,\s*"[^"]*",\s*e\)""").containsMatchIn(source),
        )
        assertFalse(
            "archive installer logs a failure reason through the full outcome",
            source.contains("outcome=\$outcome"),
        )
    }

    @Test
    fun `AppArchiveInstallerImpl keeps ordinary failed outcome`() = runTest {
        val ordinary = IllegalStateException("ordinary archive install failure")
        val fixture = archiveInstaller(ordinary)

        val outcome = fixture.installer.installBundle(
            fixture.bundle,
            "com.example.game",
            listOf("base.apk"),
            com.valhalla.thor.domain.model.PrivilegeExecutionContext(),
        )

        assertEquals(ArchiveInstallOutcome.Failed("ordinary archive install failure"), outcome.outcome)
        assertEquals(1, fixture.repository.calls)
    }

    private fun systemRepository(failure: Throwable): SystemRepositoryImpl =
        systemRepository(FailingExecutor(failure))

    private fun systemRepository(
        executor: RootCommandExecutor,
        preferences: FakePreferenceRepository = FakePreferenceRepository(
            UserPreferences(preferredPrivilegeMode = PrivilegeMode.ROOT),
        ),
    ): SystemRepositoryImpl {
        val root = RootSystemGateway(context, executor, preferences, Dispatchers.Unconfined, TestRootAdmission()).also {
            it.userIdProvider = { 0 }
        }
        return SystemRepositoryImpl(
            context = context,
            rootGateway = root,
            shizukuGateway = ShizukuSystemGateway(
                context,
                ShizukuReflector(context),
                preferences,
                Dispatchers.Unconfined,
            ),
            dhizukuGateway = DhizukuSystemGateway(
                context,
                DhizukuReflector(context),
                preferences,
                Dispatchers.Unconfined,
            ),
            preferenceRepository = preferences,
            storageStats = FakeStorageStatsProvider(),
            rootAvailability = TestRootAdmission(),
            wanda = WandaConnection(context),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun bundleBuilder(system: FakeSystemRepository) = AppBundleBuilderImpl(
        context = context,
        systemRepository = system,
        apksMetadataGenerator = ApksMetadataGenerator(),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun bundleApp() = userApp("com.example.game", appName = "Game").copy(
        sourceDir = temporaryFolder.newFile("base-${System.nanoTime()}.apk").apply {
            writeText("apk")
        }.absolutePath,
        versionName = "1.0",
        versionCode = 1L,
    )

    private fun missingSourceApp() = userApp("com.example.missing", appName = "Missing").copy(
        sourceDir = File(temporaryFolder.root, "missing-${System.nanoTime()}.apk").absolutePath,
    )

    private fun installerRepository(
        failure: Throwable,
        executeShizukuInstall: (String) -> ShizukuCommandResult = { command ->
            ShizukuHelper.executeStreams(command)
        },
    ): InstallerFixture {
        val preferences = FakePreferenceRepository()
        val executor = AlwaysFailExecutor(failure)
        val root = RootSystemGateway(context, executor, preferences, Dispatchers.Unconfined, TestRootAdmission()).also {
            it.userIdProvider = { 0 }
        }
        val system = FakeSystemRepository()
        val bus = InstallerEventBus()
        val repository = InstallerRepositoryImpl(
            context = context,
            eventBus = bus,
            rootGateway = root,
            shizukuReflector = ShizukuReflector(context),
            preferenceRepository = preferences,
            obbInstaller = ObbInstaller(context, system, Dispatchers.Unconfined),
            packageOperationCoordinator = DefaultPackageOperationCoordinator(),
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
        )
        repository.executeShizukuInstall = executeShizukuInstall
        val staged = StagedPackage(
            temporaryFolder.newFile("install-${System.nanoTime()}.apk").apply { writeText("apk") },
            "sample.apk",
        )
        return InstallerFixture(repository, executor, bus, staged)
    }

    private fun archiveInstaller(failure: Throwable): ArchiveFixture {
        val repository = ThrowingInstallerRepository(failure)
        val system = FakeSystemRepository()
        val installer = AppArchiveInstallerImpl(
            context = context,
            installerRepository = repository,
            systemRepository = system,
            eventBus = InstallerEventBus(),
            obbInstaller = ObbInstaller(context, system, Dispatchers.Unconfined),
            privilegeState = FakePrivilegeStateProvider(
                PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true)
            ),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val bundle = temporaryFolder.newFile("archive-${System.nanoTime()}.apk").apply {
            writeText("apk")
        }
        return ArchiveFixture(installer, repository, bundle)
    }

    private fun installedPackage(packageName: String, lastUpdateTime: Long) = PackageInfo().apply {
        this.packageName = packageName
        this.lastUpdateTime = lastUpdateTime
        applicationInfo = ApplicationInfo().apply {
            this.packageName = packageName
            flags = ApplicationInfo.FLAG_INSTALLED
        }
    }

    private class FailingExecutor(private val failure: Throwable) : RootCommandExecutor {
        override suspend fun execute(command: RootCommand): RootCommandResult = throw failure
    }

    private class RecordingMeasureExecutor : RootCommandExecutor {
        val commands = mutableListOf<RootCommand>()

        override suspend fun execute(command: RootCommand): RootCommandResult {
            commands += command
            return RootCommandResult(44, emptyList(), emptyList())
        }
    }

    private class AlwaysFailExecutor(private val failure: Throwable) : RootCommandExecutor {
        var installCalls = 0

        override suspend fun execute(command: RootCommand): RootCommandResult {
            installCalls++
            throw failure
        }
    }

    private class SuccessfulRecordingExecutor : RootCommandExecutor {
        val commands = mutableListOf<RootCommand>()

        override suspend fun execute(command: RootCommand): RootCommandResult {
            commands += command
            return RootCommandResult(0, emptyList(), emptyList())
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pending += block
        }

        fun runPending() {
            while (pending.isNotEmpty()) pending.removeFirst().run()
        }
    }

    private class EntryGatedInstallerRepository(
        private val entryDispatcher: CoroutineDispatcher,
    ) : InstallerRepository {
        var calls = 0
        var invocationEntered = false

        override suspend fun installPackage(
            staged: StagedPackage,
            uri: Uri,
            mode: InstallMode,
            canDowngrade: Boolean,
            grantAllPermissions: Boolean?,
            execution: com.valhalla.thor.domain.model.PrivilegeExecutionContext,
            onInvocationStarted: () -> Unit,
            onInstallSucceeded: () -> Unit,
            bypassLowTargetSdkBlock: Boolean,
            packageLeaseHeldFor: String?,
            allowTestOnly: Boolean,
            options: InstallOptions,
        ) {
            calls++
            withContext(entryDispatcher) {
                onInvocationStarted()
                invocationEntered = true
            }
        }
    }

    private class CancellingAfterEntryInstallerRepository(
        private val afterEntry: () -> Unit,
    ) : InstallerRepository {
        var invocationEntered = false

        override suspend fun installPackage(
            staged: StagedPackage,
            uri: Uri,
            mode: InstallMode,
            canDowngrade: Boolean,
            grantAllPermissions: Boolean?,
            execution: com.valhalla.thor.domain.model.PrivilegeExecutionContext,
            onInvocationStarted: () -> Unit,
            onInstallSucceeded: () -> Unit,
            bypassLowTargetSdkBlock: Boolean,
            packageLeaseHeldFor: String?,
            allowTestOnly: Boolean,
            options: InstallOptions,
        ) {
            onInvocationStarted()
            invocationEntered = true
            afterEntry()
            onInstallSucceeded()
            currentCoroutineContext().cancel(CancellationException("cancel after installer entry"))
            currentCoroutineContext().ensureActive()
        }
    }

    private class ThrowingInstallerRepository(
        private val failure: Throwable,
    ) : InstallerRepository {
        var calls = 0

        override suspend fun installPackage(
            staged: StagedPackage,
            uri: Uri,
            mode: InstallMode,
            canDowngrade: Boolean,
            grantAllPermissions: Boolean?,
            execution: com.valhalla.thor.domain.model.PrivilegeExecutionContext,
            onInvocationStarted: () -> Unit,
            onInstallSucceeded: () -> Unit,
            bypassLowTargetSdkBlock: Boolean,
            packageLeaseHeldFor: String?,
            allowTestOnly: Boolean,
            options: InstallOptions,
        ) {
            onInvocationStarted()
            calls++
            throw failure
        }
    }

    private data class InstallerFixture(
        val repository: InstallerRepositoryImpl,
        val executor: AlwaysFailExecutor,
        val bus: InstallerEventBus,
        val staged: StagedPackage,
    )

    private data class ArchiveFixture(
        val installer: AppArchiveInstallerImpl,
        val repository: ThrowingInstallerRepository,
        val bundle: File,
    )

    private fun archiveInstallerSource(): String {
        var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (directory != null) {
            val source = File(
                directory,
                "app/src/main/java/com/valhalla/thor/data/repository/AppArchiveInstallerImpl.kt",
            )
            if (source.isFile) return source.readText()
            directory = directory.parentFile
        }
        error("could not locate AppArchiveInstallerImpl.kt")
    }

    private suspend fun caught(block: suspend () -> Unit): Throwable =
        runCatching { block() }.exceptionOrNull() ?: error("expected an exception")

    private fun allExecutionFailures(): List<Throwable> = listOf(
        ShellLaneBusy(PrivilegeExecutionLane.ARCHIVE),
        ShellLaneDegraded(PrivilegeExecutionLane.ARCHIVE),
        ShellTransportDied(PrivilegeExecutionLane.ARCHIVE),
        ShellCommandTimedOut(PrivilegeCommandClass("archive.copy")),
        ShellCommandCancelled(
            PrivilegeCommandClass("archive.copy"),
            CancellationException("cancelled"),
        ),
    )
}
