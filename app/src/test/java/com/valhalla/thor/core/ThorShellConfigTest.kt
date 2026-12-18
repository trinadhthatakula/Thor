// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.core

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.superuser.Shell
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ThorShellConfigTest {
    @Test
    fun initWithApplicationContextConfiguresOdinWithoutVerboseLogging() {
        val previous = Shell.enableVerboseLogging
        try {
            Shell.enableVerboseLogging = true
            val app = ApplicationProvider.getApplicationContext<Application>()

            ThorShellConfig.init(app)

            assertFalse(Shell.enableVerboseLogging)
        } finally {
            Shell.enableVerboseLogging = previous
        }
    }
}
