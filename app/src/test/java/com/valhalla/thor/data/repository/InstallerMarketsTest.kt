// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class InstallerMarketsTest {
    @Test fun galaxyStoreRequiresAnEnabledInstalledPackage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val galaxy = "com.sec.android.app.samsungapps"
        assertFalse(app.currentInstallerSources().any { it.packageName == galaxy })
        val info = PackageInfo().apply {
            packageName = galaxy
            applicationInfo = ApplicationInfo().apply { packageName = galaxy; nonLocalizedLabel = "Galaxy Store" }
        }
        shadowOf(app.packageManager).installPackage(info)
        assertEquals("Galaxy Store", app.currentInstallerSources().single { it.packageName == galaxy }.label)
        app.packageManager.setApplicationEnabledSetting(galaxy, android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertFalse(app.currentInstallerSources().any { it.packageName == galaxy })
    }
}
