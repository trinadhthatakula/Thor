// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.util.LruCache
import com.valhalla.thor.BuildConfig
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.ShellCommandTimedOut

/** Package broadcasts can arrive on either side of the session's success callback. Keep Fix Store
 * from replacing a choice made for this install, while allowing later external updates as usual. */
internal object ReviewedInstallerChoices {
    private class Choice(val app: String, val installer: String, val stampBefore: Long?)
    private val active = mutableSetOf<Choice>()
    private val completed = LruCache<String, Pair<Choice, Long>>(2048)

    private fun readUpdateTime(pm: PackageManager, app: String): Long? = try {
        pm.getPackageInfo(app, 0).lastUpdateTime
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun readInstaller(pm: PackageManager, app: String): String? = try {
        pm.readInstallerOfRecord(app)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    suspend fun <T> duringInstall(
        pm: PackageManager,
        app: String,
        options: InstallOptions,
        onSuccess: () -> Unit,
        fallbackInstaller: String = BuildConfig.APPLICATION_ID,
        isUnresolved: (T) -> Boolean = { false },
        install: suspend (onCommitted: () -> Unit) -> T,
    ): T {
        val source = options.installer ?: return install(onSuccess)
        if (options.target != null) return install(onSuccess)
        val stampBefore = readUpdateTime(pm, app)
        val choice = Choice(app, source.packageName, stampBefore)
        synchronized(this) { active.add(choice) }
        var confirmed = false
        var unresolved = false
        try {
            return install {
                confirmed = true
                onSuccess()
                val stamp = readUpdateTime(pm, app)
                if (stamp != null) synchronized(this) { completed.put(app, choice to stamp) }
            }.also { outcome ->
                if (!confirmed && isUnresolved(outcome)) unresolved = true
            }
        } catch (failure: Throwable) {
            if (failure is InstallSessionUnresolved || failure is ShellCommandTimedOut) {
                unresolved = true
            }
            throw failure
        } finally {
            if (!confirmed && unresolved) {
                val stampAfter = readUpdateTime(pm, app)
                val installerAfter = readInstaller(pm, app)
                if (stampAfter != null && stampAfter != stampBefore &&
                    (installerAfter == choice.installer || installerAfter == fallbackInstaller)
                ) {
                    synchronized(this) {
                        completed.put(app, choice to stampAfter)
                        active.remove(choice)
                    }
                } else {
                    synchronized(this) { active.remove(choice) }
                }
            } else {
                synchronized(this) { active.remove(choice) }
            }
        }
    }

    fun appliesTo(context: Context, app: String): Boolean {
        val (pending, previous) = synchronized(this) { active.filter { it.app == app } to completed.get(app) }
        if (pending.isEmpty() && previous == null) return false
        val pm = context.packageManager
        val installer = readInstaller(pm, app) ?: return false
        val stamp = readUpdateTime(pm, app) ?: return false
        fun matches(choice: Choice) = installer == choice.installer || installer == context.packageName
        return pending.any { matches(it) && stamp != it.stampBefore } ||
            (previous != null && matches(previous.first) && previous.second == stamp)
    }
}
