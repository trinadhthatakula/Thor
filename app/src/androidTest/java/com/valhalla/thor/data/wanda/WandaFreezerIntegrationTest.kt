// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.content.pm.PackageManager
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.valhalla.thor.data.freezer.CrossUserFreezer
import com.valhalla.thor.data.freezer.PrivilegeSweepSurfaceLauncher
import com.valhalla.thor.data.source.local.SuspensionMarkers
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.BulkOp
import com.valhalla.thor.domain.model.BulkRequest
import com.valhalla.thor.domain.model.BulkScope
import com.valhalla.thor.domain.model.FreezerMode
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchResult
import com.valhalla.thor.domain.model.PrivilegeSweepOperation
import com.valhalla.thor.domain.model.PrivilegeSweepPhase
import com.valhalla.thor.domain.model.PrivilegeSweepSource
import com.valhalla.thor.domain.model.PrivilegeSweepSpec
import com.valhalla.thor.domain.repository.FreezeProfileRepository
import com.valhalla.thor.domain.repository.FreezerRepository
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.PrivilegeSweepController
import com.valhalla.thor.domain.repository.SystemRepository
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt in on a paired installation with the disposable split APK installed for the tested user(s). */
@SdkSuppress(minSdkVersion = 31)
class WandaFreezerIntegrationTest {
    private val fixture = "com.valhalla.wandafixture"
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pm get() = context.packageManager
    private val koin get() = GlobalContext.get()

    @Test fun currentUserFreezerAndHomeReinstall() = runBlocking {
        assumeTrue(args.getString("wandaFixture") == "true")
        withWanda(koin) { connection ->
            val repo = koin.get<SystemRepository>()
            val original = pm.getApplicationEnabledSetting(fixture)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, original)
            sweep(PrivilegeSweepOperation.FREEZE, FreezerMode.FREEZE)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(fixture))
            sweep(PrivilegeSweepOperation.UNFREEZE)
            assertEquals(original, pm.getApplicationEnabledSetting(fixture))
            sweep(PrivilegeSweepOperation.FREEZE, FreezerMode.SUSPEND)
            assertEquals(true, repo.isAppSuspendedByThor(fixture))
            sweep(PrivilegeSweepOperation.UNFREEZE)
            assertFalse(pm.isPackageSuspended(fixture))

            try {
                connection.withShell { command("pm suspend --user $thorUserId --les ${SuspensionMarkers.KEY} foreign $fixture") }
                assertEquals(false, repo.isAppSuspendedByThor(fixture))
                assertTrue(repo.setAppSuspended(fixture, true).isFailure)
                assertTrue(repo.setAppSuspended(fixture, false).getOrThrow().suspensionRemains)
                assertEquals("foreign", SuspensionMarkers(context).readToken(fixture, thorUserId))
            } finally {
                connection.withShell { command("pm unsuspend --user $thorUserId $fixture") }
            }

