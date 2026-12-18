// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.repository

import android.net.Uri
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.FreezerUser
import com.valhalla.thor.domain.model.InstalledPackageRecord
import com.valhalla.thor.domain.model.PrivilegeExecutionContext
import com.valhalla.thor.domain.model.StagedPackage

enum class InstallMode {
    NORMAL,
    SHIZUKU,
    DHIZUKU,
    ROOT,
    EXTERNAL,
    WANDA
}

internal val InstallMode.supportsReviewedShellOptions: Boolean
    get() = this == InstallMode.ROOT || this == InstallMode.SHIZUKU || this == InstallMode.WANDA

/**
 * The Repository Contract.
 * The Domain layer doesn't care about PackageInstaller APIs, only that we can install a package.
 */
interface InstallerRepository {
    suspend fun installerSources(mode: InstallMode, target: FreezerUser?): List<InstallerSource> = emptyList()
    suspend fun installTargets(mode: InstallMode, staged: StagedPackage): List<FreezerUser> = emptyList()
    suspend fun installedRecord(mode: InstallMode, target: FreezerUser?, pkg: String): InstalledPackageRecord? = null


    /**
     * Install the already-staged [staged] bytes — the ones the user was shown. The URI is never
     * re-opened here; see [StagedPackage] for why.
     *
     * @param uri the original input, needed ONLY by [InstallMode.EXTERNAL], which hands the job
     *   to another installer app rather than installing anything itself (that app does its own
     *   read and shows its own confirmation, so the read-once rule is not ours to enforce there —
     *   and a private staging path is not something another app could open anyway).
     * @param grantAllPermissions the answer for THIS install to "grant every runtime permission
     *   the package declares, without asking" — `pm install-create -g`, the GH#445 flag. `null`,
     *   the default, means "no answer for this install, use the saved setting"; that is what every
     *   caller with no user in front of it wants, and it is why this is nullable rather than
     *   defaulting to `false` — a `false` default would silently override a user who had turned the
     *   setting on. The portable installer passes a concrete value because it shows the user a
     *   checkbox, seeded from the setting, that they may flip for one install without the setting
     *   changing underneath them. Reaches only the shell rungs; see `installViaSessionCommand`.
     * @param onInvocationStarted called after the repository has entered its install dispatcher and
     *   immediately before install work begins. It does not imply success; it lets cancellation-aware
     *   callers distinguish a call cancelled at dispatcher entry from one whose install path started.
     * @param onInstallSucceeded operation-local proof from this invocation's synchronous installer
     *   or matching session success callback, before OBB placement. Session success is also observed
     *   while draining cancellation. Invocation entry, global events and package presence are not
     *   proof. External chooser handoff does not call it because Thor does not own that install.
     * @param bypassLowTargetSdkBlock requests Android's low-target SDK install bypass. It is valid
     *   only for the Root and shell-backed Shizuku paths on Android 14 and later; unsupported modes
     *   are rejected before the install starts.
     * @param options package-specific choices captured when the user confirms the review.
     * @param allowTestOnly explicit consent for the selected manifest’s test-only declaration.
     * @param packageLeaseHeldFor the package whose operation lease the caller already owns for
     *   this whole call. Only the archive restore adapter may supply this; standalone installs
     *   leave it null. A resolved OBB package must match before acquisition can be bypassed.
     */
    suspend fun installPackage(
        staged: StagedPackage,
        uri: Uri,
        mode: InstallMode,
        canDowngrade: Boolean = false,
        grantAllPermissions: Boolean? = null,
        execution: PrivilegeExecutionContext = PrivilegeExecutionContext(),
        onInvocationStarted: () -> Unit = {},
        onInstallSucceeded: () -> Unit = {},
        bypassLowTargetSdkBlock: Boolean = false,
        packageLeaseHeldFor: String? = null,
        allowTestOnly: Boolean = false,
        options: InstallOptions = InstallOptions(),
    )
}
