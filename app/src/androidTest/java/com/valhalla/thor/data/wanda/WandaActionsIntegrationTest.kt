// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.content.pm.PackageManager
import android.os.Environment
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.valhalla.thor.data.backup.AppArchiveCipher
import com.valhalla.thor.data.settingseditor.SettingsEditorRepository
import com.valhalla.thor.data.settingseditor.SettingsEditorStore
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.AppOpMode
import com.valhalla.thor.domain.model.AppOpScope
import com.valhalla.thor.domain.model.ArchiveBackupOutcome
import com.valhalla.thor.domain.model.ArchiveBackupRequest
import com.valhalla.thor.domain.model.DataClass
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.SettingValue
import com.valhalla.thor.domain.model.SettingsEditOutcome
import com.valhalla.thor.domain.model.SettingsEditorView
import com.valhalla.thor.domain.repository.AppArchiveInstaller
import com.valhalla.thor.domain.repository.AppArchiveStore
import com.valhalla.thor.domain.repository.AppDataProbe
import com.valhalla.thor.domain.repository.AppOpsRepository
import com.valhalla.thor.domain.repository.ArchiveInstallOutcome
import com.valhalla.thor.domain.repository.PermissionRepository
import com.valhalla.thor.domain.repository.SystemRepository
import com.valhalla.thor.domain.usecase.ArchiveAuthenticationOutcome
import com.valhalla.thor.domain.usecase.ArchiveRestoreOutcome
import com.valhalla.thor.domain.usecase.BackupAppArchiveUseCase
import com.valhalla.thor.domain.usecase.OpenArchiveUseCase
import com.valhalla.thor.domain.usecase.RestoreAppArchiveUseCase
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt in on a paired test installation with the disposable fixture built by fixtures/wanda. */
@SdkSuppress(minSdkVersion = 31)
class WandaActionsIntegrationTest {
    private val fixture = "com.valhalla.wandafixture"
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pm get() = context.packageManager
    private val sharedStorage get() = Environment.getExternalStorageDirectory()
    private val koin get() = GlobalContext.get()

    /** Consumes the disposable split fixture. Reinstall it before running another fixture test. */
    @Test fun selectedWandaPackageActions() = runBlocking {
        assumeTrue(args.getString("wandaFixture") == "true")
        withWanda(koin) {
            val repo = koin.get<SystemRepository>()
            suspend fun shell(cmd: String): String {
                val (code, output) = repo.executeShellCommand(cmd).getOrThrow()
                check(code == 0) { "Fixture setup or verification failed: $output" }
                return output.orEmpty()
            }
            assertEquals("2000", shell("id -u"))
            assertEquals("complete", shell("#" + "x".repeat(4_100) + "\necho complete"))
            assertEquals(1, repo.executeShellCommand("exit 1").getOrThrow().first)
            assertTrue("Wanda must keep per-app cache Root-only", repo.clearCache(fixture).isFailure)
            shell("am start -W --user $thorUserId -n $fixture/android.app.Activity")
            repo.forceStopApp(fixture).getOrThrow()
            val permissions = koin.get<PermissionRepository>()
            assertTrue(permissions.isPrivilegeActive())
            val camera = "android.permission.CAMERA"
            permissions.grantPermission(fixture, camera).getOrThrow()
            assertEquals(PackageManager.PERMISSION_GRANTED, pm.checkPermission(camera, fixture))
            permissions.revokePermission(fixture, camera).getOrThrow()
            assertEquals(PackageManager.PERMISSION_DENIED, pm.checkPermission(camera, fixture))
            repo.setAppRestricted(fixture, true).getOrThrow()
            repo.setAppRestricted(fixture, false).getOrThrow()
            val ops = koin.get<AppOpsRepository>()
            val vibrate = ops.getAppOps(fixture).getOrThrow().entries.single { it.definition.debugName == "VIBRATE" }
            for (scope in AppOpScope.entries) {
                ops.setAppOpMode(fixture, vibrate.definition.code, scope, AppOpMode.IGNORE).getOrThrow()
                ops.resetAppOpMode(fixture, vibrate.definition.code, scope).getOrThrow()
            }
            val probe = koin.get<AppDataProbe>()
            assertTrue(probe.probeDataArchiveCapability(PrivilegeMode.WANDA))
            assertFalse(probe.probePrivateDataCapability(PrivilegeMode.WANDA))
            shell("run-as $fixture mkdir -p files && run-as $fixture touch files/wanda_marker")
            repo.clearAppData(fixture).getOrThrow()
            shell("run-as $fixture test ! -e files/wanda_marker")
            repo.uninstallApp(fixture).getOrThrow()
            assertEquals("", shell("pm list packages --user $thorUserId $fixture"))
        }
    }

