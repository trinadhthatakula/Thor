// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.settings

import com.valhalla.thor.domain.model.FontPreset
import com.valhalla.thor.domain.model.FreezeCandidate
import com.valhalla.thor.domain.model.FreezeProfile
import com.valhalla.thor.domain.model.FreezeState
import com.valhalla.thor.domain.model.MultiAppActionId
import com.valhalla.thor.domain.model.MultiAppActionLayout
import com.valhalla.thor.domain.model.NavigationBarPreferences
import com.valhalla.thor.domain.model.NavigationPlacement
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchRejection
import com.valhalla.thor.domain.model.PrivilegeSweepLaunchResult
import com.valhalla.thor.domain.model.PrivilegeSweepOperation
import com.valhalla.thor.domain.model.PrivilegeSweepSource
import com.valhalla.thor.domain.model.TaskQueueKind
import com.valhalla.thor.domain.model.ThemeMode
import com.valhalla.thor.domain.model.UserPreferences
import com.valhalla.thor.domain.repository.AnyFileOpenerController
import com.valhalla.thor.presentation.FakeAppShortcutController
import com.valhalla.thor.presentation.FakeAuthCapability
import com.valhalla.thor.presentation.FakeContext
import com.valhalla.thor.presentation.FakeFreezeProfileRepository
import com.valhalla.thor.presentation.FakeFreezerRepository
import com.valhalla.thor.presentation.FakePreferenceRepository
import com.valhalla.thor.presentation.FakePrivilegeSweepController
import com.valhalla.thor.presentation.FakePrivilegeStateProvider
import com.valhalla.thor.presentation.MainDispatcherRule
import com.valhalla.thor.presentation.navigation.TaskNavigationRequest
import com.valhalla.thor.presentation.navigation.TaskNavigationTargets
import com.valhalla.thor.presentation.privilegeSweepResolver
import com.valhalla.thor.presentation.queue.ProvisionalTaskIdentity
import com.valhalla.thor.presentation.queue.ProvisionalTaskIdentityRegistry
import com.valhalla.thor.util.LocaleManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    @Test
    fun `disable switch stops shortcuts and re-enables them when turned off`() = runTest {
        val preferences = FakePreferenceRepository()
        val shortcuts = FakeAppShortcutController()
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
            shortcuts = shortcuts,
        )

        vm.setDisableShortcuts(true)
        runCurrent()
        assertTrue(preferences.userPreferences.first().disableShortcuts)
        assertEquals(listOf(false), shortcuts.shortcutSyncs)

        vm.setDisableShortcuts(false)
        runCurrent()
        assertFalse(preferences.userPreferences.first().disableShortcuts)
        assertEquals(listOf(false, true), shortcuts.shortcutSyncs)
    }

    @Test
    fun `settings render preferences before readiness and follow shared privilege changes`() = runTest {
        val initial = UserPreferences(themeMode = ThemeMode.DARK, preferredPrivilegeMode = PrivilegeMode.ROOT)
        val privileges = FakePrivilegeStateProvider()
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = FakePreferenceRepository(initial),
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
            privileges = privileges,
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()
        assertEquals(initial, vm.uiState.value.prefs)
        assertFalse(vm.uiState.value.isRootAvailable)

        privileges.emit(PrivilegeState(root = true, active = PrivilegeMode.ROOT, isReady = true))
        runCurrent()
        assertTrue(vm.uiState.value.isRootAvailable)
        assertTrue(vm.uiState.value.canFixStore)

        privileges.emit(
            PrivilegeState(shizuku = true, dhizuku = true, active = PrivilegeMode.SHIZUKU, isReady = true),
        )
        runCurrent()
        assertFalse(vm.uiState.value.isRootAvailable)
        assertTrue(vm.uiState.value.isShizukuAvailable)
        assertTrue(vm.uiState.value.isDhizukuAvailable)
        assertTrue(vm.uiState.value.canGrantPermissionsOnInstall)
        assertEquals(initial, vm.uiState.value.prefs)

        privileges.emit(PrivilegeState(isReady = true))
        runCurrent()
        assertFalse(vm.uiState.value.canFixStore)
        assertFalse(vm.uiState.value.canGrantPermissionsOnInstall)
    }

    @Test
    fun `restore all opens provisional before resolving and accepts canonical task`() = runTest {
        val freezer = FakeFreezerRepository(setOf("z", "active", "a"))
        val preferences = FakePreferenceRepository()
        val controller = FakePrivilegeSweepController().apply {
            nextLaunchResult = PrivilegeSweepLaunchResult.Accepted(
                requestId = CANONICAL_REQUEST_ID,
                workId = WORK_ID,
                coalesced = true,
            )
        }
        val candidates = mapOf(
            "z" to FreezeCandidate(FreezeState.FROZEN),
            "active" to FreezeCandidate(FreezeState.ACTIVE),
            "a" to FreezeCandidate(FreezeState.FROZEN),
        )
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val vm = viewModel(freezer, preferences, controller, candidates, targets)
        runCurrent()

        vm.unfreezeAll()

        val open = targets.requests.first() as TaskNavigationRequest.OpenProvisional
        assertEquals(
            ProvisionalTaskIdentity(
                queueKind = TaskQueueKind.PRIVILEGE,
                operationId = PrivilegeSweepOperation.UNFREEZE.name,
            ),
            open.identity,
        )
        assertTrue(controller.launched.isEmpty())

        runCurrent()

        val spec = controller.launched.single()
        assertEquals(open.taskId, controller.launchedRequestIds.single())
        assertEquals(PrivilegeSweepOperation.UNFREEZE, spec.operation)
        assertEquals(listOf("a", "z"), spec.packageNames)
        assertEquals(10, spec.userId)
        assertEquals(PrivilegeSweepSource.SETTINGS, spec.source)
        assertEquals(
            TaskNavigationRequest.Accepted(open.taskId, CANONICAL_REQUEST_ID),
            targets.requests.first(),
        )
    }

    @Test
    fun `restore all rejection rejects the exact provisional task`() = runTest {
        val freezer = FakeFreezerRepository(setOf("a"))
        val preferences = FakePreferenceRepository()
        val controller = FakePrivilegeSweepController().apply {
            nextLaunchResult = PrivilegeSweepLaunchResult.Rejected(
                PrivilegeSweepLaunchRejection.NoPrivilege
            )
        }
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val vm = viewModel(
            freezer = freezer,
            preferences = preferences,
            controller = controller,
            candidates = mapOf("a" to FreezeCandidate(FreezeState.FROZEN)),
            targets = targets,
        )
        runCurrent()

        vm.unfreezeAll()
        val open = targets.requests.first() as TaskNavigationRequest.OpenProvisional
        runCurrent()

        assertEquals(open.taskId, controller.launchedRequestIds.single())
        assertEquals(
            TaskNavigationRequest.Rejected(open.taskId),
            targets.requests.first(),
        )
    }

    @Test
    fun `settings recovery includes an app managed only through a profile`() = runTest {
        val controller = FakePrivilegeSweepController()
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = FakePreferenceRepository(),
            controller = controller,
            candidates = mapOf("profile.app" to FreezeCandidate(FreezeState.FROZEN)),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
            profiles = FakeFreezeProfileRepository(listOf(FreezeProfile(1, "Games", listOf("profile.app")))),
        )

        vm.unfreezeAll()
        runCurrent()

        assertEquals(listOf("profile.app"), controller.launched.single().packageNames)
    }

    @Test
    fun `restore all launch exception rejects the exact provisional task`() = runTest {
        val controller = FakePrivilegeSweepController().apply {
            launchFailure = IllegalStateException("acceptance failed")
        }
        val targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry())
        val requests = mutableListOf<TaskNavigationRequest>()
        backgroundScope.launch(mainDispatcherRule.dispatcher) {
            targets.requests.collect(requests::add)
        }
        val vm = viewModel(
            freezer = FakeFreezerRepository(setOf("a")),
            preferences = FakePreferenceRepository(),
            controller = controller,
            candidates = mapOf("a" to FreezeCandidate(FreezeState.FROZEN)),
            targets = targets,
        )
        runCurrent()

        vm.unfreezeAll()
        runCurrent()

        assertEquals(2, requests.size)
        val open = requests[0] as TaskNavigationRequest.OpenProvisional
        assertEquals(TaskNavigationRequest.Rejected(open.taskId), requests[1])
    }

    @Test
    fun `legacy APK install setting is persisted through preferences`() = runTest {
        val preferences = FakePreferenceRepository()
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()
        assertEquals(false, vm.uiState.value.prefs.allowLegacyApkInstall)

        vm.setAllowLegacyApkInstall(true)
        runCurrent()

        assertTrue(vm.uiState.value.prefs.allowLegacyApkInstall)
    }

    @Test
    fun `font selection follows the saved preference and keeps other appearance settings`() = runTest {
        val initial = UserPreferences(themeMode = ThemeMode.DARK, useAmoled = true)
        val preferences = FakePreferenceRepository(initial)
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()

        vm.setFontPreset(FontPreset.SYSTEM)
        runCurrent()

        assertEquals(initial.copy(fontPreset = FontPreset.SYSTEM), vm.uiState.value.prefs)
        assertEquals(FontPreset.SYSTEM, preferences.userPreferences.first().fontPreset)
    }

    @Test
    fun `failed font write keeps the saved selection and reports the write failure`() = runTest {
        val preferences = FakePreferenceRepository(writesFail = true)
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()

        vm.setFontPreset(FontPreset.SYSTEM)
        runCurrent()

        assertEquals(FontPreset.ASGARD, vm.uiState.value.prefs.fontPreset)
        assertTrue(preferences.writeFailureLatched)
    }

    @Test
    fun `multi-app edits follow saved layouts and reset only the selected toolbar`() = runTest {
        val initial = UserPreferences(themeMode = ThemeMode.DARK)
        val preferences = FakePreferenceRepository(initial)
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()
        val appListOrder = MultiAppActionLayout.APP_LIST.defaultOrder.reversed()
        val freezerOrder = MultiAppActionLayout.FREEZER.defaultOrder.reversed()

        vm.setMultiAppActionsOrder(MultiAppActionLayout.APP_LIST, appListOrder)
        vm.setMultiAppActionVisibility(MultiAppActionLayout.APP_LIST, MultiAppActionId.SHARE, false)
        vm.setMultiAppActionsOrder(MultiAppActionLayout.FREEZER, freezerOrder)
        vm.setMultiAppActionVisibility(MultiAppActionLayout.FREEZER, MultiAppActionId.UNINSTALL, false)
        runCurrent()

        val saved = initial.copy(
            appListMultiActionsOrder = appListOrder,
            hiddenAppListMultiActions = setOf(MultiAppActionId.SHARE),
            freezerMultiActionsOrder = freezerOrder,
            hiddenFreezerMultiActions = setOf(MultiAppActionId.UNINSTALL),
        )
        assertEquals(saved, vm.uiState.value.prefs)

        vm.resetMultiAppActionsCustomization(MultiAppActionLayout.APP_LIST)
        runCurrent()

        assertEquals(
            saved.copy(
                appListMultiActionsOrder = MultiAppActionLayout.APP_LIST.defaultOrder,
                hiddenAppListMultiActions = emptySet(),
            ),
            vm.uiState.value.prefs,
        )
    }

    @Test
    fun `failed multi-app preference writes keep the saved toolbar and report failure`() = runTest {
        val initial = UserPreferences(hiddenFreezerMultiActions = setOf(MultiAppActionId.SHARE))
        val preferences = FakePreferenceRepository(initial, writesFail = true)
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )
        backgroundScope.launch(mainDispatcherRule.dispatcher) { vm.uiState.collect {} }
        runCurrent()

        vm.setMultiAppActionsOrder(
            MultiAppActionLayout.FREEZER,
            MultiAppActionLayout.FREEZER.defaultOrder.reversed(),
        )
        vm.setMultiAppActionVisibility(MultiAppActionLayout.FREEZER, MultiAppActionId.UNINSTALL, false)
        vm.resetMultiAppActionsCustomization(MultiAppActionLayout.FREEZER)
        runCurrent()

        assertEquals(initial, vm.uiState.value.prefs)
        assertTrue(preferences.writeFailureLatched)
    }

    /** Apply must report disk failure without replacing the saved style or unrelated preferences. */
    @Test
    fun `navigation apply reports the write outcome and preserves settings when writing fails`() = runTest {
        val initial = UserPreferences(themeMode = ThemeMode.DARK)
        val draft = NavigationBarPreferences(placement = NavigationPlacement.FLOATING, spacing = 99)
        for (writesFail in listOf(false, true)) {
            val preferences = FakePreferenceRepository(initial, writesFail = writesFail)
            val vm = viewModel(
                freezer = FakeFreezerRepository(),
                preferences = preferences,
                controller = FakePrivilegeSweepController(),
                candidates = emptyMap(),
                targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
            )

            assertEquals(!writesFail, vm.applyNavigationBarPreferences(draft))
            assertEquals(
                if (writesFail) initial else initial.copy(navigationBar = draft.normalized()),
                preferences.userPreferences.first(),
            )
            assertEquals(writesFail, preferences.writeFailureLatched)
        }
    }

    @Test
    fun `setAutoReinstallInstallerPackage saves custom installer and resets Play Store to null`() = runTest {
        val preferences = FakePreferenceRepository()
        val vm = viewModel(
            freezer = FakeFreezerRepository(),
            preferences = preferences,
            controller = FakePrivilegeSweepController(),
            candidates = emptyMap(),
            targets = TaskNavigationTargets(ProvisionalTaskIdentityRegistry()),
        )

        vm.setAutoReinstallInstallerPackage("org.fdroid.fdroid")
        runCurrent()
        assertEquals("org.fdroid.fdroid", preferences.userPreferences.first().autoReinstallInstallerPackage)

        vm.setAutoReinstallInstallerPackage(com.valhalla.thor.domain.model.Installers.PLAY_STORE)
        runCurrent()
        assertEquals(null, preferences.userPreferences.first().autoReinstallInstallerPackage)
    }

    private fun viewModel(
        freezer: FakeFreezerRepository,
        preferences: FakePreferenceRepository,
        controller: FakePrivilegeSweepController,
        candidates: Map<String, FreezeCandidate>,
        targets: TaskNavigationTargets,
        profiles: FakeFreezeProfileRepository = FakeFreezeProfileRepository(),
        privileges: FakePrivilegeStateProvider = FakePrivilegeStateProvider(),
        shortcuts: FakeAppShortcutController = FakeAppShortcutController(),
    ): SettingsViewModel = SettingsViewModel(
        preferenceRepository = preferences,
        privilegeState = privileges,
        biometricHelper = FakeAuthCapability(),
        localeManager = LocaleManager(FakeContext(File("/tmp"))),
        sweepResolver = privilegeSweepResolver(
            freezerRepository = freezer,
            freezeProfileRepository = profiles,
            preferenceRepository = preferences,
            candidates = candidates,
            userId = 10,
        ),
        sweepController = controller,
        taskNavigationTargets = targets,
        appShortcuts = shortcuts,
        anyFileOpenerController = object : AnyFileOpenerController {
            override suspend fun isEnabled(): Boolean = false
            override suspend fun setEnabled(enabled: Boolean) = Unit
        },
        ioDispatcher = mainDispatcherRule.dispatcher,
    )

    private companion object {
        val CANONICAL_REQUEST_ID: UUID =
            UUID.fromString("22222222-2222-2222-2222-222222222222")
        val WORK_ID: UUID = UUID.fromString("33333333-3333-3333-3333-333333333333")
    }
}
