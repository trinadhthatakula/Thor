// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.HomeActivity
import com.valhalla.thor.R
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

internal data class PairingPrompt(val message: Int = 0, val port: Int? = null, val submitting: Boolean = false, val active: Boolean = false)

@RequiresApi(31)
class WandaPairingService : Service() {
    private val connection: WandaConnection by inject()
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var scan: Closeable? = null
    private var endpoint: Int? = null
    private var ended = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!ended && scan == null) start()
            SUBMIT -> {
                val port = intent.getIntExtra(PORT, 0)
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.toString()
                    ?: intent.getStringExtra(CODE).orEmpty()
                if (!ended && scan != null && port == endpoint && !current.value.submitting) submit(port, code)
                else if (scan == null) finish()
            }
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(STATUS, getString(R.string.wanda_title), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(PROMPT, getString(R.string.wanda_code), NotificationManager.IMPORTANCE_HIGH),
        ))
        val cancel = PendingIntent.getService(this, 0, intent(this, STOP), PendingIntent.FLAG_IMMUTABLE)
        startForeground(STATUS_ID, notification(STATUS, R.string.wanda_search)
            .setOngoing(true).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(android.R.string.cancel), cancel).build()).build())
        current.value = PairingPrompt(R.string.wanda_search, active = true)
        handler.postDelayed({ finish(R.string.wanda_pair_failed) }, 120_000)
        try {
            scan = Wadb.discoverPairingPort(this, { port ->
                if (!ended && endpoint != port) {
                    endpoint = port
                    if (!current.value.submitting) showCode(R.string.wanda_code)
                }
            }, { finish(R.string.wanda_pair_failed) })
        } catch (_: Exception) {
            finish(R.string.wanda_pair_failed)
        }
    }

    private fun showCode(message: Int) {
        val port = endpoint
        if (port == null) {
            manager.cancel(PROMPT_ID)
            current.value = PairingPrompt(R.string.wanda_search, active = true)
            return
        }
        current.value = PairingPrompt(message, port, active = true)
        val reply = PendingIntent.getService(this, port, intent(this, SUBMIT).putExtra(PORT, port),
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE)
        val label = getString(R.string.wanda_code)
        val action = Notification.Action.Builder(null, label, reply)
            .addRemoteInput(RemoteInput.Builder(CODE).setLabel(label).build()).setAllowGeneratedReplies(false).build()
        manager.notify(PROMPT_ID, notification(PROMPT, message).addAction(action).build())
    }

    private fun submit(port: Int, code: String) {
        if (code.length != 6 || code.any { it !in '0'..'9' }) {
            showCode(R.string.wanda_pair_failed)
            return
        }
        current.value = PairingPrompt(R.string.wanda_code, port, submitting = true, active = true)
        // Android extends an inline reply's lifetime until the app posts an update. A bare
        // cancel here can leave System UI showing the submitted code even after pairing ends.
        manager.notify(PROMPT_ID, notification(PROMPT, R.string.wanda_pairing)
            .setOnlyAlertOnce(true).setTimeoutAfter(10_000).build())
        scope.launch {
            try {
                connection.pairAndConnect(port, code)
                finish()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (!ended) showCode(R.string.wanda_pair_failed)
            }
        }
    }

    private fun notification(channel: String, message: Int): Notification.Builder {
        val open = PendingIntent.getActivity(this, STATUS_ID,
            HomeActivity.wandaSettingsIntent(this),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_wanda_dark)
            .setContentTitle(getString(R.string.wanda_title)).setContentText(getString(message))
            .setStyle(Notification.BigTextStyle().bigText(getString(message))).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
    }

    private fun finish(message: Int = 0) {
        if (ended) return
        ended = true
        handler.removeCallbacksAndMessages(null)
        scan?.close()
        scan = null
        manager.cancel(PROMPT_ID)
        stopForeground(STOP_FOREGROUND_REMOVE)
        current.value = PairingPrompt(message)
        stopSelf()
    }

    override fun onDestroy() {
        finish()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val START = "wanda.start"
        internal const val STOP = "wanda.stop"
        internal const val SUBMIT = "wanda.submit"
        internal const val PORT = "port"
        internal const val CODE = "code"
        private const val STATUS = "wanda_pairing"
        private const val PROMPT = "wanda_code"
        private const val STATUS_ID = 48110
        private const val PROMPT_ID = 48111
        private val current = MutableStateFlow(PairingPrompt())
        internal val prompt = current.asStateFlow()
        internal fun clearFinishedFeedback() {
            current.update { if (it.active) it else PairingPrompt() }
        }

        internal fun intent(context: Context, action: String) =
            Intent(context, WandaPairingService::class.java).setAction(action)
    }
}