    @Test fun selectedWandaInstallsSplitArchiveAndGameData() = runBlocking {
        assumeTrue(args.getString("wandaFixture") == "true")
        withWanda(koin) {
            val repo = koin.get<SystemRepository>()
            val app = pm.getApplicationInfo(fixture, 0)
            val apks = listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()
            assertTrue(apks.size > 1)
            val names = apks.map { File(it).name }
            val archive = File.createTempFile("wanda_fixture", ".xapk", context.cacheDir)
            val readback = File.createTempFile("wanda_obb", ".txt", context.cacheDir)
            val path = "Android/obb/$fixture/main.1.$fixture.obb"
            val bytes = "Wanda OBB fixture".toByteArray()
            try {
                ZipOutputStream(archive.outputStream()).use { zip ->
                    apks.zip(names).forEach { (source, name) ->
                        zip.putNextEntry(ZipEntry(name))
                        File(source).inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write("""{"package_name":"$fixture","expansions":[{"file":"$path","install_path":"$path"}]}""".toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                val install = koin.get<AppArchiveInstaller>().installBundle(archive, fixture, names)
                assertEquals(ArchiveInstallOutcome.Installed, install.outcome)
                repo.copyFileForRead(File(sharedStorage, path).absolutePath, readback, bytes.size.toLong()).getOrThrow()
                assertTrue(bytes.contentEquals(readback.readBytes()))
            } finally {
                archive.delete()
                readback.delete()
            }
        }
    }

    @Test fun selectedWandaSettingsBridge() = runBlocking {
        assumeTrue(args.getString("pairedWanda") == "true")
        withWanda(koin) { connection ->
            val editor = koin.get<SettingsEditorRepository>()
            for (view in listOf(SettingsEditorView.SYSTEM, SettingsEditorView.SECURE,
                SettingsEditorView.GLOBAL, SettingsEditorView.ANDROID_PROPERTIES)) {
                assertTrue(editor.read(view).getOrThrow().isNotEmpty())
            }
            // Exercise the same file transport with an input over WADB's 4k limit and a
            // response over its 1 MiB capture limit, without changing any device setting.
            val payload = "abcd".repeat(300_000)
            assertEquals(0 to payload, connection.settingsBridge(context, "cat", payload))
        }
    }

    /** Consent and history persist. Run only on a disposable copy of the paired test device. */
    @Test fun selectedWandaEditsAndUndoesLongSetting() = runBlocking {
        assumeTrue(args.getString("wandaDisposableSettings") == "true")
        withWanda(koin) {
            val editor = koin.get<SettingsEditorRepository>()
            val view = SettingsEditorView.SECURE
            val key = "thor_wanda_fixture_setting"
            val original = editor.read(view).getOrThrow()
            check(original.none { it.key == key })
            koin.get<SettingsEditorStore>().acceptConsent().getOrThrow()
            val desired = SettingValue(true, "Wanda λ ".repeat(800))
            val record = editor.change(view, key, SettingValue.ABSENT, desired).getOrThrow()
            assertEquals(PrivilegeMode.WANDA, record.provider)
            assertEquals(SettingsEditOutcome.VERIFIED, record.outcome)
            assertEquals(desired.value, editor.read(view).getOrThrow().single { it.key == key }.value)
            assertTrue(editor.change(view, key, SettingValue.ABSENT, desired).isFailure)
            assertEquals(SettingsEditOutcome.VERIFIED, editor.undo(record.id).getOrThrow().outcome)
            assertTrue(editor.read(view).getOrThrow().none { it.key == key })
        }
    }

    /** Publishes an encrypted fixture archive to Downloads on the disposable emulator. */
    @Test fun selectedWandaRestoresSharedData() = runBlocking {
        assumeTrue(args.getString("wandaDisposableArchive") == "true")
        withWanda(koin) { connection ->
            val marker = File(sharedStorage, "Android/data/$fixture/files/wanda.txt").absolutePath
            connection.withShell { command("mkdir -p ${marker.substringBeforeLast('/')} && echo original > $marker") }
            val cipher = koin.get<AppArchiveCipher>()
            val salt = cipher.newSalt()
            val key = cipher.deriveKey(java.util.UUID.randomUUID().toString().toCharArray(), salt)
            val classes = setOf(DataClass.EXTERNAL_DATA)
            val backup = koin.get<BackupAppArchiveUseCase>()(
                ArchiveBackupRequest(fixture, classes, includeBundle = false, salt = salt), key)
            check(backup is ArchiveBackupOutcome.Completed) { "Fixture backup failed: $backup" }
            val published = checkNotNull(koin.get<AppArchiveStore>().openPublishedArchive(backup.fileName))
            published.source.use { source ->
                val auth = koin.get<OpenArchiveUseCase>().authenticate(source, key)
                check(auth is ArchiveAuthenticationOutcome.Authenticated)
                connection.withShell { command("echo changed > $marker") }
                val restored = koin.get<RestoreAppArchiveUseCase>()(
                    source, auth.header, key, classes.toList(), installFirst = false, restoreObb = false)
                check(restored is ArchiveRestoreOutcome.Completed) { "Fixture restore failed: $restored" }
                assertEquals(classes, restored.classesRestored.toSet())
                assertEquals("original", connection.withShell { command("cat $marker") })
            }
        }
    }
}
