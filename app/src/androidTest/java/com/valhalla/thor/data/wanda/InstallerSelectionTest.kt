// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.wanda

import android.content.Intent
import android.content.Context
import com.valhalla.thor.R
import com.valhalla.thor.data.repository.analyzeLooseApks
import com.valhalla.thor.domain.model.AppMetadata
import com.valhalla.thor.domain.repository.AppAnalyzer
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallReason
import com.valhalla.thor.domain.InstallState
import kotlinx.coroutines.flow.filterIsInstance
import android.content.pm.ApplicationInfo
import androidx.core.content.FileProvider
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.presentation.installer.GroupStatus
import com.valhalla.thor.presentation.installer.InstallerViewModel
import com.valhalla.thor.presentation.installer.createPortableInstallerIntent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

@SdkSuppress(minSdkVersion = 31)
class InstallerSelectionTest {
    private fun Context.fixture(name: String) =
        FileProvider.getUriForFile(this, "$packageName.provider", File(cacheDir, "installer-fixtures/$name"))

    @Test fun invalidSplitGroupsLeaveUnrelatedPackagesReady() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("installerFixtures") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val analyzer = requireNotNull(GlobalContext.get().getOrNull<AppAnalyzer>())
        val duplicate = File(context.cacheDir, "installer-fixtures/duplicate.apk")
        File(duplicate.parentFile, "config.en.apk").copyTo(duplicate, overwrite = true)
        try {
            val cases = listOf(
                listOf("config.en.apk") to R.string.install_missing_base,
                listOf("base.apk", "config.en.apk", "duplicate.apk") to R.string.install_conflicting_files,
                listOf("base.apk", "other-signer.apk") to R.string.install_conflicting_files,
            )
            for ((files, expectedProblem) in cases) {
                val groups = analyzer.analyzeSelection((files + "test.apk").map { context.fixture(it) })
                try {
                    assertEquals(files.toString(), 2, groups.size)
                    assertEquals(files.toString(), expectedProblem, groups.single { it.name == "com.valhalla.wandafixture" }.problem)
                    assertTrue(requireNotNull(groups.single { it.name.endsWith(".testonly") }.analysis).metadata.testOnly)
                } finally {
                    groups.forEach { analyzer.discard(it.analysis) }
                }
            }
        } finally {
            duplicate.delete()
        }
        Unit
    }

    @Test fun failedIconDoesNotDiscardOtherPackages() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("installerFixtures") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val staging = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "icon-test").toFile()
        try {
            val inputs = listOf("test.apk", "base.apk").map { context.fixture(it) }
            val groups = analyzeLooseApks(context, inputs, staging) { info, _ ->
                if (info.packageName.endsWith(".testonly")) throw OutOfMemoryError("simulated icon decode failure")
                AppMetadata("Fixture", info.packageName, "1", 1, null)
            }
            assertEquals(R.string.error_parse_package, groups.single { it.name.endsWith(".testonly") }.problem)
            val ready = requireNotNull(groups.single { it.name == "com.valhalla.wandafixture" }.analysis)
            assertEquals(listOf(ready.staged.file), staging.listFiles().orEmpty().toList())
        } finally {
            staging.deleteRecursively()
        }
        Unit
    }

    /** installerUser is a disposable secondary Android user created by the test operator. */
    @Test fun installsForSelectedProfileAndReportsRecordedSource() = runBlocking {
        val userId = InstrumentationRegistry.getArguments().getString("installerUser")?.toIntOrNull()
        assumeTrue(userId != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val koin = GlobalContext.get()
        withWanda(koin) {
            val vm = withContext(Dispatchers.Main) { requireNotNull(koin.getOrNull<InstallerViewModel>()) }
            withContext(Dispatchers.Main) { vm.parsePackage(context.fixture("test.apk")) }
            withTimeout(20_000) { vm.installState.filterIsInstance<InstallState.ReadyToInstall>().first() }
            withContext(Dispatchers.Main) { vm.setInstallMode(InstallMode.WANDA) }
            val target = vm.installTargets().single { it.id == userId }
            fun ownerStamp() = runCatching {
                context.packageManager.getPackageInfo("com.valhalla.wandafixture.testonly", 0).lastUpdateTime
            }.getOrNull()
            val before = ownerStamp()
            withContext(Dispatchers.Main) {
                vm.setOptions(InstallOptions(target, InstallReason.RESTORE, recordThor = true))
                vm.setAllowTestOnly(true)
                vm.startInstallation()
            }
            val record = requireNotNull(withTimeout(35_000) { vm.installedRecord.first { it != null } }).record
            assertEquals(1L, record.versionCode)
            val expected = if (InstrumentationRegistry.getArguments().getString("thorInTarget") == "true") context.packageName else null
            assertEquals(expected, record.installer)
            // Android shares APK code across users; check that this never introduces an owner registration.
            if (before == null) assertEquals(null, ownerStamp())
            withContext(Dispatchers.Main) { vm.resetState() }
        }
    }

    /** A disposable paired installation and the signed fixture files in cache/installer-fixtures. */
    @Test fun mixedShareInstallsOnlyConsentedPackages() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("installerFixtures") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val koin = GlobalContext.get()
        withWanda(koin) {
            val vm = withContext(Dispatchers.Main) { requireNotNull(koin.getOrNull<InstallerViewModel>()) }
            val inputs = listOf("config.en.apk", "test.apk", "base.apk").map { name ->
                context.fixture(name)
            }
            val intent = createPortableInstallerIntent(context, inputs)
            assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
            withContext(Dispatchers.Main) { vm.receivePortableIntent(intent) }
            val rows = withTimeout(20_000) { vm.batch.first { it.isNotEmpty() } }
            assertEquals(rows.map { it.group.name to it.group.problem }.toString(), 2, rows.size)
            val regular = rows.single { it.group.name == "com.valhalla.wandafixture" }
            val test = rows.single { it.group.name.endsWith(".testonly") }
            assertEquals(2, regular.group.fileCount)
            assertFalse(requireNotNull(regular.group.analysis).metadata.testOnly)
            assertTrue(requireNotNull(test.group.analysis).metadata.testOnly)
            assertFalse(test.allowTest)
            withContext(Dispatchers.Main) {
                vm.setInstallMode(InstallMode.WANDA)
                vm.installBatch(false)
             }
            withTimeout(30_000) { vm.isInstallCallActive.first { !it } }
            assertEquals(vm.batch.value.toString(), GroupStatus.INSTALLED, vm.batch.value.single { it.group.name == regular.group.name }.status)
            assertEquals(1, context.packageManager.getPackageInfo(regular.group.name, 0).splitNames.orEmpty().size)
            assertEquals(GroupStatus.READY, vm.batch.value.single { it.group.name == test.group.name }.status)
            val originalTime = context.packageManager.getPackageInfo(regular.group.name, 0).lastUpdateTime
            withContext(Dispatchers.Main) {
                vm.allowGroupTest(rows.indexOf(test), true)
                vm.installBatch(false)
             }
            withTimeout(30_000) { vm.isInstallCallActive.first { !it } }
            assertTrue(vm.batch.value.toString(), vm.batch.value.all { it.status == GroupStatus.INSTALLED })
            assertTrue(context.packageManager.getApplicationInfo(test.group.name, 0).flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
            assertEquals(originalTime, context.packageManager.getPackageInfo(regular.group.name, 0).lastUpdateTime)
            withContext(Dispatchers.Main) { vm.resetState() }
        }
    }
}
