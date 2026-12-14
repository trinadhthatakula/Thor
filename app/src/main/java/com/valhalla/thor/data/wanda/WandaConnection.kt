// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import androidx.annotation.MainThread
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.annotation.RequiresApi
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbShellResult
import com.trinadhthatakula.wadb.WadbSession
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.PrivilegeState
import com.valhalla.thor.domain.model.isUsablePackageName
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
    val autoConnect: Boolean = false,
    val onlyWhenNoPrivilege: Boolean = false,
)

internal enum class WandaConnectResult { CONNECTED, SKIPPED, DISCOVERY_UNAVAILABLE, NEEDS_PERMISSION, NEEDS_PAIRING, FAILED }

private class DiscoveryUnavailable(cause: IOException? = null) : IOException("Connection port unavailable", cause)

internal fun packageCheckCommand(packageName: String, user: Int): String {
    require(user >= 0 && isUsablePackageName(packageName))
    return "pm list packages --user $user $packageName"
}

@Single
class WandaConnection(private val context: Context) {
    // Thor's backup and device-transfer allowlists exclude this install-specific file.
    private val prefs = context.getSharedPreferences("wanda_identity", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(WandaState(prefs.getBoolean("paired", false),
        prefs.getBoolean("recover", false), needsAttention = prefs.getBoolean("attention", false),
        autoConnect = prefs.getBoolean("auto_connect", false),
        onlyWhenNoPrivilege = prefs.getBoolean("only_when_no_privilege", false)))
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var session: WadbSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeat: Job? = null

    @RequiresApi(31)
    suspend fun pairAndConnect(port: Int, code: String) {
        withContext(Dispatchers.IO) {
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
        // Discovery belongs to the connection and can finish after the pairing service stops.
        scope.launch { connect() }
    }

    // Both the launcher and the standalone APK installer can start the process.
    private var checkedOnStart = false

    @MainThread
    fun onAppOpened(privileges: StateFlow<PrivilegeState>) {
        if (checkedOnStart || !Wadb.isSupported()) return
        checkedOnStart = true
        scope.launch { autoConnectOnStart(privileges) }
    }

    @RequiresApi(31)
    private suspend fun autoConnectOnStart(privileges: StateFlow<PrivilegeState>) {
        if (!state.value.autoConnect || !state.value.paired || state.value.connected) return
        if (state.value.onlyWhenNoPrivilege) privileges.first { it.isReady }
        connectIf(null) {
            val options = state.value
            val available = privileges.value
            options.autoConnect && (!options.onlyWhenNoPrivilege || available.isReady && !available.hasAnyPrivilege) &&
                canUseWirelessDebugging()
        }
    }

    private fun canUseWirelessDebugging(): Boolean {
        if (!hasLocalNetworkPermission()) return false
        return try {
            Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1
        } catch (_: SecurityException) {
            false
        }
    }

    private fun hasLocalNetworkPermission() = Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    @RequiresApi(31)
    suspend fun connect(manualPort: Int? = null): Boolean =
        connectIf(manualPort) { true } == WandaConnectResult.CONNECTED

    @RequiresApi(31)
    internal suspend fun recover(lastAttempt: Boolean): WandaConnectResult =
        connectIf(null, recovery = true, showDiscoveryFailure = lastAttempt) { state.value.recover }

    @RequiresApi(31)
    internal suspend fun markRecoveryExhausted() = lock.withLock {
        if (state.value.paired && state.value.recover && session == null) attention()
    }

    @RequiresApi(31)
    private suspend fun connectIf(
        manualPort: Int?,
        recovery: Boolean = false,
        showDiscoveryFailure: Boolean = true,
        allowed: () -> Boolean,
    ): WandaConnectResult =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (!state.value.paired || !allowed()) return@withLock WandaConnectResult.SKIPPED
                WandaPairingService.clearFinishedFeedback()
                if (session != null) return@withLock WandaConnectResult.CONNECTED
                mutable.update { it.copy(connecting = true, needsAttention = false) }
                try {
                    if (recovery && !hasLocalNetworkPermission()) {
                        attention()
                        return@withLock WandaConnectResult.NEEDS_PERMISSION
                    }
                    if (recovery && !Wadb.hasIdentity(IDENTITY)) {
                        attention()
                        return@withLock WandaConnectResult.NEEDS_PAIRING
                    }
                    val cached = prefs.getInt("port", 0)
                    val cachedSession = if (manualPort == null && cached in 1..65535) {
                        try { verified(cached, 2_000) } catch (_: IOException) { null }
                    } else null
                    val port = manualPort ?: if (cachedSession != null) cached else discoverPort()
                    val candidate = cachedSession ?: verified(port, 5_000)
                    try {
                        currentCoroutineContext().ensureActive()
                    } catch (cancel: CancellationException) {
                        candidate.close()
                        throw cancel
                    }
                    if (!allowed()) {
                        candidate.close()
                        return@withLock WandaConnectResult.SKIPPED
                    }
                    session = candidate
                    prefs.edit {
                        putInt("port", port)
                        remove("attention")
                    }
                    mutable.update { it.copy(connected = true) }
                    if (recovery) WandaRecovery.clearNotice(context) else WandaRecovery.cancel(context)
                    monitor()
                    WandaConnectResult.CONNECTED
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (!allowed()) return@withLock WandaConnectResult.SKIPPED
                    val result = when (error) {
                        is SecurityException -> WandaConnectResult.NEEDS_PERMISSION
                        is SSLHandshakeException -> WandaConnectResult.NEEDS_PAIRING
                        is DiscoveryUnavailable, is ConnectException, is SocketTimeoutException -> WandaConnectResult.DISCOVERY_UNAVAILABLE
                        else -> WandaConnectResult.FAILED
                    }
                    if (showDiscoveryFailure || result != WandaConnectResult.DISCOVERY_UNAVAILABLE) attention()
                    result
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
                    if (continuation.isActive) continuation.resumeWithException(
                        failure.cause as? SecurityException ?: DiscoveryUnavailable(failure)
                    )
                })
            }
        }
    } ?: throw DiscoveryUnavailable()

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
                check(!result.truncated) { "Wireless shell output was truncated" }
                result
            }
            shell.action()
        }

    fun setAutoConnect(enabled: Boolean) {
        prefs.edit { putBoolean("auto_connect", enabled) }
        mutable.update { it.copy(autoConnect = enabled) }
    }

    fun setOnlyWhenNoPrivilege(enabled: Boolean) {
        prefs.edit { putBoolean("only_when_no_privilege", enabled) }
        mutable.update { it.copy(onlyWhenNoPrivilege = enabled) }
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
            WandaPairingService.clearFinishedFeedback()
            WandaRecovery.cancel(context)
            prefs.edit { clear() }
            mutable.value = WandaState(paired = false, recover = false)
        }
    }

    @RequiresApi(31)
    private fun attention() {
        WandaPairingService.clearFinishedFeedback()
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

    companion object {
        internal const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        private const val IDENTITY = "thor"
    }
}

internal class WandaShell(private val send: (String, Int) -> WadbShellResult) {
    private suspend fun execute(command: String, timeoutMillis: Int): WadbShellResult {
        currentCoroutineContext().ensureActive()
        return send(command, timeoutMillis)
    }

    suspend fun result(command: String, timeoutMillis: Int = 12_000): Pair<Int, String> {
        val reply = execute(command, timeoutMillis)
        val output = if (reply.exitCode == 0) reply.stdout.ifBlank { reply.stderr }
            else reply.stderr.ifBlank { reply.stdout }
        return reply.exitCode to output.trimEnd()
    }

    suspend fun command(command: String, timeoutMillis: Int = 12_000): String {
        val reply = execute(command, timeoutMillis)
        check(reply.exitCode == 0) {
            val detail = reply.stderr.ifBlank { reply.stdout }.trim().take(512)
            "Wireless shell command failed (exit ${reply.exitCode}): $detail"
        }
        return reply.stdout.trimEnd()
    }
}
