// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.annotation.RequiresApi
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbSession
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.isUsablePackageName
import java.io.Closeable
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.annotation.Single

data class WandaState(
    val paired: Boolean,
    val recover: Boolean,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val needsAttention: Boolean = false,
)

internal fun packageCheckCommand(packageName: String, user: Int): String {
    require(user >= 0 && isUsablePackageName(packageName))
    return "pm list packages --user $user $packageName"
}

@Single
class WandaConnection(private val context: Context) {
    // Thor's backup and device-transfer allowlists exclude this install-specific file.
    private val prefs = context.getSharedPreferences("wanda_identity", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(WandaState(prefs.getBoolean("paired", false),
        prefs.getBoolean("recover", false), needsAttention = prefs.getBoolean("attention", false)))
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var session: WadbSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeat: Job? = null

    @RequiresApi(31)
    suspend fun pair(port: Int, code: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            Wadb.pair(port, code, IDENTITY, "Thor", 6_500)
            closeSession()
            prefs.edit {
                putBoolean("paired", true)
                remove("port")
                remove("attention")
            }
            mutable.update { it.copy(paired = true, needsAttention = false) }
        }
    }

    @RequiresApi(31)
    suspend fun connect(manualPort: Int? = null, recoveryOnly: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (!state.value.paired || recoveryOnly && !state.value.recover) return@withLock false
                if (session != null) return@withLock true
                mutable.update { it.copy(connecting = true, needsAttention = false) }
                try {
                    val cached = prefs.getInt("port", 0)
                    val cachedSession = if (manualPort == null && cached in 1..65535) {
                        try { verified(cached, 2_000) } catch (_: IOException) { null }
                    } else null
                    val port = manualPort ?: if (cachedSession != null) cached else discoverPort()
                    session = cachedSession ?: verified(port, 5_000)
                    prefs.edit {
                        putInt("port", port)
                        remove("attention")
                    }
                    mutable.update { it.copy(connected = true) }
                    WandaRecovery.clearNotice(context)
                    monitor()
                    true
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    attention()
                    false
                } finally {
                    mutable.update { it.copy(connecting = false) }
                }
            }
        }

    @RequiresApi(31)
    private suspend fun discoverPort(): Int = withTimeoutOrNull(8_000) {
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                var discovery: Closeable? = null
                val handler = Handler(Looper.getMainLooper())
                continuation.invokeOnCancellation { handler.post { discovery?.close() } }
                discovery = Wadb.discoverConnectionPort(context, { port ->
                    if (port != null && continuation.isActive) {
                        discovery?.close()
                        continuation.resume(port)
                    }
                }, { failure ->
                    discovery?.close()
                    if (continuation.isActive) continuation.resumeWithException(failure)
                })
            }
        }
    } ?: throw IOException("Connection port unavailable")

    @RequiresApi(31)
    private fun verified(port: Int, timeout: Int): WadbSession {
        val candidate = Wadb.connect(port, IDENTITY, timeout)
        try {
            verifyShell(candidate)
            return candidate
        } catch (error: Exception) {
            candidate.close()
            throw error
        }
    }

    @RequiresApi(31)
    private fun verifyShell(connection: WadbSession) {
        val result = connection.shell("id -u", 3_000)
        if (result.exitCode != 0 || result.truncated || result.stdout.trim() != "2000") {
            throw IOException("Expected the Android shell UID")
        }
    }

    @RequiresApi(31)
    private fun monitor() {
        heartbeat = scope.launch {
            while (true) {
                delay(30_000)
                lock.withLock {
                    val connection = session ?: return@launch
                    try { verifyShell(connection) } catch (_: IOException) {
                        closeSession()
                        attention()
                        return@launch
                    }
                }
            }
        }
    }

    /** Null means the read could not be verified. An exact empty result means absent. */
    @RequiresApi(31)
    suspend fun installed(packageName: String): Boolean? = withContext(Dispatchers.IO) {
        val command = packageCheckCommand(packageName, thorUserId)
        lock.withLock {
            val connection = session ?: return@withLock null
            try {
                val result = connection.shell(command, 5_000)
                if (result.exitCode != 0 || result.truncated || result.stderr.isNotBlank()) null
                else result.stdout.lineSequence().any { it == "package:$packageName" }
            } catch (_: IOException) {
                closeSession()
                attention()
                null
            }
        }
    }

    /** Hold one verified transport across read, mutation and postcondition. Never replay a command. */
    internal suspend fun <T> withShell(action: suspend WandaShell.() -> T): T = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) error("Wanda requires Android 12")
        withVerifiedSession(action)
    }

    @RequiresApi(31)
    private suspend fun <T> withVerifiedSession(action: suspend WandaShell.() -> T): T =
        lock.withLock {
            val current = checkNotNull(session) { "Wanda is disconnected" }
            val shell = WandaShell { cmd, timeout ->
                val result = try {
                    current.shell(cmd, timeout)
                } catch (failure: IOException) {
                    closeSession()
                    attention()
                    throw failure
                }
                check(result.exitCode == 0 && !result.truncated) {
                    "Wireless shell command failed (exit ${result.exitCode}, truncated=${result.truncated})"
                }
                result.stdout.trimEnd()
            }
            shell.action()
        }

    fun setRecovery(enabled: Boolean) {
        prefs.edit { putBoolean("recover", enabled) }
        mutable.update { it.copy(recover = enabled) }
        if (!enabled) WandaRecovery.cancel(context)
    }

    @RequiresApi(31)
    suspend fun disconnect() = withContext(Dispatchers.IO) {
        lock.withLock {
            closeSession()
            WandaRecovery.cancel(context)
            prefs.edit { remove("attention") }
            mutable.update { it.copy(needsAttention = false) }
        }
    }

    @RequiresApi(31)
    suspend fun forget() = withContext(Dispatchers.IO) {
        lock.withLock {
            closeSession()
            Wadb.forgetIdentity(IDENTITY)
            WandaRecovery.cancel(context)
            prefs.edit { clear() }
            mutable.value = WandaState(paired = false, recover = false)
        }
    }

    private fun attention() {
        prefs.edit { putBoolean("attention", true) }
        mutable.update { it.copy(needsAttention = true) }
    }

    @RequiresApi(31)
    private fun closeSession() {
        heartbeat?.cancel()
        heartbeat = null
        try { session?.close() } finally {
            session = null
            mutable.update { it.copy(connected = false) }
        }
    }

    private companion object { const val IDENTITY = "thor" }
}

internal class WandaShell(private val execute: (String, Int) -> String) {
    fun command(command: String, timeoutMillis: Int = 12_000): String = execute(command, timeoutMillis)
}
