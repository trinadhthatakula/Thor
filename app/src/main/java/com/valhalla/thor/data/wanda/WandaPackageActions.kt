// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import java.io.IOException
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import android.annotation.SuppressLint
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.valhalla.superuser.utils.escapeForShell
import com.valhalla.thor.data.freezer.AppFreezeStateReader
import com.valhalla.thor.data.freezer.normalizeFreezerShellOwner
import com.valhalla.thor.data.gateway.AndroidReinstallStateReader
import com.valhalla.thor.data.gateway.ReinstallPostconditionVerifier
import com.valhalla.thor.R
import com.valhalla.thor.data.source.local.backgroundRestrictionCommand
import com.valhalla.thor.data.source.local.clearAppDataCommand
import com.valhalla.thor.data.source.local.forceStopCommand
import com.valhalla.thor.data.source.local.uninstallCommand
import com.valhalla.thor.data.source.local.SuspensionMarkers
import com.valhalla.thor.data.source.local.isEffectivelyEnabled
import com.valhalla.thor.data.source.local.knownThorSuspendDialogs
import com.valhalla.thor.data.source.local.pmPathCommand
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.OwnedSuspensionSnapshot
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.model.SuspensionChange
import com.valhalla.thor.domain.model.SuspensionOwner
import com.valhalla.thor.domain.model.changeOwnedSuspension
import com.valhalla.thor.domain.model.isUsablePackageName
import com.valhalla.thor.rootservice.SuspensionReadbackProtocol
import com.valhalla.thor.rootservice.parseSuspensionDump
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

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

    suspend fun forceStop(name: String) = connection.withShell {
        target(name)
        command(forceStopCommand(name, thorUserId))
        check(info(name).flags and ApplicationInfo.FLAG_STOPPED != 0) { "Android did not stop $name" }
    }

    suspend fun clearData(name: String) = connection.withShell {
        target(name)
        val reply = command(clearAppDataCommand(name, thorUserId), 90_000)
        check(reply == "Success") { "Android refused to clear data for $name: $reply" }
    }

    suspend fun clearAllCaches(targetBytes: Long?) = connection.withShell {
        val bytes = requireNotNull(targetBytes) { context.getString(R.string.clear_all_caches_requires_usage_access) }
        command("pm trim-caches $bytes", 300_000)
        Unit
    }

    suspend fun restrict(name: String, restricted: Boolean) = connection.withShell {
        target(name)
        command(backgroundRestrictionCommand(name, thorUserId, restricted))
        val expected = if (restricted) "ignore" else "allow"
        val reply = command("cmd appops get --user $thorUserId $name RUN_ANY_IN_BACKGROUND")
        val modes = reply.lines().map { it.substringBefore(';').trim() }
        val uidMode = modes.firstOrNull { it.startsWith("Uid mode: RUN_ANY_IN_BACKGROUND: ") }
            ?.substringAfterLast(": ")
        val packageMatches = "RUN_ANY_IN_BACKGROUND: $expected" in modes || "Default mode: $expected" in modes
        check(packageMatches && (uidMode == null || uidMode == "allow" || uidMode == expected)) {
            "Android did not apply the background restriction for $name"
        }
    }

    suspend fun uninstall(name: String) = connection.withShell {
        target(name)
        val reply = command(uninstallCommand(name, thorUserId), 90_000)
        check(reply == "Success") { "Android refused to uninstall $name: $reply" }
        check(command(packageCheckCommand(name, thorUserId)).lineSequence().none { it == "package:$name" }) {
            "$name is still installed for this user"
        }
    }

    suspend fun permission(name: String, permission: String, grant: Boolean) = connection.withShell {
        require(isUsablePackageName(name) && isUsablePackageName(permission))
        val action = if (grant) "grant" else "revoke"
        command("pm $action --user $thorUserId $name $permission")
        check((pm.checkPermission(permission, name) == PackageManager.PERMISSION_GRANTED) == grant) {
            "Android did not $action $permission for $name"
        }
    }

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

    suspend fun reinstall(
        name: String,
        installerPackage: String = Installers.PLAY_STORE,
        onCommitted: () -> Unit = {},
    ) = connection.withShell {
        target(name)
        require(isUsablePackageName(installerPackage))
        val user = thorUserId
        val lines = command(pmPathCommand(name.escapeForShell(), user)).lineSequence().filter { it.isNotBlank() }.toList()
        check(lines.isNotEmpty() && lines.all { it.startsWith("package:/") && it.endsWith(".apk") }) {
            "Android did not return the installed APK paths for $name"
        }
        val allowTestOnly = (info(name).flags and ApplicationInfo.FLAG_TEST_ONLY) != 0
        // Stage each split separately so the combined paths cannot exceed WADB's command limit.
        installSession(
            create = wandaReinstallSessionCreateCommand(installerPackage, user, allowTestOnly),
            onCommitted = onCommitted,
        ) { id ->
            lines.forEachIndexed { index, line ->
                val apk = line.removePrefix("package:").escapeForShell()
                command("pm install-write $id split$index.apk $apk", 90_000)
            }
        }
        verifier.verify(name, user, installerPackage).getOrThrow()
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

    private suspend fun WandaShell.readSuspension(name: String): OwnedSuspensionSnapshot? {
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

/** Each split gets its own bounded shell request and a read grant for its app-private staged copy. */
internal suspend fun WandaConnection.installApks(context: Context, files: List<File>, create: String) = withShell {
    installSession(create) { id ->
        files.forEachIndexed { index, file ->
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.grantUriPermission("com.android.shell", uri, read)
            try {
                val source = "content read --user $thorUserId --uri ${uri.toString().escapeForShell()}"
                val size = file.length()
                check(size > 0) { "Empty staged APK" }
                val result = command("set -o pipefail; $source | pm install-write -S $size $id split$index.apk -", 300_000)
                check(result.startsWith("Success")) { result }
            } finally {
                context.revokeUriPermission("com.android.shell", uri, read)
            }
        }
    }
}

internal suspend fun WandaShell.installSession(
    create: String,
    onCommitted: () -> Unit = {},
    write: suspend (String) -> Unit,
) {
    val reply = command(create)
    val id = requireNotNull(INSTALL_SESSION.matchEntire(reply)?.groupValues?.get(1)) {
        "Android did not create an install session: $reply"
    }
    try {
        write(id)
        val result = try {
            command("pm install-commit $id", 120_000)
        } catch (lostReply: IOException) {
            throw InstallSessionUnresolved(
                "Wireless debugging disconnected during installation. Check whether Android installed the app before retrying.",
                lostReply,
            )
        }
        check(result == "Success") { result }
        onCommitted()
    } catch (failure: Exception) {
        try {
            withContext(NonCancellable) { command("pm install-abandon $id") }
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
}

internal fun wandaReinstallSessionCreateCommand(
    installerPackage: String,
    userId: Int,
    allowTestOnly: Boolean,
): String {
    val testOnlyFlag = if (allowTestOnly) " -t" else ""
    return "pm install-create -r$testOnlyFlag -i $installerPackage --user $userId --install-reason 0"
}
