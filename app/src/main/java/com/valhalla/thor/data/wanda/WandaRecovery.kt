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
import com.trinadhthatakula.wadb.Wadb
import com.valhalla.thor.HomeActivity
import com.valhalla.thor.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

// WorkManager allocates nonnegative default-namespace IDs. Use a negative ID on Android
// 12–13 and a separate scheduler namespace on newer devices, including for cancellation.
@SuppressLint("SpecifyJobSchedulerIdRange")
class WandaRecovery : JobService() {
    private val connection: WandaConnection by inject()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!Wadb.isSupported() || !connection.state.value.recover) return false
        running = scope.launch {
            val connected = connection.connect(recoveryOnly = true)
            if (!connected && connection.state.value.recover) notifyAttention()
            jobFinished(params, false)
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

    private fun notifyAttention() {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.wanda_recover),
            NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, JOB_ID, HomeActivity.wandaSettingsIntent(this),
            PendingIntent.FLAG_IMMUTABLE)
        manager.notify(JOB_ID, Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_wanda_dark)
            .setContentTitle(getString(R.string.wanda_title)).setContentText(getString(R.string.wanda_attention))
            .setStyle(Notification.BigTextStyle().bigText(getString(R.string.wanda_attention)))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        private const val JOB_ID = -48112
        private const val CHANNEL = "wanda_recovery"

        fun afterBoot(context: Context) {
            val prefs = context.getSharedPreferences("wanda_identity", Context.MODE_PRIVATE)
            if (!Wadb.isSupported() || !prefs.getBoolean("recover", false) || !prefs.getBoolean("paired", false)) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, WandaRecovery::class.java))
                .setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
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
