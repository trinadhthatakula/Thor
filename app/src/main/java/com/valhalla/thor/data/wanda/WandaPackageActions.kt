// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.valhalla.superuser.utils.escapeForShell
import com.valhalla.thor.data.freezer.AppFreezeStateReader
import com.valhalla.thor.data.freezer.normalizeFreezerShellOwner
import com.valhalla.thor.data.gateway.AndroidReinstallStateReader
import com.valhalla.thor.data.gateway.ReinstallPostconditionVerifier
import com.valhalla.thor.data.source.local.SuspensionMarkers
import com.valhalla.thor.data.source.local.isEffectivelyEnabled
import com.valhalla.thor.data.source.local.knownThorSuspendDialogs
import com.valhalla.thor.data.source.local.pmPathCommand
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.OwnedSuspensionSnapshot
import com.valhalla.thor.domain.model.SuspensionChange
import com.valhalla.thor.domain.model.SuspensionOwner
import com.valhalla.thor.domain.model.changeOwnedSuspension
import com.valhalla.thor.domain.model.isUsablePackageName
import com.valhalla.thor.rootservice.SuspensionReadbackProtocol
import com.valhalla.thor.rootservice.parseSuspensionDump

private val INSTALL_SESSION = Regex("""Success: created install session \[(\d+)\]""")

internal class WandaPackageActions(private val context: Context, private val connection: WandaConnection) {
    private val markers = SuspensionMarkers(context)
    private val disabled = context.getSharedPreferences("wanda_disabled_apps", Context.MODE_PRIVATE)
    private val verifier = ReinstallPostconditionVerifier(AndroidReinstallStateReader(context))
    private val pm get() = context.packageManager

    private fun target(name: String) {
        require(isUsablePackageName(name) && name != context.packageName)
    }

    @Suppress("DEPRECATION")
    private fun info(name: String): ApplicationInfo = pm.getApplicationInfo(name, AppFreezeStateReader.MATCH_FLAGS)

    // Record the setting durably before disabling. A lost reply can then be reconciled and
    // a later restore can still distinguish manifest default from explicitly enabled.
    @SuppressLint("UseKtx")
    suspend fun disable(name: String, freeze: Boolean) = connection.withShell {
        target(name)
        val user = thorUserId
        var app = info(name)
        if (!freeze && app.flags and ApplicationInfo.FLAG_INSTALLED == 0 && app.flags and ApplicationInfo.FLAG_SYSTEM != 0) {
            command("pm install-existing --user $user $name")
            app = info(name)
        }
        check(app.flags and ApplicationInfo.FLAG_INSTALLED != 0) { "Package is absent for user $user" }
        val before = pm.getApplicationEnabledSetting(name)
        if (freeze) {
            if (before == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER && !app.isEffectivelyEnabled) return@withShell
            check(app.isEffectivelyEnabled && before in 0..1) { "Package is already disabled by another setting" }
            check(disabled.edit().putInt(name, before).commit())
            command("pm disable-user --user $user $name")
            check(pm.getApplicationEnabledSetting(name) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
                !info(name).isEffectivelyEnabled) { "Android did not disable $name" }
        } else {
            if (!app.isEffectivelyEnabled) {
                val previous = disabled.getInt(name, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                val action = if (previous == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) "default-state" else "enable"
                command("pm $action --user $user $name")
                check(pm.getApplicationEnabledSetting(name) == previous && info(name).isEffectivelyEnabled) {
                    "Android did not restore $name"
                }
            }
            if (disabled.contains(name)) check(disabled.edit().remove(name).commit())
        }
    }

    suspend fun reinstall(name: String) = connection.withShell {
        target(name)
        val user = thorUserId
        val lines = command(pmPathCommand(name.escapeForShell(), user)).lineSequence().filter { it.isNotBlank() }.toList()
        check(lines.isNotEmpty() && lines.all { it.startsWith("package:/") && it.endsWith(".apk") }) {
            "Android did not return the installed APK paths for $name"
        }
        // Stage each split separately so the combined paths cannot exceed WADB's command limit.
        val session = command("pm install-create -r -i com.android.vending --user $user --install-reason 0")
        val id = requireNotNull(INSTALL_SESSION.matchEntire(session)?.groupValues?.get(1)) {
            "Android did not return an install session"
        }
        try {
            lines.forEachIndexed { index, line ->
                val apk = line.removePrefix("package:").escapeForShell()
                command("pm install-write $id split$index.apk $apk", 90_000)
            }
            check(command("pm install-commit $id", 90_000) == "Success") { "Android did not commit the reinstall" }
        } catch (failure: Exception) {
            try {
                command("pm install-abandon $id")
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        verifier.verify(name, user).getOrThrow()
    }

    suspend fun ownedSuspension(name: String): Boolean? = connection.withShell {
        target(name)
        readSuspension(name)?.thorOwners?.isNotEmpty()
    }

    suspend fun suspendApp(name: String, desired: Boolean): SuspensionChange = connection.withShell {
        target(name)
        val user = thorUserId
        val actor = shellActor(user)
        if (desired) markers.readToken(name, user)
        changeOwnedSuspension(desired, Build.VERSION.SDK_INT, actor,
            read = { readSuspension(name) },
            write = { _, suspended -> command(wandaSuspensionCommand(markers, name, user, suspended)) },
            canWrite = { it == actor })
    }

    private fun WandaShell.readSuspension(name: String): OwnedSuspensionSnapshot? {
        val app = info(name)
        if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) return null
        if (app.flags and ApplicationInfo.FLAG_SUSPENDED == 0) return OwnedSuspensionSnapshot(emptySet(), emptySet())
        val user = thorUserId
        val actor = shellActor(user)
        val parsed = parseSuspensionDump(command("dumpsys package $name"), name, user, Build.VERSION.SDK_INT,
            trustedStringOwners = setOf(actor.packageName, context.packageName),
            trustedDialogs = knownThorSuspendDialogs(context))
        if (parsed.status != SuspensionReadbackProtocol.STATUS_SUSPENDED) return null
        val owners = normalizeFreezerShellOwner(parsed.owners.map { SuspensionOwner(it.packageName, it.userId) }.toSet(),
            actor, user) ?: return null
        val token = markers.token(name, user)
        val owned = owners.filterTo(mutableSetOf()) { owner ->
            owner == SuspensionOwner(context.packageName, user) ||
                owner == actor && token != null && markers.readToken(name, user) == token
        }
        return OwnedSuspensionSnapshot(owners, owned)
    }
}

internal fun shellActor(targetUser: Int) = SuspensionOwner("com.android.shell", if (Build.VERSION.SDK_INT >= 35) 0 else targetUser)

internal fun wandaSuspensionCommand(markers: SuspensionMarkers, name: String, user: Int, suspended: Boolean): String {
    require(isUsablePackageName(name) && user >= 0)
    if (!suspended) return "pm unsuspend --user $user $name"
    val token = requireNotNull(markers.extras(name, user).getString(SuspensionMarkers.KEY))
    return "pm suspend --user $user --les ${SuspensionMarkers.KEY} ${token.escapeForShell()} $name"
}
