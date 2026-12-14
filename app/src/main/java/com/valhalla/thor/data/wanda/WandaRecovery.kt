// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.edit
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.HomeActivity
import com.valhalla.thor.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

// WorkManager allocates nonnegative default-namespace IDs. Use a negative ID on Android
// 12–13 and a separate scheduler namespace on newer devices, including for cancellation.
@SuppressLint("SpecifyJobSchedulerIdRange")
class WandaRecovery : JobService() {
    private val connection: WandaConnection by inject()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!Wadb.isSupported() || !connection.state.value.recover || !connection.state.value.paired) return false
        running = scope.launch {
            val attempt = withContext(Dispatchers.IO) { claimAttempt() }
            val result = if (attempt <= MAX_ATTEMPTS) {
                connection.recover(lastAttempt = attempt == MAX_ATTEMPTS)
            } else {
                connection.markRecoveryExhausted()
                WandaConnectResult.FAILED
            }
            val retry = result == WandaConnectResult.DISCOVERY_UNAVAILABLE && attempt < MAX_ATTEMPTS &&
                connection.state.value.recover
            if (!retry && connection.state.value.recover && connection.state.value.paired && !connection.state.value.connected) {
                when (result) {
                    WandaConnectResult.NEEDS_PERMISSION -> notifyAttention(R.string.wanda_permission)
                    WandaConnectResult.NEEDS_PAIRING -> notifyAttention(R.string.wanda_pair)
                    WandaConnectResult.DISCOVERY_UNAVAILABLE, WandaConnectResult.FAILED -> notifyAttention(R.string.wanda_attention)
                    else -> Unit
                }
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return connection.state.value.recover
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // JobScheduler can restart Thor between attempts. Count a started attempt before doing I/O.
    @SuppressLint("UseKtx")
    private fun claimAttempt(): Int {
        val prefs = getSharedPreferences("wanda_identity", MODE_PRIVATE)
        val attempt = prefs.getInt(ATTEMPTS, 0) + 1
        if (attempt > MAX_ATTEMPTS) return attempt
        return if (prefs.edit().putInt(ATTEMPTS, attempt).commit()) attempt else MAX_ATTEMPTS
    }

    private fun notifyAttention(message: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.wanda_recover),
            NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, JOB_ID, HomeActivity.wandaSettingsIntent(this),
            PendingIntent.FLAG_IMMUTABLE)
        manager.notify(JOB_ID, Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wanda_dark)
            .setContentTitle(getString(R.string.wanda_title)).setContentText(getString(message))
            .setStyle(Notification.BigTextStyle().bigText(getString(message)))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        private const val JOB_ID = -48112
        private const val CHANNEL = "wanda_recovery"
        private const val ATTEMPTS = "boot_recovery_attempts"
        private const val MAX_ATTEMPTS = 4

        fun afterBoot(context: Context) {
            val prefs = context.getSharedPreferences("wanda_identity", Context.MODE_PRIVATE)
            if (!Wadb.isSupported() || !prefs.getBoolean("recover", false) || !prefs.getBoolean("paired", false)) return
            prefs.edit { remove(ATTEMPTS) }
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, WandaRecovery::class.java))
                .setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
                .setBackoffCriteria(15_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            scheduler(context).schedule(job)
        }

        fun cancel(context: Context) {
            scheduler(context).cancel(JOB_ID)
            clearNotice(context)
        }

        private fun scheduler(context: Context): JobScheduler {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            return if (android.os.Build.VERSION.SDK_INT >= 34) scheduler.forNamespace("wanda") else scheduler
        }

        fun clearNotice(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(JOB_ID)
        }
    }
}
