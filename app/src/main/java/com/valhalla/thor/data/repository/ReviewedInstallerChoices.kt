// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.util.LruCache
import com.valhalla.thor.domain.model.InstallOptions

/** Package broadcasts can arrive on either side of the session's success callback. Keep Fix Store
 * from replacing a choice made for this install, while allowing later external updates as usual. */
internal object ReviewedInstallerChoices {
    private class Choice(val app: String, val installer: String)
    private val active = mutableSetOf<Choice>()
    private val completed = LruCache<String, Pair<Choice, Long>>(64)

    suspend fun <T> duringInstall(
        pm: PackageManager, app: String, options: InstallOptions, onSuccess: () -> Unit,
        install: suspend (onCommitted: () -> Unit) -> T,
    ): T {
        val source = options.installer ?: return install(onSuccess)
        if (options.target != null) return install(onSuccess)
        val choice = Choice(app, source.packageName)
        synchronized(this) { active.add(choice) }
        try {
            return install {
                onSuccess()
                val stamp = try {
                    pm.getPackageInfo(app, 0).lastUpdateTime
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
                if (stamp != null) synchronized(this) { completed.put(app, choice to stamp) }
            }
        } finally {
            synchronized(this) { active.remove(choice) }
        }
    }

    fun appliesTo(context: Context, app: String): Boolean {
        val (pending, previous) = synchronized(this) { active.filter { it.app == app } to completed.get(app) }
        if (pending.isEmpty() && previous == null) return false
        val pm = context.packageManager
        val installer = pm.readInstallerOfRecord(app) ?: return false
        fun matches(choice: Choice) = installer == choice.installer || installer == context.packageName
        return pending.any(::matches) || (previous != null && matches(previous.first) &&
            previous.second == pm.getPackageInfo(app, 0).lastUpdateTime)
    }
}
