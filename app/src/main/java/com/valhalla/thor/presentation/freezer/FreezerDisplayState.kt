// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.freezer

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import com.valhalla.thor.domain.model.AppInfo
import com.valhalla.thor.domain.model.importableDisabledApps
import com.valhalla.thor.domain.model.isActive
import com.valhalla.thor.domain.model.isFrozen
import com.valhalla.thor.domain.model.matchesSearchQuery

internal data class FreezerDisplayState(
    val matchingApps: List<AppInfo>,
    val displayedApps: List<AppInfo>,
    val selectedApps: List<AppInfo>,
    val hasSelection: Boolean,
    val appsToFreeze: List<AppInfo>,
    val appsToUnfreeze: List<AppInfo>,
    val hasEnabled: Boolean,
    val hasDisabled: Boolean,
    val disabledAppsNotInFreezer: List<AppInfo>,
)

internal fun deriveFreezerDisplayState(state: FreezerUiState): FreezerDisplayState {
    val matchingApps = (if (state.searchQuery.isBlank()) {
        state.freezerApps
    } else {
        state.freezerApps.filter { it.matchesSearchQuery(state.searchQuery) }
    }).sortedBy { it.appName }
    val displayedApps = matchingApps.filter(state.appListType::includes)
    val selectedApps = displayedApps.filter { it.packageName in state.multiSelection }
    // Only the unselected toolbar can span app types. Search and watchlist membership still apply.
    val bulkTargets = if (state.bulkFreezerBothAppTypes) matchingApps else displayedApps
    val appsToFreeze = bulkTargets.filter { it.isActive }
    val appsToUnfreeze = bulkTargets.filter { it.isFrozen }
    val disabledAppsNotInFreezer = importableDisabledApps(state.allInstalledApps, state.freezerPackageNames)
    return FreezerDisplayState(
        matchingApps = matchingApps,
        displayedApps = displayedApps,
        selectedApps = selectedApps,
        hasSelection = selectedApps.isNotEmpty(),
        appsToFreeze = appsToFreeze,
        appsToUnfreeze = appsToUnfreeze,
        hasEnabled = appsToFreeze.isNotEmpty(),
        hasDisabled = appsToUnfreeze.isNotEmpty(),
        disabledAppsNotInFreezer = disabledAppsNotInFreezer,
    )
}

internal sealed interface FreezerSheetOverlay {
    data object None : FreezerSheetOverlay
    data object Manage : FreezerSheetOverlay
    data object Settings : FreezerSheetOverlay
    data object Profiles : FreezerSheetOverlay
    data object ImportDisabled : FreezerSheetOverlay
    data class ProfileEditor(
        val profileId: Long,
        val seed: Set<String>,
        val returnsToList: Boolean,
        val session: Int,
    ) : FreezerSheetOverlay
}

internal val FreezerSheetOverlaySaver: Saver<FreezerSheetOverlay, Any> = mapSaver(
    save = { overlay ->
        when (overlay) {
            FreezerSheetOverlay.None -> mapOf("kind" to "none")
            FreezerSheetOverlay.Manage -> mapOf("kind" to "manage")
            FreezerSheetOverlay.Settings -> mapOf("kind" to "settings")
            FreezerSheetOverlay.Profiles -> mapOf("kind" to "profiles")
            FreezerSheetOverlay.ImportDisabled -> mapOf("kind" to "import")
            is FreezerSheetOverlay.ProfileEditor -> mapOf(
                "kind" to "editor",
                "profileId" to overlay.profileId,
                "seed" to ArrayList(overlay.seed),
                "returnsToList" to overlay.returnsToList,
                "session" to overlay.session,
            )
        }
    },
    restore = { map ->
        when (map["kind"] as? String) {
            "manage" -> FreezerSheetOverlay.Manage
            "settings" -> FreezerSheetOverlay.Settings
            "profiles" -> FreezerSheetOverlay.Profiles
            "import" -> FreezerSheetOverlay.ImportDisabled
            "editor" -> FreezerSheetOverlay.ProfileEditor(
                profileId = map["profileId"] as Long,
                seed = (map["seed"] as? List<*>)?.filterIsInstance<String>()?.toSet().orEmpty(),
                returnsToList = map["returnsToList"] as Boolean,
                session = map["session"] as Int,
            )
            else -> FreezerSheetOverlay.None
        }
    },
)
