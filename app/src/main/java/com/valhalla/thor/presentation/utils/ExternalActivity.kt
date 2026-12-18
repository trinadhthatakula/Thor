// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import com.valhalla.thor.R

// A resolved activity can disappear or become inaccessible before Android starts it.
internal fun Context.startExternalActivity(
    intent: Intent?,
    @StringRes failureMessage: Int = R.string.unknown_error_occurred,
    showToast: Boolean = true,
): Boolean {
    if (intent != null) {
        try {
            startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // The target may have been disabled or removed since lookup.
        } catch (_: SecurityException) {
            // Android denied access to the target.
        }
    }
    if (showToast) {
        Toast.makeText(this, failureMessage, Toast.LENGTH_SHORT).show()
    }
    return false
}
