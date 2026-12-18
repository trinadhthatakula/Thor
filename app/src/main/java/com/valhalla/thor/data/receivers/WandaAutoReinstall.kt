// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.receivers

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.valhalla.thor.data.repository.ReviewedInstallerChoices
import com.valhalla.thor.data.repository.readInstallerOfRecord
import com.valhalla.thor.data.wanda.WandaConnection
import com.valhalla.thor.data.wanda.WandaPackageActions
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.model.PackageLeaseResult
import com.valhalla.thor.domain.model.PackageOperationOwner
import com.valhalla.thor.domain.model.PrivilegeExecutionTimeouts
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.repository.PackageOperationCoordinator
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.util.Logger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.koin.core.annotation.Single

@Single
internal class WandaAutoReinstall(
    private val context: Context,
    private val connection: WandaConnection,
    private val preferences: PreferenceRepository,
    private val privileges: PrivilegeStateProvider,
    private val operations: PackageOperationCoordinator,
) {
    private val actions = WandaPackageActions(context, connection)
    internal val refusedInstallations = ConcurrentHashMap<String, Set<Long>>()

    @Suppress("DEPRECATION")
    fun candidateStamp(pkg: String, targetInstaller: String = Installers.PLAY_STORE): Long? {
        if (pkg == context.packageName) return null
        val pm = context.packageManager
        return try {
            val info = pm.getPackageInfo(pkg, 0)
            val app = info.applicationInfo ?: return null
            if (app.flags and ApplicationInfo.FLAG_SYSTEM != 0 || pm.readInstallerOfRecord(pkg) == targetInstaller)
                null else info.lastUpdateTime
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    suspend fun run(pkg: String, eventStamp: Long) {
        try {
            val lease = operations.withPackageLease(pkg, PackageOperationOwner.REINSTALL, PrivilegeExecutionTimeouts.SWEEP_ADMISSION) {
                val prefs = preferences.userPreferences.first()
                val targetInstaller = prefs.autoReinstallInstallerPackage ?: Installers.PLAY_STORE
                if (!prefs.autoReinstallEnabled ||
                    ReviewedInstallerChoices.appliesTo(context, pkg) ||
                    privileges.state.value.active != PrivilegeMode.WANDA || !connection.state.value.connected ||
                    isWandaReinstallRefused(refusedInstallations, pkg, targetInstaller, eventStamp) ||
                    candidateStamp(pkg, targetInstaller) != eventStamp
                ) return@withPackageLease

                var sessionCommitted = false
                try {
                    actions.reinstall(pkg, targetInstaller) { sessionCommitted = true }
                    check(context.packageManager.readInstallerOfRecord(pkg) == targetInstaller)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    // Only reread the stamp when the commit ran (or disconnected during commit), so
                    // a pre-commit failure never captures a concurrent external update's timestamp.
                    val commitAttempted = sessionCommitted || failure is InstallSessionUnresolved
                    recordWandaReinstallFailure(
                        refusals = refusedInstallations,
                        pkg = pkg,
                        targetInstaller = targetInstaller,
                        eventStamp = eventStamp,
                        commitAttempted = commitAttempted,
                        readCurrentStamp = { candidateStamp(pkg, targetInstaller) },
                    )
                    throw failure
                }
                clearWandaReinstallRefusals(refusedInstallations, pkg)
                Logger.i("WandaAutoReinstall", "Verified $targetInstaller installer for $pkg")
            }
            if (lease is PackageLeaseResult.Busy) Logger.w("WandaAutoReinstall", "Package is busy: $pkg")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Logger.e("WandaAutoReinstall", "Could not verify installer attribution for $pkg", failure)
        }
    }
}

internal fun wandaReinstallRefusalKey(pkg: String, targetInstaller: String): String = "$pkg|$targetInstaller"

internal fun isWandaReinstallRefused(
    refusals: Map<String, Set<Long>>,
    pkg: String,
    targetInstaller: String,
    stamp: Long,
): Boolean = refusals[wandaReinstallRefusalKey(pkg, targetInstaller)]?.contains(stamp) == true

internal fun recordWandaReinstallFailure(
    refusals: MutableMap<String, Set<Long>>,
    pkg: String,
    targetInstaller: String,
    eventStamp: Long,
    commitAttempted: Boolean = true,
    readCurrentStamp: () -> Long?,
) {
    val key = wandaReinstallRefusalKey(pkg, targetInstaller)
    val observed = if (commitAttempted) readCurrentStamp() else null
    refusals[key] = buildSet {
        add(eventStamp)
        if (observed != null) add(observed)
    }
}

internal fun clearWandaReinstallRefusals(
    refusals: MutableMap<String, Set<Long>>,
    pkg: String,
) {
    val prefix = "$pkg|"
    refusals.keys.filter { it.startsWith(prefix) }.forEach { refusals.remove(it) }
}
