// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.receivers

import com.valhalla.thor.data.wanda.WandaRecovery
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.valhalla.thor.util.Logger

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            WandaRecovery.afterBoot(context)
            Logger.d(
                "BootReceiver",
                "Boot completed broadcast received. ThorApplication will initialize AutoFreezeManager if enabled."
            )
        }
    }
}
