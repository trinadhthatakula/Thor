// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.presentation.utils

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.net.toUri
import com.valhalla.thor.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ExternalActivityTest {

    @Test
    fun missingIntentShowsLaunchFeedback() {
        val app = RuntimeEnvironment.getApplication()
        app.startExternalActivity(null, R.string.cannot_launch_app)
        assertEquals(app.getString(R.string.cannot_launch_app), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun unavailableTargetShowsFeedbackAndNextLaunchSucceeds() {
        val app = RuntimeEnvironment.getApplication()
        var started: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                if (intent.action == Intent.ACTION_VIEW) throw ActivityNotFoundException()
                started = intent
            }
        }
        val link = Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=com.valhalla.thor".toUri())
        context.startExternalActivity(link, R.string.cannot_launch_app)
        assertEquals(app.getString(R.string.cannot_launch_app), ShadowToast.getTextOfLatestToast())

        val next = Intent("available")
        context.startExternalActivity(next, R.string.cannot_launch_app)
        assertSame(next, started)
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun restrictedActivityShowsFeedback() {
        val app = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw SecurityException()
        }
        context.startExternalActivity(Intent(Intent.ACTION_DELETE))
        assertEquals(app.getString(R.string.unknown_error_occurred), ShadowToast.getTextOfLatestToast())
    }
}
