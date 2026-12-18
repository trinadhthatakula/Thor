// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.installer

import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallGroup
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.InstalledPackageRecord
import com.valhalla.thor.domain.model.InstallerSource
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.R
import com.valhalla.thor.domain.InstallState
import com.valhalla.thor.domain.InstallerEventBus
import com.valhalla.thor.domain.model.AnalyzedPackage
import com.valhalla.thor.domain.model.AppMetadata
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.PrivilegeExecutionContext
import com.valhalla.thor.domain.model.PrivilegeExecutionException
import com.valhalla.thor.domain.model.PrivilegeExecutionLane
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.ShellCommandCancelled
import com.valhalla.thor.domain.model.ShellCommandTimedOut
import com.valhalla.thor.domain.model.ShellLaneBusy
import com.valhalla.thor.domain.model.ShellLaneDegraded
import com.valhalla.thor.domain.model.ShellTransportDied
import com.valhalla.thor.domain.model.StagedPackage
import com.valhalla.thor.domain.model.PortablePackage
import com.valhalla.thor.domain.model.RootAvailabilityState
import com.valhalla.thor.domain.model.RootConfirmation
import com.valhalla.thor.domain.model.RootRefreshStatus
import com.valhalla.thor.domain.model.UserPreferences
import com.valhalla.thor.domain.repository.AppAnalyzer
import com.valhalla.thor.domain.repository.InstallMode
import com.valhalla.thor.domain.repository.InstallerRepository
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.RootRefreshController
import com.valhalla.thor.domain.repository.RootRefreshRequest
import com.valhalla.thor.presentation.FakePreferenceRepository
import com.valhalla.thor.presentation.FakePrivilegeStateProvider
import com.valhalla.thor.presentation.MainDispatcherRule
import com.valhalla.thor.util.UiText
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class InstallerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var fixtureNumber = 0

    @Test fun `failed local file can be picked again without root or an automatic install`() = runTest {
        val roots = FakeRootRefresh(RootAvailabilityState(confirmation = RootConfirmation.NON_ROOT))
        val fixture = fixture(
            privileges = FakePrivilegeStateProvider(PrivilegeState(isReady = true)), rootRefresh = roots,
        )
        val fileUri = "file:///sdcard/Download/unreadable.apk".toUri()
        val intent = Intent(Intent.ACTION_VIEW, fileUri)
        fixture.analyzer.portableFailure = IOException("direct and privileged reads unavailable")
        fixture.viewModel.receivePortableIntent(intent)
        runCurrent()
        assertTrue(fixture.viewModel.canPickDocument.value)
        assertTrue(fixture.eventBus.latest is InstallState.Error)

        // Rotation, picker cancellation, and a non-document result must not retry the file.
        fixture.viewModel.receivePortableIntent(intent)
        fixture.viewModel.receivePickedDocument(null)
        fixture.viewModel.receivePickedDocument(fileUri)
        runCurrent()
        assertEquals(listOf(fileUri), fixture.analyzer.analyzedUris)
        assertTrue(fixture.viewModel.canPickDocument.value)

        fixture.analyzer.portableFailure = null
        fixture.viewModel.receivePickedDocument(fixture.uri)
        runCurrent()
        assertEquals(listOf(fileUri, fixture.uri), fixture.analyzer.analyzedUris)
        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertFalse(fixture.viewModel.canPickDocument.value)
        assertEquals(listOf(InstallMode.NORMAL), fixture.viewModel.availableModes.value)
        assertEquals(0, roots.requests)
        assertTrue(fixture.repository.calls.isEmpty())

        fixture.viewModel.receivePickedDocument(fixture.uri)
        runCurrent()
        assertEquals(2, fixture.analyzer.analyzedUris.size)
    }

    @Test fun `document picker recovery is unavailable for content failures or after dismissal`() = runTest {
        val fixture = fixture()
        fixture.analyzer.portableFailure = IOException("unreadable")
        fixture.viewModel.receivePortableIntent(Intent(Intent.ACTION_VIEW, fixture.uri))
        runCurrent()
        assertFalse(fixture.viewModel.canPickDocument.value)
        fixture.viewModel.receivePickedDocument(fixture.uri)
        assertEquals(1, fixture.analyzer.analyzedUris.size)

        fixture.viewModel.receivePortableIntent(
            Intent(Intent.ACTION_VIEW, "file:///sdcard/Download/unreadable.zip".toUri()), newIntent = true,
        )
        runCurrent()
        assertTrue(fixture.viewModel.canPickDocument.value)
        fixture.viewModel.resetState()
        fixture.viewModel.receivePickedDocument(fixture.uri)
        runCurrent()
        assertFalse(fixture.viewModel.canPickDocument.value)
        assertEquals(2, fixture.analyzer.analyzedUris.size)
    }

    @Test fun `a kernel chosen through document recovery still requires fresh root`() = runTest {
        val fixture = fixture(rootRefresh = FakeRootRefresh(RootAvailabilityState(confirmation = RootConfirmation.NON_ROOT)))
        fixture.analyzer.portableFailure = IOException("unreadable")
        fixture.viewModel.receivePortableIntent(Intent(Intent.ACTION_VIEW, "file:///sdcard/Download/kernel.zip".toUri()))
        runCurrent()
        assertTrue(fixture.viewModel.canPickDocument.value)
        fixture.analyzer.portableFailure = null
        fixture.analyzer.portableKernel = PortablePackage.Kernel(fixture.analyzed.staged, "digest")
        fixture.viewModel.receivePickedDocument(fixture.uri)
        runCurrent()
        assertNull(fixture.viewModel.kernelPackage.value)
        assertFalse(fixture.viewModel.canPickDocument.value)
        assertFalse(fixture.analyzed.staged.file.exists())
        assertEquals(InstallState.Error(UiText.StringResource(R.string.kernel_root_required)), fixture.eventBus.latest)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test fun `home kernel pick uses Bolt through the portable Activity input`() = runTest {
        val fixture = fixture()
        val kernel = PortablePackage.Kernel(fixture.analyzed.staged, "home-digest")
        fixture.analyzer.portableKernel = kernel
        fixture.viewModel.receivePortableIntent(createPortableInstallerIntent(
            ApplicationProvider.getApplicationContext<Application>(), fixture.uri,
        ))
        runCurrent()
        assertSame(kernel, fixture.viewModel.kernelPackage.value)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test fun `kernel entry requires fresh root for home and shared documents regardless of other privileges`() = runTest {
        val blockedStates = listOf(
            RootAvailabilityState(),
            RootAvailabilityState(confirmation = RootConfirmation.NON_ROOT),
            RootAvailabilityState(confirmation = RootConfirmation.ROOT, refreshStatus = RootRefreshStatus.BUSY),
            RootAvailabilityState(confirmation = RootConfirmation.ROOT, refreshStatus = RootRefreshStatus.TIMED_OUT),
            RootAvailabilityState(confirmation = RootConfirmation.ROOT, refreshStatus = RootRefreshStatus.FAILED),
        )
        for (root in blockedStates) for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_SEND)) {
            val fixture = fixture(
                privileges = FakePrivilegeStateProvider(PrivilegeState(root = true, shizuku = true, dhizuku = true, isReady = true)),
                rootRefresh = FakeRootRefresh(root),
            )
            val kernel = PortablePackage.Kernel(fixture.analyzed.staged, "blocked-digest")
            fixture.analyzer.portableKernel = kernel
            val intent = if (action == Intent.ACTION_VIEW) createPortableInstallerIntent(
                ApplicationProvider.getApplicationContext<Application>(), fixture.uri,
            ) else Intent(action).putExtra(Intent.EXTRA_STREAM, fixture.uri)
            fixture.viewModel.receivePortableIntent(intent)
            runCurrent()
            assertNull(fixture.viewModel.kernelPackage.value)
            assertEquals(InstallState.Error(UiText.StringResource(R.string.kernel_root_required)), fixture.eventBus.latest)
            assertFalse(kernel.staged.file.exists())
            assertTrue(fixture.repository.calls.isEmpty())
        }
    }

    @Test fun `portable APK does not request root or lose normal installation without it`() = runTest {
        val roots = FakeRootRefresh(RootAvailabilityState(confirmation = RootConfirmation.NON_ROOT))
        val fixture = fixture(
            privileges = FakePrivilegeStateProvider(PrivilegeState(isReady = true)), rootRefresh = roots,
        )
        fixture.viewModel.receivePortableIntent(Intent(Intent.ACTION_VIEW, fixture.uri))
        runCurrent()
        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertEquals(listOf(InstallMode.NORMAL), fixture.viewModel.availableModes.value)
        assertEquals(0, roots.requests)
        assertNull(fixture.viewModel.kernelPackage.value)
    }

    @Test fun `cancelling a kernel root check reclaims the unadopted staged file`() = runTest {
        val pending = CompletableDeferred<RootAvailabilityState>()
        val fixture = fixture(rootRefresh = FakeRootRefresh(awaitResult = { pending.await() }))
        fixture.analyzer.portableKernel = PortablePackage.Kernel(fixture.analyzed.staged, "digest")
        fixture.viewModel.receivePortableIntent(Intent(Intent.ACTION_VIEW, fixture.uri))
        runCurrent()
        assertTrue(fixture.analyzed.staged.file.exists())
        fixture.viewModel.viewModelScope.cancel()
        runCurrent()
        assertFalse(fixture.analyzed.staged.file.exists())
        assertNull(fixture.viewModel.kernelPackage.value)
    }

    @Test fun `a failed kernel root check reports the requirement and releases staging`() = runTest {
        val fixture = fixture(rootRefresh = FakeRootRefresh(awaitResult = { throw IOException("unavailable") }))
        fixture.analyzer.portableKernel = PortablePackage.Kernel(fixture.analyzed.staged, "digest")
        fixture.viewModel.receivePortableIntent(Intent(Intent.ACTION_VIEW, fixture.uri))
        runCurrent()
        assertEquals(InstallState.Error(UiText.StringResource(R.string.kernel_root_required)), fixture.eventBus.latest)
        assertNull(fixture.viewModel.kernelPackage.value)
        assertFalse(fixture.analyzed.staged.file.exists())
    }

    @Test fun `shared kernel routes to Bolt once without starting an application installation`() = runTest {
        val fixture = fixture()
        val kernel = PortablePackage.Kernel(fixture.analyzed.staged, "digest")
        fixture.analyzer.portableKernel = kernel
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, fixture.uri)
        fixture.viewModel.receivePortableIntent(intent)
        runCurrent()
        assertSame(kernel, fixture.viewModel.kernelPackage.value)
        fixture.viewModel.receivePortableIntent(intent)
        fixture.viewModel.startInstallation()
        runCurrent()
        assertEquals(listOf(fixture.uri), fixture.analyzer.analyzedUris)
        assertTrue(fixture.repository.calls.isEmpty())
        fixture.viewModel.resetState()
        assertNull(fixture.viewModel.kernelPackage.value)
        assertFalse(kernel.staged.file.exists())
    }

    @Test fun `shared app keeps ready state and reuses analysis on recreation`() = runTest {
        val fixture = fixture()
        val intent = Intent(Intent.ACTION_VIEW, fixture.uri)
        fixture.viewModel.receivePortableIntent(intent)
        runCurrent()
        fixture.viewModel.receivePortableIntent(intent)
        runCurrent()
        assertNull(fixture.viewModel.kernelPackage.value)
        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertEquals(listOf(fixture.uri), fixture.analyzer.analyzedUris)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `unresolved session ends foreground waiting and explains retained ownership`() = runTest {
        val reason = "Installation is unresolved; conflicting operations remain blocked"
        val fixture = fixture(failure = InstallSessionUnresolved(reason))
        fixture.parseReadyPackage()
        val completion = fixture.startAndObserveCompletion()
        runCurrent()
        assertNull(completion.await())
        assertEquals(InstallState.Error(UiText.DynamicString(reason)), fixture.eventBus.latest)
    }

    @Test
    fun `parsing waits for shared readiness and discovers non-root providers`() = runTest {
        val privileges = FakePrivilegeStateProvider()
        val fixture = fixture(privileges = privileges)
        fixture.viewModel.parsePackage(fixture.uri)
        runCurrent()

        assertTrue(fixture.eventBus.latest is InstallState.Parsing)
        assertEquals(listOf(InstallMode.NORMAL), fixture.viewModel.availableModes.value)

        privileges.emit(
            PrivilegeState(shizuku = true, dhizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true),
        )
        runCurrent()

        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertEquals(
            listOf(InstallMode.NORMAL, InstallMode.SHIZUKU, InstallMode.DHIZUKU),
            fixture.viewModel.availableModes.value,
        )
        assertEquals(InstallMode.DHIZUKU, fixture.viewModel.installMode.value)
    }

    @Test
    fun `slow shared readiness offers normal installation and accepts a later provider update`() = runTest {
        val privileges = FakePrivilegeStateProvider()
        val fixture = fixture(privileges = privileges)
        fixture.viewModel.parsePackage(fixture.uri)
        runCurrent()
        advanceTimeBy(10_001)
        runCurrent()

        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertEquals(listOf(InstallMode.NORMAL), fixture.viewModel.availableModes.value)
        assertEquals(InstallMode.NORMAL, fixture.viewModel.installMode.value)

        privileges.emit(PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true))
        runCurrent()
        assertEquals(listOf(InstallMode.NORMAL, InstallMode.SHIZUKU), fixture.viewModel.availableModes.value)
        assertEquals(InstallMode.SHIZUKU, fixture.viewModel.installMode.value)
        assertTrue(fixture.eventBus.latest is InstallState.ReadyToInstall)
        assertEquals(listOf(fixture.uri), fixture.analyzer.analyzedUris)
    }

    @Test
    fun `provider updates retain installer ranking and valid explicit choices`() = runTest {
        val privileges = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        val fixture = fixture(privileges = privileges)
        fixture.parseReadyPackage()
        assertEquals(InstallMode.ROOT, fixture.viewModel.installMode.value)
        val ready = fixture.eventBus.latest

        val allAvailable = PrivilegeState(
            root = true, shizuku = true, dhizuku = true, active = PrivilegeMode.ROOT, isReady = true,
        )
        privileges.emit(allAvailable)
        runCurrent()
        assertEquals(InstallMode.DHIZUKU, fixture.viewModel.installMode.value)

        for (choice in listOf(InstallMode.SHIZUKU, InstallMode.NORMAL, InstallMode.EXTERNAL)) {
            fixture.viewModel.setInstallMode(choice)
            privileges.emit(allAvailable.copy(dhizuku = false))
            runCurrent()
            privileges.emit(allAvailable)
            runCurrent()
            assertEquals(choice, fixture.viewModel.installMode.value)
        }
        assertSame(ready, fixture.eventBus.latest)
        assertEquals(listOf(fixture.uri), fixture.analyzer.analyzedUris)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `new provider preserves an install waiting for its legacy preference read`() = runTest {
        val privileges = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        val gate = CompletableDeferred<Boolean>()
        val fixture = fixture(targetSdk = 23, privileges = privileges, legacyReadHook = { gate.await() })
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        assertEquals(1, fixture.preferences.legacyReadCalls)

        privileges.emit(
            PrivilegeState(root = true, shizuku = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        runCurrent()
        gate.complete(true)
        runCurrent()

        assertEquals(InstallMode.ROOT, fixture.viewModel.installMode.value)
        assertEquals(InstallMode.ROOT, fixture.repository.calls.single().mode)
        assertTrue(fixture.repository.calls.single().bypassLowTargetSdkBlock)
    }

    @Test
    fun `new provider preserves an open legacy confirmation for the displayed mode`() = runTest {
        val privileges = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        val fixture = fixture(targetSdk = 23, privileges = privileges)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val confirmation = fixture.viewModel.legacyInstallConfirmation.value!!

        privileges.emit(
            PrivilegeState(root = true, shizuku = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        runCurrent()
        assertEquals(InstallMode.ROOT, fixture.viewModel.installMode.value)
        assertSame(confirmation, fixture.viewModel.legacyInstallConfirmation.value)
        fixture.viewModel.confirmLegacyInstallation(confirmation.id)
        runCurrent()
        assertEquals(InstallMode.ROOT, fixture.repository.calls.single().mode)
        assertTrue(fixture.repository.calls.single().bypassLowTargetSdkBlock)
    }

    @Test
    fun `losing selected provider invalidates pending confirmation without starting an install`() = runTest {
        val privileges = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        val fixture = fixture(targetSdk = 23, privileges = privileges)
        fixture.parseReadyPackage()
        fixture.viewModel.setInstallMode(InstallMode.ROOT)
        fixture.viewModel.startInstallation()
        runCurrent()
        val confirmation = fixture.viewModel.legacyInstallConfirmation.value!!

        privileges.emit(PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true))
        runCurrent()
        assertEquals(InstallMode.SHIZUKU, fixture.viewModel.installMode.value)
        assertNull(fixture.viewModel.legacyInstallConfirmation.value)
        fixture.viewModel.confirmLegacyInstallation(confirmation.id)
        runCurrent()
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `cancelling during shared readiness prevents a later parse completion`() = runTest {
        val privileges = FakePrivilegeStateProvider()
        val fixture = fixture(privileges = privileges)
        fixture.viewModel.parsePackage(fixture.uri)
        runCurrent()
        val scopeJob = fixture.viewModel.viewModelScope.coroutineContext[Job]!!
        scopeJob.cancel()
        runCurrent()

        privileges.emit(PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true))
        runCurrent()
        assertTrue(scopeJob.isCancelled)
        assertTrue(fixture.eventBus.latest is InstallState.Parsing)
        assertEquals(InstallMode.NORMAL, fixture.viewModel.installMode.value)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `provider change does not cancel or replay an accepted install`() = runTest {
        val privileges = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        )
        val fixture = fixture(privileges = privileges)
        val finishInstall = CompletableDeferred<Unit>()
        fixture.repository.onInstall = {
            finishInstall.await()
            fixture.eventBus.emit(InstallState.Success)
        }
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        assertTrue(fixture.viewModel.isInstallCallActive.value)

        privileges.emit(PrivilegeState(shizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true))
        runCurrent()
        assertTrue(fixture.viewModel.isInstallCallActive.value)
        assertEquals(InstallMode.ROOT, fixture.repository.calls.single().mode)

        finishInstall.complete(Unit)
        runCurrent()
        assertTrue(fixture.eventBus.latest is InstallState.Success)
        assertFalse(fixture.viewModel.isInstallCallActive.value)
        assertEquals(1, fixture.repository.calls.size)
    }

    @Test
    fun `early APK success stays active until game data work settles`() = runTest {
        for (placementFails in listOf(false, true)) {
            val fixture = fixture()
            val finishPlacement = CompletableDeferred<Unit>()
            fixture.repository.onInstall = {
                fixture.eventBus.emit(InstallState.Installing(0f))
                fixture.eventBus.emit(InstallState.Success)
                finishPlacement.await()
                if (placementFails) {
                    fixture.eventBus.emit(InstallState.Error(UiText.DynamicString("Game data failed")))
                }
            }
            fixture.parseReadyPackage()
            fixture.viewModel.startInstallation()
            runCurrent()

            assertEquals(InstallState.Success, fixture.eventBus.latest)
            assertTrue(fixture.viewModel.isInstallCallActive.value)

            finishPlacement.complete(Unit)
            runCurrent()

            assertFalse(fixture.viewModel.isInstallCallActive.value)
            assertEquals(placementFails, fixture.eventBus.latest is InstallState.Error)
        }
    }

    @Test
    fun `unsupported install modes suppress saved and per-install grants`() = runTest {
        for (mode in listOf(InstallMode.DHIZUKU, InstallMode.NORMAL, InstallMode.EXTERNAL)) {
            val fixture = fixture()
            fixture.preferences.setGrantAllPermissionsOnInstall(true)
            fixture.parseReadyPackage()
            fixture.viewModel.setGrantAllPermissions(true)
            fixture.viewModel.setInstallMode(mode)
            fixture.viewModel.startInstallation()
            runCurrent()

            assertEquals(false, fixture.repository.calls.single().grantAllPermissions)
            assertTrue(fixture.preferences.shouldGrantAllPermissionsOnInstall())
        }
    }

    @Test
    fun `Root and Shizuku retain the per-install grant choice`() = runTest {
        for (mode in listOf(InstallMode.ROOT, InstallMode.SHIZUKU)) {
            val fixture = fixture()
            fixture.parseReadyPackage()
            fixture.viewModel.setGrantAllPermissions(true)
            fixture.viewModel.setInstallMode(mode)
            fixture.viewModel.startInstallation()
            runCurrent()

            assertEquals(true, fixture.repository.calls.single().grantAllPermissions)
        }
    }

    @Test
    fun `startInstallation maps every typed execution failure to stable user text`() = runTest {
        executionFailures().forEach { failure ->
            val fixture = fixture(failure)
            fixture.parseReadyPackage()

            val completion = fixture.startAndObserveCompletion()
            runCurrent()

            assertNull(completion.await())
            assertFalse(fixture.viewModel.isInstallCallActive.value)
            assertEquals(
                InstallState.Error(UiText.StringResource(R.string.unknown_error_occurred)),
                fixture.eventBus.latest,
            )
            fixture.assertRealInstallCall()
        }
    }

    @Test
    fun `startInstallation keeps structured cancellation identity`() = runTest {
        val cancellation = ShellCommandCancelled(
            PrivilegeCommandClass("installer.root"),
            CancellationException("cancelled"),
        )
        val fixture = fixture(cancellation)
        fixture.parseReadyPackage()
        val ready = fixture.eventBus.latest

        val completion = fixture.startAndObserveCompletion()
        runCurrent()

        assertSame(cancellation, completion.await())
        assertFalse(fixture.viewModel.isInstallCallActive.value)
        assertSame(
            "cancellation must not be presented as a stable error",
            ready,
            fixture.eventBus.latest
        )
        fixture.assertRealInstallCall()
    }

    @Test
    fun `startInstallation leaves an ordinary failure unchanged`() {
        val failure = IllegalStateException("ordinary failure")
        val completionCause = AtomicReference<Throwable?>()
        var fixture: Fixture? = null

        val thrown = assertThrows(IllegalStateException::class.java) {
            runTest {
                val currentFixture = fixture(failure)
                fixture = currentFixture
                currentFixture.parseReadyPackage()

                val parent = currentFixture.viewModel.viewModelScope.coroutineContext[Job]!!
                val existingChildren = parent.children.toSet()
                currentFixture.viewModel.startInstallation()
                val installJob = (parent.children.toSet() - existingChildren).single()
                installJob.invokeOnCompletion(completionCause::set)
                runCurrent()
            }
        }

        assertSame(failure, thrown)
        assertSame(failure, completionCause.get())
        fixture!!.assertRealInstallCall()
    }

    @Test
    fun `saved off asks once before legacy Root install`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val confirmation = fixture.viewModel.legacyInstallConfirmation.value!!
        assertEquals(fixture.analyzed.metadata, confirmation.meta)
        assertTrue(fixture.repository.calls.isEmpty())
        fixture.viewModel.startInstallation()
        runCurrent()
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `confirming legacy install starts exactly once without writing the saved setting`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val confirmation = fixture.viewModel.legacyInstallConfirmation.value!!
        fixture.viewModel.confirmLegacyInstallation(confirmation.id)
        fixture.viewModel.confirmLegacyInstallation(confirmation.id)
        runCurrent()
        assertTrue(fixture.repository.calls.single().bypassLowTargetSdkBlock)
        assertEquals(0, fixture.preferences.legacyWrites)
    }

    @Test
    fun `saved on installs legacy Shizuku without a StateFlow collector and keeps permission choice`() = runTest {
        val fixture = fixture(targetSdk = 23, allowLegacyApkInstall = true)
        fixture.parseReadyPackage()
        fixture.viewModel.setInstallMode(InstallMode.SHIZUKU)
        fixture.viewModel.setGrantAllPermissions(false)
        fixture.viewModel.startInstallation()
        runCurrent()
        val call = fixture.repository.calls.single()
        assertEquals(InstallMode.SHIZUKU, call.mode)
        assertTrue(call.bypassLowTargetSdkBlock)
        assertEquals(false, call.grantAllPermissions)
    }

    @Test
    fun `dismissing and turning saved consent off restore the legacy prompt`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        fixture.viewModel.dismissLegacyInstallConfirmation(fixture.viewModel.legacyInstallConfirmation.value!!.id)
        assertNull(fixture.viewModel.legacyInstallConfirmation.value)
        fixture.preferences.setAllowLegacyApkInstall(true)
        fixture.viewModel.startInstallation()
        runCurrent()
        assertTrue(fixture.repository.calls.single().bypassLowTargetSdkBlock)
        fixture.preferences.setAllowLegacyApkInstall(false)
        fixture.viewModel.startInstallation()
        runCurrent()
        assertTrue(fixture.viewModel.legacyInstallConfirmation.value != null)
    }

    @Test
    fun `stale legacy confirmation callbacks cannot approve a changed selection`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.setInstallMode(InstallMode.SHIZUKU)
        fixture.viewModel.startInstallation()
        runCurrent()
        val stale = fixture.viewModel.legacyInstallConfirmation.value!!.id
        fixture.viewModel.setGrantAllPermissions(false)
        fixture.viewModel.confirmLegacyInstallation(stale)
        runCurrent()
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `a failed confirmed legacy install requires fresh confirmation`() = runTest {
        val fixture = fixture(
            failure = ShellLaneBusy(PrivilegeExecutionLane.INTERACTIVE),
            targetSdk = 23,
        )
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val first = fixture.viewModel.legacyInstallConfirmation.value!!.id
        fixture.viewModel.confirmLegacyInstallation(first)
        runCurrent()
        assertEquals(1, fixture.repository.calls.size)

        fixture.viewModel.startInstallation()
        runCurrent()
        val retry = fixture.viewModel.legacyInstallConfirmation.value!!.id
        assertTrue(retry > first)
    }

    @Test
    fun `legacy setting read failure fails closed to confirmation`() = runTest {
        val fixture = fixture(targetSdk = 23, legacyReadHook = { throw IOException("unreadable") })
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()

        assertEquals(1, fixture.preferences.legacyReadCalls)
        assertTrue(fixture.repository.calls.isEmpty())
        assertTrue(fixture.viewModel.legacyInstallConfirmation.value != null)
    }

    @Test
    fun `legacy setting read cancellation propagates`() = runTest {
        val cancellation = CancellationException("cancel read")
        val fixture = fixture(targetSdk = 23, legacyReadHook = { throw cancellation })
        fixture.parseReadyPackage()

        val completion = fixture.startAndObserveCompletion()
        runCurrent()

        val propagated = completion.await()
        assertTrue(propagated is CancellationException)
        assertEquals(cancellation.message, propagated?.message)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test
    fun `superseded legacy setting read cannot install or publish a stale confirmation`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val fixture = fixture(targetSdk = 23, legacyReadHook = { gate.await() })
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        fixture.viewModel.setInstallMode(InstallMode.NORMAL)
        gate.complete(true)
        runCurrent()

        assertTrue(fixture.repository.calls.isEmpty())
        assertNull(fixture.viewModel.legacyInstallConfirmation.value)
    }

    @Test
    fun `stale confirmation ID after dismiss cannot approve a new request`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val dismissed = fixture.viewModel.legacyInstallConfirmation.value!!.id
        fixture.viewModel.dismissLegacyInstallConfirmation(dismissed)
        fixture.viewModel.startInstallation()
        runCurrent()
        val current = fixture.viewModel.legacyInstallConfirmation.value!!

        fixture.viewModel.confirmLegacyInstallation(dismissed)
        runCurrent()

        assertTrue(fixture.repository.calls.isEmpty())
        assertEquals(current, fixture.viewModel.legacyInstallConfirmation.value)
    }

    @Test
    fun `repeated install taps during legacy setting read produce one read and no invocation`() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val fixture = fixture(targetSdk = 23, legacyReadHook = { gate.await() })
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        fixture.viewModel.startInstallation()
        runCurrent()

        assertEquals(1, fixture.preferences.legacyReadCalls)
        assertTrue(fixture.repository.calls.isEmpty())
        gate.complete(false)
        runCurrent()
    }

    @Test
    fun `target zero is eligible for saved-off legacy confirmation`() = runTest {
        val fixture = fixture(targetSdk = 0)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        val confirmation = fixture.viewModel.legacyInstallConfirmation.value!!
        fixture.viewModel.confirmLegacyInstallation(confirmation.id)
        runCurrent()

        assertTrue(fixture.repository.calls.single().bypassLowTargetSdkBlock)
    }

    @Test
    fun `unknown modern and unsupported modes never bypass even when saved on`() = runTest {
        for ((target, mode) in listOf(
            null to InstallMode.ROOT,
            24 to InstallMode.ROOT,
            23 to InstallMode.NORMAL,
            23 to InstallMode.DHIZUKU,
            23 to InstallMode.EXTERNAL,
        )) {
            val fixture = fixture(targetSdk = target, allowLegacyApkInstall = true)
            fixture.parseReadyPackage()
            fixture.viewModel.setInstallMode(mode)
            fixture.viewModel.startInstallation()
            runCurrent()
            assertFalse(fixture.repository.calls.single().bypassLowTargetSdkBlock)
        }
    }

    @Test
    @Config(sdk = [34])
    fun `Android 14 accepts target 23 without a bypass`() = runTest {
        val fixture = fixture(targetSdk = 23)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        assertFalse(fixture.repository.calls.single().bypassLowTargetSdkBlock)
    }

    @Test
    @Config(sdk = [33])
    fun `older Android never bypasses even when saved on`() = runTest {
        val fixture = fixture(targetSdk = 22, allowLegacyApkInstall = true)
        fixture.parseReadyPackage()
        fixture.viewModel.startInstallation()
        runCurrent()
        assertFalse(fixture.repository.calls.single().bypassLowTargetSdkBlock)
    }

    @Test fun `test-only consent belongs to this package and provider`() = runTest {
        val fixture = fixture(testOnly = true)
        val vm = fixture.viewModel
        fixture.parseReadyPackage()
        vm.startInstallation()
        runCurrent()
        assertTrue(fixture.repository.calls.isEmpty())
        vm.setAllowTestOnly(true)
        vm.setInstallMode(InstallMode.NORMAL)
        vm.setInstallMode(InstallMode.ROOT)
        assertFalse(vm.allowTestOnly.value)
        vm.setAllowTestOnly(true)
        vm.startInstallation()
        runCurrent()
        assertTrue(fixture.repository.calls.single().allowTestOnly)
        vm.parsePackage(fixture.uri)
        runCurrent()
        assertFalse(vm.allowTestOnly.value)
    }

    @Test fun `retry only submits failed groups with a known result`() = runTest {
        val fixture = fixture()
        val groups = (1..3).map { i ->
            val meta = fixture.analyzed.metadata.copy(packageName = "com.example.app$i")
            val staged = StagedPackage(temporaryFolder.newFile("group$i.apk"), "group$i.apk")
            InstallGroup(meta.packageName, AnalyzedPackage(meta, staged), 1)
        }
        fixture.analyzer.groups = groups
        val vm = fixture.viewModel
        val second = "content://fixture/split.apk".toUri()
        val context = ApplicationProvider.getApplicationContext<Application>()
        vm.receivePortableIntent(createPortableInstallerIntent(context, listOf(fixture.uri, second)))
        runCurrent()
        fixture.repository.onInstall = {
            when (fixture.repository.calls.size) {
                2 -> throw IOException("fixture failure")
                3 -> throw InstallSessionUnresolved("fixture session awaiting Android")
            }
        }
        vm.installBatch(false)
        runCurrent()
        assertEquals(listOf(GroupStatus.INSTALLED, GroupStatus.FAILED, GroupStatus.UNCONFIRMED), vm.batch.value.map { it.status })
        vm.installBatch(true)
        runCurrent()
        assertEquals(groups[1].analysis!!.staged, fixture.repository.calls.last().staged)
        assertEquals(4, fixture.repository.calls.size)
        assertFalse(fixture.repository.calls.any { it.allowTestOnly })
    }

    private fun Fixture.reviewBatch(vararg metas: AppMetadata) {
        analyzer.groups = metas.map { meta ->
            val staged = StagedPackage(temporaryFolder.newFile("${meta.packageName}.apk"), null)
            InstallGroup(meta.packageName, AnalyzedPackage(meta, staged), 1)
        }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val uris = metas.map { "content://fixture/${it.packageName}.apk".toUri() }
        viewModel.receivePortableIntent(createPortableInstallerIntent(context, uris))
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
    }

    @Test fun `batch legacy consent is per row and must be given again on retry`() = runTest {
        val fixture = fixture()
        val vm = fixture.viewModel
        val legacy = fixture.analyzed.metadata.copy(targetSdk = 22)
        fixture.reviewBatch(legacy, legacy.copy(packageName = "other.legacy"),
            legacy.copy(packageName = "other.modern", targetSdk = 36))
        fixture.repository.onInstall = { if (fixture.repository.calls.size == 1) throw IOException("fixture failure") }
        vm.installBatch(false)
        runCurrent()
        val first = requireNotNull(vm.legacyInstallConfirmation.value)
        assertEquals(legacy.packageName, first.meta.packageName)
        vm.confirmLegacyInstallation(first.id)
        runCurrent()
        val second = requireNotNull(vm.legacyInstallConfirmation.value)
        assertEquals("other.legacy", second.meta.packageName)
        vm.confirmLegacyInstallation(first.id)
        vm.dismissLegacyInstallConfirmation(second.id)
        runCurrent()
        assertEquals(listOf(GroupStatus.FAILED, GroupStatus.READY, GroupStatus.INSTALLED), vm.batch.value.map { it.status })
        assertEquals(listOf(true, false), fixture.repository.calls.map { it.bypassLowTargetSdkBlock })

        vm.installBatch(true)
        runCurrent()
        val retry = requireNotNull(vm.legacyInstallConfirmation.value)
        assertEquals(legacy.packageName, retry.meta.packageName)
        vm.confirmLegacyInstallation(retry.id)
        runCurrent()
        assertEquals(listOf(true, false, true), fixture.repository.calls.map { it.bypassLowTargetSdkBlock })
        assertSame(fixture.repository.calls.first().staged, fixture.repository.calls.last().staged)
        assertEquals(0, fixture.preferences.legacyWrites)
    }

    @Test fun `saved legacy consent applies only to eligible batch packages`() = runTest {
        val fixture = fixture(allowLegacyApkInstall = true)
        val meta = fixture.analyzed.metadata
        fixture.reviewBatch(meta.copy(targetSdk = 22), meta.copy(packageName = "other.current", targetSdk = 36))
        fixture.viewModel.installBatch(false)
        runCurrent()
        assertNull(fixture.viewModel.legacyInstallConfirmation.value)
        assertEquals(listOf(true, false), fixture.repository.calls.map { it.bypassLowTargetSdkBlock })
        assertEquals(1, fixture.preferences.legacyReadCalls)
    }

    @Test fun `losing the batch provider invalidates a waiting legacy decision`() = runTest {
        val privileges = FakePrivilegeStateProvider(PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true))
        val fixture = fixture(privileges = privileges)
        val vm = fixture.viewModel
        val meta = fixture.analyzed.metadata
        fixture.reviewBatch(meta.copy(targetSdk = 22), meta.copy(packageName = "other.modern", targetSdk = 36))
        vm.installBatch(false)
        runCurrent()
        val warning = requireNotNull(vm.legacyInstallConfirmation.value)
        privileges.emit(PrivilegeState(isReady = true))
        runCurrent()
        vm.confirmLegacyInstallation(warning.id)
        runCurrent()
        assertFalse(vm.isInstallCallActive.value)
        assertNull(vm.legacyInstallConfirmation.value)
        assertTrue(fixture.repository.calls.isEmpty())
    }

    @Test fun `normal batch refuses a downgrade and privileged retry uses this row's installed version`() = runTest {
        val fixture = fixture()
        val vm = fixture.viewModel
        val meta = fixture.analyzed.metadata
        val pm = ApplicationProvider.getApplicationContext<Application>().packageManager
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = meta.packageName
            longVersionCode = 10L
        })
        fixture.reviewBatch(meta.copy(versionCode = 2), meta.copy(packageName = "other.new", versionCode = 1))
        vm.setInstallMode(InstallMode.NORMAL)
        vm.installBatch(false)
        runCurrent()
        assertEquals(UiText.StringResource(R.string.error_downgrade_privilege), vm.batch.value.first().error)
        assertFalse(fixture.repository.calls.single().canDowngrade)
        vm.setInstallMode(InstallMode.ROOT)
        vm.installBatch(true)
        runCurrent()
        assertEquals(listOf(false, true), fixture.repository.calls.map { it.canDowngrade })
        assertTrue(vm.batch.value.all { it.status == GroupStatus.INSTALLED })
    }

    @Test fun `saved preferred installer populates receipt options and flags readback failure`() = runTest {
        val preferred = "org.fdroid.fdroid"
        val successFixture = fixture(
            preferredInstallerPackage = preferred,
            installedRecordResult = InstalledPackageRecord(1L, preferred),
        )
        successFixture.parseReadyPackage()
        val firstCompletion = successFixture.startAndObserveCompletion()
        runCurrent()
        assertNull(firstCompletion.await())
        val receipt = requireNotNull(successFixture.viewModel.installedRecord.value)
        assertEquals(InstallerSource(preferred, preferred), receipt.options.installer)
        assertEquals(preferred, receipt.record.installer)

        val failedReadbackFixture = fixture(
            preferredInstallerPackage = preferred,
            installedRecordResult = null,
        )
        failedReadbackFixture.parseReadyPackage()
        val secondCompletion = failedReadbackFixture.startAndObserveCompletion()
        runCurrent()
        assertNull(secondCompletion.await())
        assertNull(failedReadbackFixture.viewModel.installedRecord.value)
        assertEquals(
            InstallState.Error(UiText.StringResource(R.string.install_readback_failed)),
            failedReadbackFixture.eventBus.latest,
        )
    }

    @Test fun `isSameInstallBuild compares versionCode and complete sorted install digests`() {
        assertTrue(
            isSameInstallBuild(
                incomingVersionCode = 42L,
                installedVersionCode = 42L,
                incomingInstallSetSha256s = listOf("aaa", "bbb"),
                installedInstallSetSha256s = listOf("bbb", "aaa"),
            )
        )
        assertFalse(
            isSameInstallBuild(
                incomingVersionCode = 42L,
                installedVersionCode = 42L,
                incomingInstallSetSha256s = listOf("aaa"),
                installedInstallSetSha256s = listOf("aaa", "bbb"),
            )
        )
        assertFalse(
            isSameInstallBuild(
                incomingVersionCode = 42L,
                installedVersionCode = 42L,
                incomingInstallSetSha256s = listOf("aaa"),
                installedInstallSetSha256s = listOf("ccc"),
            )
        )
        assertFalse(
            isSameInstallBuild(
                incomingVersionCode = 43L,
                installedVersionCode = 42L,
                incomingInstallSetSha256s = listOf("aaa"),
                installedInstallSetSha256s = listOf("aaa"),
            )
        )
        assertFalse(
            isSameInstallBuild(
                incomingVersionCode = 42L,
                installedVersionCode = 42L,
                incomingInstallSetSha256s = null,
                installedInstallSetSha256s = listOf("aaa"),
            )
        )
    }

    @Test fun `matching installed version and APK digests mark ReadyToInstall as reinstall and capture mode in receipt`() = runTest {
        val apkFile = temporaryFolder.newFile("installed-base.apk").apply { writeBytes(byteArrayOf(10, 20, 30, 40)) }
        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(apkFile.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val installedInfo = PackageInfo().apply {
            packageName = "com.example.package"
            versionName = "1.0"
            longVersionCode = 1L
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.example.package"
                sourceDir = apkFile.absolutePath
            }
        }
        shadowOf(app.packageManager).installPackage(installedInfo)

        val f = fixture(
            installSetSha256s = listOf(sha256),
            installedRecordResult = InstalledPackageRecord(1L, "com.android.vending"),
        )
        f.parseReadyPackage()
        val ready = f.eventBus.latest as InstallState.ReadyToInstall
        assertTrue(ready.isUpdate)
        assertTrue(ready.isReinstall)
        assertEquals(UiText.StringResource(R.string.install_action_reinstall), ready.getActionButtonText())

        val done = f.startAndObserveCompletion()
        runCurrent()
        assertNull(done.await())
        assertEquals(InstallMode.ROOT, f.viewModel.installedRecord.value?.mode)
    }

    private fun fixture(
        failure: Throwable? = null,
        targetSdk: Int? = null,
        installSetSha256s: List<String>? = null,
        testOnly: Boolean = false,
        allowLegacyApkInstall: Boolean = false,
        preferredInstallerPackage: String? = null,
        installedRecordResult: InstalledPackageRecord? = null,
        legacyReadHook: (suspend () -> Boolean)? = null,
        privileges: FakePrivilegeStateProvider = FakePrivilegeStateProvider(
            PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true),
        ),
        rootRefresh: RootRefreshController = FakeRootRefresh(),
    ): Fixture {
        val uri = "content://com.example.provider/package.apk".toUri()
        val staged = StagedPackage(
            file = temporaryFolder.newFile("package-${fixtureNumber++}.apk"),
            displayName = "package.apk",
        )
        val analyzed = AnalyzedPackage(
            metadata = AppMetadata(
                label = "Example",
                packageName = "com.example.package",
                version = "1.0",
                versionCode = 1L,
                iconPath = null,
                targetSdk = targetSdk,
                baseApkSha256 = installSetSha256s?.firstOrNull(),
                installSetSha256s = installSetSha256s,
                testOnly = testOnly,
            ),
            staged = staged,
        )
        val analyzer = SuccessfulAnalyzer(analyzed)
        val repository = FailingInstallerRepository(failure, installedRecordResult)
        val preferences = TrackingPreferenceRepository(allowLegacyApkInstall, preferredInstallerPackage, legacyReadHook)
        val eventBus = InstallerEventBus()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = InstallerViewModel(
            repository = repository,
            analyzer = analyzer,
            eventBus = eventBus,
            packageManager = application.packageManager,
            privilegeState = privileges,
            rootRefresh = rootRefresh,
            preferenceRepository = preferences,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )
        return Fixture(viewModel, analyzer, repository, eventBus, analyzed, uri, preferences)
    }

    private fun Fixture.parseReadyPackage() {
        viewModel.parsePackage(uri)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals(listOf(uri), analyzer.analyzedUris)
        assertTrue(eventBus.latest is InstallState.ReadyToInstall)
    }

    private fun Fixture.startAndObserveCompletion(): CompletableDeferred<Throwable?> {
        val parent = viewModel.viewModelScope.coroutineContext[Job]!!
        val existingChildren = parent.children.toSet()

        viewModel.startInstallation()
        val installJob = (parent.children.toSet() - existingChildren).single()
        return CompletableDeferred<Throwable?>().also { completion ->
            installJob.invokeOnCompletion(completion::complete)
        }
    }

    private fun Fixture.assertRealInstallCall() {
        val call = repository.calls.single()
        assertSame(analyzed.staged, call.staged)
        assertEquals(uri, call.uri)
        assertEquals(InstallMode.ROOT, call.mode)
        assertEquals(false, call.canDowngrade)
        assertNull(call.grantAllPermissions)
    }

    private fun executionFailures(): List<PrivilegeExecutionException> = listOf(
        ShellLaneBusy(PrivilegeExecutionLane.INTERACTIVE),
        ShellLaneDegraded(PrivilegeExecutionLane.INTERACTIVE),
        ShellTransportDied(PrivilegeExecutionLane.INTERACTIVE),
        ShellCommandTimedOut(PrivilegeCommandClass("installer.root")),
    )

    private data class Fixture(
        val viewModel: InstallerViewModel,
        val analyzer: SuccessfulAnalyzer,
        val repository: FailingInstallerRepository,
        val eventBus: InstallerEventBus,
        val analyzed: AnalyzedPackage,
        val uri: Uri,
        val preferences: TrackingPreferenceRepository,
    )

    private class TrackingPreferenceRepository(
        initialAllowLegacyApkInstall: Boolean,
        initialPreferredInstallerPackage: String? = null,
        private val readHook: (suspend () -> Boolean)? = null,
        private val delegate: FakePreferenceRepository = FakePreferenceRepository(
            UserPreferences(
                allowLegacyApkInstall = initialAllowLegacyApkInstall,
                preferredInstallerPackage = initialPreferredInstallerPackage,
            ),
        ),
    ) : PreferenceRepository by delegate {
        var legacyWrites = 0
        var legacyReadCalls = 0

        override suspend fun setAllowLegacyApkInstall(enabled: Boolean) {
            legacyWrites++
            delegate.setAllowLegacyApkInstall(enabled)
        }

        override suspend fun shouldAllowLegacyApkInstall(): Boolean {
            legacyReadCalls++
            return readHook?.invoke() ?: delegate.shouldAllowLegacyApkInstall()
        }
    }

    private class FakeRootRefresh(
        initial: RootAvailabilityState = RootAvailabilityState(confirmation = RootConfirmation.ROOT),
        private val awaitResult: (suspend () -> RootAvailabilityState)? = null,
    ) : RootRefreshController {
        override val state = MutableStateFlow(initial)
        var requests = 0
        override suspend fun awaitInitialObservation() = state.value
        override fun requestRefresh(): RootRefreshRequest {
            requests++
            return RootRefreshRequest { (awaitResult?.invoke() ?: state.value).also { state.value = it } }
        }
        override fun onRootWorkIdle() = Unit
    }

    private class SuccessfulAnalyzer(
        private val analyzed: AnalyzedPackage,
    ) : AppAnalyzer {
        val analyzedUris = mutableListOf<Uri>()
        var portableKernel: PortablePackage.Kernel? = null
        var portableFailure: Throwable? = null

        var groups = listOf(InstallGroup(analyzed.metadata.packageName, analyzed, 1))
        override suspend fun analyzeSelection(uris: List<Uri>) = groups

        override suspend fun analyzePortable(uri: Uri): Result<PortablePackage> {
            analyzedUris += uri
            portableFailure?.let { return Result.failure(it) }
            return Result.success(portableKernel ?: PortablePackage.App(analyzed))
        }

        override suspend fun analyze(uri: Uri): Result<AnalyzedPackage> {
            analyzedUris += uri
            return Result.success(analyzed)
        }

        override fun discard(analyzed: AnalyzedPackage?) = Unit
    }

    private class FailingInstallerRepository(
        private val failure: Throwable?,
        private val installedRecordResult: InstalledPackageRecord? = null,
    ) : InstallerRepository {
        val calls = mutableListOf<InstallCall>()
        var onInstall: suspend () -> Unit = {}

        override suspend fun installedRecord(
            mode: InstallMode,
            target: FreezerUser?,
            pkg: String,
        ): InstalledPackageRecord? = installedRecordResult

        override suspend fun installPackage(
            staged: StagedPackage,
            uri: Uri,
            mode: InstallMode,
            canDowngrade: Boolean,
            grantAllPermissions: Boolean?,
            execution: PrivilegeExecutionContext,
            onInvocationStarted: () -> Unit,
            onInstallSucceeded: () -> Unit,
            bypassLowTargetSdkBlock: Boolean,
            packageLeaseHeldFor: String?,
            allowTestOnly: Boolean,
            options: InstallOptions,
        ) {
            onInvocationStarted()
            calls += InstallCall(staged, uri, mode, canDowngrade, grantAllPermissions, bypassLowTargetSdkBlock, allowTestOnly)
            if (failure != null) throw failure
            onInstall()
            onInstallSucceeded()
        }
    }

    private data class InstallCall(
        val staged: StagedPackage,
        val uri: Uri,
        val mode: InstallMode,
        val canDowngrade: Boolean,
        val grantAllPermissions: Boolean?,
        val bypassLowTargetSdkBlock: Boolean,
        val allowTestOnly: Boolean,
    )
}