            val splits = pm.getPackageInfo(fixture, 0).splitNames.toList()
            assertTrue(splits.isNotEmpty())
            sweep(PrivilegeSweepOperation.REINSTALL)
            assertEquals(splits, pm.getPackageInfo(fixture, 0).splitNames.toList())
            assertEquals("com.android.vending", pm.getInstallSourceInfo(fixture).installingPackageName)
            assertEquals(0 to "2000", repo.executeShellCommand("id -u").getOrThrow())
        }
    }

    @Test fun wandaCanUnfreezeAnAppFrozenByRoot() = runBlocking {
        assumeTrue(args.getString("wandaRootFixture") == "true")
        withWanda(koin) {
            val prefs = koin.get<PreferenceRepository>()
            val privileges = koin.get<PrivilegeStateProvider>()
            suspend fun select(mode: PrivilegeMode) {
                prefs.setPrivilegeMode(mode)
                withTimeout(20_000) { privileges.state.first { it.isReady && it.active == mode } }
            }
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getApplicationEnabledSetting(fixture))
            select(PrivilegeMode.ROOT)
            sweep(PrivilegeSweepOperation.FREEZE, FreezerMode.FREEZE)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(fixture))
            select(PrivilegeMode.WANDA)
            sweep(PrivilegeSweepOperation.UNFREEZE)
            assertTrue(pm.getApplicationInfo(fixture, 0).enabled)
        }
    }

    @Test fun profileShortcutAndTileToggle() = runBlocking {
        assumeTrue(args.getString("wandaWatchlistFixture") == "true")
        withWanda(koin) {
            val watchlist = koin.get<FreezerRepository>()
            check(watchlist.getAllPackageNames().isEmpty()) { "Use an empty emulator watchlist" }
            val profiles = koin.get<FreezeProfileRepository>()
            val launcher = koin.get<PrivilegeSweepSurfaceLauncher>()
            val profile = profiles.create("Wanda fixture", listOf(fixture))
            try {
                watchlist.add(fixture)
                val request = BulkRequest(BulkOp.FREEZE, BulkScope.Profile(profile), FreezerMode.SUSPEND)
                awaitSuccess(launcher.launchShortcut(request).await())
                assertTrue(pm.isPackageSuspended(fixture))
                awaitSuccess(launcher.launchWatchlistToggle(PrivilegeSweepSource.QS_TILE).await())
                assertFalse(pm.isPackageSuspended(fixture))
                awaitSuccess(launcher.launchWatchlistToggle(PrivilegeSweepSource.QS_TILE).await())
                awaitSuccess(launcher.launchShortcut(BulkRequest(BulkOp.UNFREEZE)).await())
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getApplicationEnabledSetting(fixture))
                assertFalse(pm.isPackageSuspended(fixture))
            } finally {
                watchlist.remove(fixture)
                profiles.delete(profile)
            }
        }
    }

    @Test fun secondaryUserFreezerPreservesPrimaryState() = runBlocking {
        val id = args.getString("wandaSecondaryUser")?.toIntOrNull()
        assumeTrue(id != null && args.getString("wandaFixture") == "true")
        withWanda(koin) { connection ->
            val freezer = koin.get<CrossUserFreezer>()
            val workProfile = args.getString("wandaWorkProfile") == "true"
            val profileName = if (workProfile) "WandaWorkProfileTest" else "WandaFreezerTest"
            val user = freezer.users().single { it.id == id && it.name == profileName && it.workProfile == workProfile }
            // Both users have the same fixture APKs. Check the list and the single-app readback.
            val expected = pm.getApplicationInfo(fixture, 0)
            assertFalse(expected.splitSourceDirs.isNullOrEmpty())
            val readback = WandaUserReadback(context, connection)
            for (actual in listOf(readback.apps(user).single { it.packageName == fixture }, requireNotNull(readback.info(fixture, user)))) {
                assertArrayEquals(expected.splitPublicSourceDirs, actual.splitPublicSourceDirs)
                assertArrayEquals(expected.splitSourceDirs, actual.splitSourceDirs)
                assertEquals(expected.publicSourceDir, actual.publicSourceDir)
                assertEquals(expected.labelRes, actual.labelRes)
            }
            suspend fun fixtureState() = freezer.apps(user).single { it.packageName == fixture }
            assertFalse(fixtureState().isDisabled)
            sweep(PrivilegeSweepOperation.FREEZE, FreezerMode.FREEZE, user)
            assertTrue(fixtureState().isDisabled)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getApplicationEnabledSetting(fixture))
            sweep(PrivilegeSweepOperation.UNFREEZE, user = user)
            assertFalse(fixtureState().isDisabled)
            sweep(PrivilegeSweepOperation.SUSPEND, user = user)
            assertTrue(fixtureState().isSuspended)
            assertFalse(pm.isPackageSuspended(fixture))
            sweep(PrivilegeSweepOperation.UNSUSPEND, user = user)
            assertFalse(fixtureState().isSuspended)
        }
    }

    private suspend fun sweep(op: PrivilegeSweepOperation, mode: FreezerMode? = null, user: FreezerUser? = null) {
        val controller = koin.get<PrivilegeSweepController>()
        val source = if (op == PrivilegeSweepOperation.REINSTALL) PrivilegeSweepSource.MAIN else PrivilegeSweepSource.FREEZER
        awaitSuccess(controller.launch(PrivilegeSweepSpec(op, listOf(fixture), mode, user?.id ?: thorUserId,
            source, targetUserSerial = user?.serial, targetUserName = user?.name)))
    }

    private suspend fun awaitSuccess(result: PrivilegeSweepLaunchResult) {
        val launch = result as PrivilegeSweepLaunchResult.Accepted
        val controller = koin.get<PrivilegeSweepController>()
        val status = withTimeout(90_000) { controller.observe(launch.requestId).filterNotNull().first {
            it.phase != PrivilegeSweepPhase.QUEUED && it.phase != PrivilegeSweepPhase.RUNNING
        } }
        assertEquals(status.toString(), 1, status.succeeded)
    }
}
