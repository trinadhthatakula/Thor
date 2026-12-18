// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.receivers

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.data.repository.installerPackageNameOf
import com.valhalla.thor.data.repository.readInstallerOfRecord
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.data.wanda.wandaReinstallSessionCreateCommand
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.PrivilegeExecutionLane
import com.valhalla.thor.domain.model.PrivilegeExecutionTimeouts
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.repository.PackageOperationCoordinator
import com.valhalla.thor.presentation.FakePreferenceRepository
import com.valhalla.thor.presentation.FakePrivilegeStateProvider
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class AutoReinstallReceiverTest {
    @Test
    fun `Dhizuku and no privilege skip installer queries and commands`() = runTest {
        for (mode in listOf(PrivilegeMode.DHIZUKU, PrivilegeMode.NONE)) {
            assertFalse(
                preserveGooglePlayInstaller(
                    PACKAGE, provider(mode),
                    currentInstaller = { error("Unsupported mode must not inspect packages") },
                    execute = { error("Unsupported mode must not attempt set-installer") },
                )
            )
        }
    }

    @Test
    fun `cold start waits for the real privilege result`() = runTest {
        val privilege = FakePrivilegeStateProvider()
        var reads = 0
        val result = async {
            preserveGooglePlayInstaller(
                PACKAGE, privilege,
                currentInstaller = { reads++; PLAY },
                execute = { error("Already attributed packages need no command") },
            )
        }
        runCurrent()
        assertFalse(result.isCompleted)
        assertEquals(0, reads)
        privilege.emit(PrivilegeState(active = PrivilegeMode.ROOT, isReady = true))
        assertTrue(result.await())
        assertEquals(1, reads)
    }

    @Test
    fun `Root and Shizuku verify the updated installer`() = runTest {
        for (mode in listOf(PrivilegeMode.ROOT, PrivilegeMode.SHIZUKU)) {
            var installer: String? = null
            var commands = 0
            assertTrue(
                preserveGooglePlayInstaller(
                    PACKAGE, provider(mode),
                    currentInstaller = { installer },
                    execute = {
                        commands++
                        installer = PLAY
                        Result.success(0 to "")
                    },
                )
            )
            assertEquals(1, commands)
        }
    }

    @Test
    fun `zero command exit without installer readback is not success`() = runTest {
        var reads = 0
        assertFalse(
            preserveGooglePlayInstaller(
                PACKAGE, provider(PrivilegeMode.ROOT),
                currentInstaller = { reads++; "com.rosan.dhizuku" },
                execute = { Result.success(0 to "Success") },
            )
        )
        assertEquals(2, reads)
    }

    @Test
    fun `historical Play initiation does not satisfy installer attribution`() = runTest {
        val manager = ApplicationProvider.getApplicationContext<Application>().packageManager
        val packages = shadowOf(manager)
        packages.installPackage(PackageInfo().apply { packageName = PACKAGE })
        packages.setInstallSourceInfo(PACKAGE, PLAY, null)
        assertNull(manager.readInstallerOfRecord(PACKAGE))
        assertEquals("Display fallback stays unchanged", PLAY, manager.installerPackageNameOf(PACKAGE))

        var commands = 0
        assertFalse(
            preserveGooglePlayInstaller(
                PACKAGE, provider(PrivilegeMode.ROOT),
                currentInstaller = { manager.readInstallerOfRecord(PACKAGE) },
                execute = { commands++; Result.success(0 to "") },
            )
        )
        assertEquals("Historical initiation must not skip the setter", 1, commands)

        assertTrue(
            preserveGooglePlayInstaller(
                PACKAGE, provider(PrivilegeMode.ROOT),
                currentInstaller = { manager.readInstallerOfRecord(PACKAGE) },
                execute = {
                    packages.setInstallSourceInfo(PACKAGE, PLAY, PLAY)
                    Result.success(0 to "")
                },
            )
        )
        assertEquals(PLAY, manager.readInstallerOfRecord(PACKAGE))
    }

    @Test
    fun `command failure cannot report successful attribution`() = runTest {
        var reads = 0
        assertFalse(
            preserveGooglePlayInstaller(
                PACKAGE, provider(PrivilegeMode.SHIZUKU),
                currentInstaller = { reads++; null },
                execute = { Result.success(1 to "Denied") },
            )
        )
        assertEquals(1, reads)
    }

    @Test
    fun `cancelled command retains cancellation identity`() = runTest {
        val cancellation = CancellationException("cancelled")
        val outcome = runCatching {
            preserveGooglePlayInstaller(
                PACKAGE, provider(PrivilegeMode.ROOT),
                currentInstaller = { null },
                execute = { Result.failure(cancellation) },
            )
        }
        assertSame(cancellation, outcome.exceptionOrNull())
    }

    @Test
    fun `preserveGooglePlayInstaller honors custom preferred installer when supplied`() = runTest {
        val custom = "org.fdroid.fdroid"
        var current: String? = PLAY
        val commands = mutableListOf<String>()

        assertTrue(
            preserveGooglePlayInstaller(
                PACKAGE,
                provider(PrivilegeMode.ROOT),
                currentInstaller = { current },
                execute = { cmd ->
                    commands += cmd
                    current = custom
                    Result.success(0 to "")
                },
                targetInstaller = custom,
            )
        )
        assertEquals(1, commands.size)
        assertTrue(commands.single().contains("pm set-installer '$PACKAGE' '$custom'"))

        // Already attributed to the custom installer -> skips shell command.
        assertTrue(
            preserveGooglePlayInstaller(
                PACKAGE,
                provider(PrivilegeMode.SHIZUKU),
                currentInstaller = { custom },
                execute = { error("Already matching targetInstaller must not run a command") },
                targetInstaller = custom,
            )
        )
    }

    @Test
    fun `WandaAutoReinstall candidateStamp checks selected installer or defaults to Play`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val packages = shadowOf(pm)
        packages.installPackage(PackageInfo().apply {
            packageName = PACKAGE
            lastUpdateTime = 4_200L
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = PACKAGE
                flags = 0
            }
        })
        val wandaAutoReinstall = WandaAutoReinstall(
            context = app,
            connection = WandaConnection(app),
            preferences = FakePreferenceRepository(),
            privileges = provider(PrivilegeMode.WANDA),
            operations = com.valhalla.thor.data.privilege.DefaultPackageOperationCoordinator(),
        )

        packages.setInstallSourceInfo(PACKAGE, PLAY, PLAY)
        assertNull(wandaAutoReinstall.candidateStamp(PACKAGE))
        assertEquals(4_200L, wandaAutoReinstall.candidateStamp(PACKAGE, "org.fdroid.fdroid"))

        packages.setInstallSourceInfo(PACKAGE, "org.fdroid.fdroid", "org.fdroid.fdroid")
        assertNull(wandaAutoReinstall.candidateStamp(PACKAGE, "org.fdroid.fdroid"))
        assertEquals(4_200L, wandaAutoReinstall.candidateStamp(PACKAGE))
    }

    @Test
    fun `preserveCustomInstaller uses reinstall session without setInstallerPackageName`() = runTest {
        val custom = "org.fdroid.fdroid"
        var current: String? = PLAY
        val commands = mutableListOf<String>()

        assertTrue(
            preserveCustomInstaller(
                packageName = PACKAGE,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.ROOT),
                currentInstaller = { current },
                execute = { cmd ->
                    commands += cmd
                    current = custom
                    Result.success(0 to "")
                },
            )
        )
        assertEquals(1, commands.size)
        assertFalse(commands.single().contains("set-installer"))
        assertTrue(commands.single().contains("pm install-create -r -i '$custom' --user 0 --install-reason 0"))

        // Already attributed -> no-op.
        assertTrue(
            preserveCustomInstaller(
                packageName = PACKAGE,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.SHIZUKU),
                currentInstaller = { custom },
                execute = { error("Already matching targetInstaller must not run a session") },
            )
        )

        // Failed session or unverified readback returns false.
        assertFalse(
            preserveCustomInstaller(
                packageName = PACKAGE,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.ROOT),
                currentInstaller = { PLAY },
                execute = { Result.success(1 to "Failed") },
            )
        )
        assertFalse(
            preserveCustomInstaller(
                packageName = PACKAGE,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.ROOT),
                currentInstaller = { PLAY },
                execute = { Result.success(0 to "") },
            )
        )
    }

    @Test
    fun `reinstallExistingPackageSessionCommand executes session writes and abandons on failure`() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val script = reinstallExistingPackageSessionCommand(PACKAGE, 10, "org.fdroid.fdroid")

        fun runScript(commitReply: String): Pair<Int, List<String>> {
            val shell = """
                id() { echo 0; }
                pm() {
                    echo "pm ${'$'}*" >&3
                    case "${'$'}1" in
                        path) echo "package:/data/app/base.apk"; echo "package:/data/app/split_en.apk"; return 0 ;;
                        install-create) echo "Success: created install session [77]"; return 0 ;;
                        install-write) return 0 ;;
                        install-commit) echo "$commitReply"; return 0 ;;
                        install-abandon) return 0 ;;
                    esac
                    return 1
                }
                exec 3>&1
                $script
            """.trimIndent()
            val process = ProcessBuilder("/bin/sh", "-c", shell).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            return process.waitFor() to lines
        }

        val (okCode, okLog) = runScript("Success")
        assertEquals(0, okCode)
        assertEquals(
            listOf(
                "pm path --user 10 $PACKAGE",
                "pm install-create -r -i org.fdroid.fdroid --user 10 --install-reason 0",
                "pm install-write 77 split0.apk /data/app/base.apk",
                "pm install-write 77 split1.apk /data/app/split_en.apk",
                "pm install-commit 77",
            ),
            okLog,
        )

        val (failCode, failLog) = runScript("Failure [INSTALL_FAILED_ABORTED]")
        assertEquals(1, failCode)
        assertTrue(failLog.contains("pm install-abandon 77"))
    }

    @Test
    fun `isTestOnlyPackage and preserveCustomInstaller support testOnly packages while keeping no-op`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val packages = shadowOf(pm)
        val regularPkg = "com.example.regular"
        val testOnlyPkg = "com.example.testonly"
        packages.installPackage(PackageInfo().apply {
            packageName = regularPkg
            applicationInfo = ApplicationInfo().apply {
                packageName = regularPkg
                flags = 0
            }
        })
        packages.installPackage(PackageInfo().apply {
            packageName = testOnlyPkg
            applicationInfo = ApplicationInfo().apply {
                packageName = testOnlyPkg
                flags = ApplicationInfo.FLAG_TEST_ONLY
            }
        })

        assertFalse(isTestOnlyPackage(app, regularPkg))
        assertTrue(isTestOnlyPackage(app, testOnlyPkg))

        val custom = "org.fdroid.fdroid"
        var current: String? = PLAY
        val commands = mutableListOf<String>()
        assertTrue(
            preserveCustomInstaller(
                packageName = testOnlyPkg,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.ROOT),
                currentInstaller = { current },
                execute = { cmd ->
                    commands += cmd
                    current = custom
                    Result.success(0 to "")
                },
                allowTestOnly = isTestOnlyPackage(app, testOnlyPkg),
            )
        )
        assertTrue(commands.single().contains("pm install-create -r -t -i '$custom' --user 0 --install-reason 0"))

        // Matching installer remains a no-op even for testOnly packages.
        assertTrue(
            preserveCustomInstaller(
                packageName = testOnlyPkg,
                userId = 0,
                targetInstaller = custom,
                privilege = provider(PrivilegeMode.SHIZUKU),
                currentInstaller = { custom },
                execute = { error("Already matching targetInstaller must not run a session") },
                allowTestOnly = true,
            )
        )
    }

    @Test
    fun `recordCustomReinstallResult avoids suppressing external updates on pre-commit failure and scopes by installer`() {
        val refusals = mutableMapOf<String, Set<Long>>()
        val fdroid = "org.fdroid.fdroid"
        val aurora = "com.aurora.store"

        // Pre-commit failure records eventStamp only and does not reread a later external stamp.
        var externalStamp = 2_000L
        recordCustomReinstallResult(
            refusals = refusals,
            packageName = PACKAGE,
            targetInstaller = fdroid,
            eventStamp = 1_000L,
            outcome = CustomInstallerPreserveOutcome(verified = false, sessionCommitted = false),
            readCurrentStamp = { externalStamp },
        )
        assertTrue(isCustomReinstallRefused(refusals, PACKAGE, fdroid, 1_000L))
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, fdroid, externalStamp))
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, aurora, 1_000L))

        // Committed-but-misattributed reinstall suppresses both eventStamp and the new committed stamp.
        val committedStamp = 1_500L
        recordCustomReinstallResult(
            refusals = refusals,
            packageName = PACKAGE,
            targetInstaller = fdroid,
            eventStamp = 1_000L,
            outcome = CustomInstallerPreserveOutcome(verified = false, sessionCommitted = true),
            readCurrentStamp = { committedStamp },
        )
        assertTrue(isCustomReinstallRefused(refusals, PACKAGE, fdroid, 1_000L))
        assertTrue(isCustomReinstallRefused(refusals, PACKAGE, fdroid, committedStamp))
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, fdroid, externalStamp))
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, aurora, committedStamp))

        // Verification clears refusal for that package + installer.
        recordCustomReinstallResult(
            refusals = refusals,
            packageName = PACKAGE,
            targetInstaller = fdroid,
            eventStamp = 1_000L,
            outcome = CustomInstallerPreserveOutcome(verified = true, sessionCommitted = true),
            readCurrentStamp = { committedStamp },
        )
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, fdroid, 1_000L))
        assertFalse(isCustomReinstallRefused(refusals, PACKAGE, fdroid, committedStamp))
    }

    @Test
    fun `readCustomReinstallSnapshot and expectedPaths guard abort when successor APK paths change`() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val packages = shadowOf(pm)
        packages.installPackage(PackageInfo().apply {
            packageName = PACKAGE
            lastUpdateTime = 4_200L
            applicationInfo = ApplicationInfo().apply {
                packageName = PACKAGE
                flags = ApplicationInfo.FLAG_TEST_ONLY
                sourceDir = "/data/app/v1/base.apk"
                splitSourceDirs = arrayOf("/data/app/v1/split_en.apk")
            }
        })
        packages.setInstallSourceInfo(PACKAGE, PLAY, PLAY)

        val snapshot = readCustomReinstallSnapshot(app, PACKAGE, "org.fdroid.fdroid")
        assertEquals(4_200L, snapshot?.stamp)
        assertEquals(listOf("/data/app/v1/base.apk", "/data/app/v1/split_en.apk"), snapshot?.apkPaths)
        assertTrue(snapshot?.allowTestOnly == true)

        val script = reinstallExistingPackageSessionCommand(
            packageName = PACKAGE,
            userId = 0,
            installerPackage = "org.fdroid.fdroid",
            allowTestOnly = snapshot!!.allowTestOnly,
            expectedPaths = snapshot.apkPaths,
        )

        fun runWithPaths(paths: List<String>): Pair<Int, List<String>> {
            val pathEchoes = paths.joinToString("\n") { "echo \"package:$it\"" }
            val shell = """
                id() { echo 0; }
                pm() {
                    echo "pm ${'$'}*" >&3
                    case "${'$'}1" in
                        path)
                            $pathEchoes
                            return 0 ;;
                        install-create) echo "Success: created install session [91]"; return 0 ;;
                        install-write) return 0 ;;
                        install-commit) echo "Success"; return 0 ;;
                        install-abandon) return 0 ;;
                    esac
                    return 1
                }
                exec 3>&1
                $script
            """.trimIndent()
            val process = ProcessBuilder("/bin/sh", "-c", shell).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            return process.waitFor() to lines
        }

        // Exact paths in different order still match checked generation and succeed.
        val (sameCode, sameLog) = runWithPaths(listOf("/data/app/v1/split_en.apk", "/data/app/v1/base.apk"))
        assertEquals(0, sameCode)
        assertTrue(sameLog.contains("pm install-commit 91"))

        // Concurrent successor update changing APK paths aborts before install-create.
        val (staleCode, staleLog) = runWithPaths(listOf("/data/app/v2/base.apk", "/data/app/v2/split_en.apk"))
        assertEquals(1, staleCode)
        assertFalse(staleLog.any { it.startsWith("pm install-create") })
    }

    @Test
    fun `WandaAutoReinstall refusal tracking scopes by installer and clears all package entries on success`() {
        val refusals = mutableMapOf<String, Set<Long>>()
        val otherPkg = "com.example.other"
        val fdroid = "org.fdroid.fdroid"
        val aurora = "com.aurora.store"

        recordWandaReinstallFailure(
            refusals = refusals,
            pkg = PACKAGE,
            targetInstaller = fdroid,
            eventStamp = 1_000L,
            commitAttempted = true,
            readCurrentStamp = { 1_500L },
        )
        recordWandaReinstallFailure(
            refusals = refusals,
            pkg = otherPkg,
            targetInstaller = fdroid,
            eventStamp = 1_000L,
            commitAttempted = false,
            readCurrentStamp = { error("Pre-commit failure must not reread current stamp") },
        )

        assertTrue(isWandaReinstallRefused(refusals, PACKAGE, fdroid, 1_000L))
        assertTrue(isWandaReinstallRefused(refusals, PACKAGE, fdroid, 1_500L))
        assertFalse(isWandaReinstallRefused(refusals, PACKAGE, aurora, 1_000L))
        assertFalse(isWandaReinstallRefused(refusals, PACKAGE, aurora, 1_500L))
        assertTrue(isWandaReinstallRefused(refusals, otherPkg, fdroid, 1_000L))

        clearWandaReinstallRefusals(refusals, PACKAGE)
        assertFalse(isWandaReinstallRefused(refusals, PACKAGE, fdroid, 1_000L))
        assertFalse(isWandaReinstallRefused(refusals, PACKAGE, fdroid, 1_500L))
        assertTrue(isWandaReinstallRefused(refusals, otherPkg, fdroid, 1_000L))
    }

    @Test
    fun `autoReinstallExecutionContext uses SWEEP lane and SWEEP_COMMAND timeout`() {
        val ctx = autoReinstallExecutionContext(PACKAGE)
        assertEquals(PrivilegeExecutionLane.SWEEP, ctx.lane)
        assertEquals(PrivilegeCommandClass("sweep.reinstall"), ctx.commandClass)
        assertEquals(PACKAGE, ctx.packageName)
        assertEquals(PrivilegeExecutionTimeouts.SWEEP_COMMAND, ctx.commandTimeout)
    }

    @Test
    fun `readCustomReinstallSnapshot skips system packages and self package`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val packages = shadowOf(pm)
        packages.installPackage(PackageInfo().apply {
            packageName = PACKAGE
            lastUpdateTime = 4_200L
            applicationInfo = ApplicationInfo().apply {
                packageName = PACKAGE
                flags = ApplicationInfo.FLAG_SYSTEM
                sourceDir = "/system/priv-app/Example/Example.apk"
            }
        })
        packages.installPackage(PackageInfo().apply {
            packageName = app.packageName
            lastUpdateTime = 5_000L
        })
        assertNull(readCustomReinstallSnapshot(app, PACKAGE, "org.fdroid.fdroid"))
        assertNull(readCustomReinstallSnapshot(app, app.packageName, "org.fdroid.fdroid"))
    }

    @Test
    fun `reinstallExistingPackageSessionCommand surfaces pm install-write stdout failures`() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val script = reinstallExistingPackageSessionCommand(PACKAGE, 0, "org.fdroid.fdroid")
        val shell = """
            id() { echo 0; }
            pm() {
                case "${'$'}1" in
                    path) echo "package:/data/app/base.apk"; return 0 ;;
                    install-create) echo "Success: created install session [55]"; return 0 ;;
                    install-write) echo "Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"; return 1 ;;
                    install-abandon) return 0 ;;
                esac
                return 1
            }
            $script
        """.trimIndent()
        val process = ProcessBuilder("/bin/sh", "-c", shell).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(1, process.waitFor())
        assertTrue(output.contains("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"))
    }

    @Test
    fun `wandaReinstallSessionCreateCommand honors testOnly flag`() {
        assertEquals(
            "pm install-create -r -i org.fdroid.fdroid --user 0 --install-reason 0",
            wandaReinstallSessionCreateCommand("org.fdroid.fdroid", userId = 0, allowTestOnly = false),
        )
        assertEquals(
            "pm install-create -r -t -i org.fdroid.fdroid --user 0 --install-reason 0",
            wandaReinstallSessionCreateCommand("org.fdroid.fdroid", userId = 0, allowTestOnly = true),
        )
    }

    private fun provider(mode: PrivilegeMode) =
        FakePrivilegeStateProvider(PrivilegeState(active = mode, isReady = true))

    private companion object {
        const val PACKAGE = "com.example.app"
        const val PLAY = "com.android.vending"
    }
}
