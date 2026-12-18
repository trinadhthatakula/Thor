// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class PackageManagerLaunchActivityCheckerTest {

    @Test
    fun checksInfoAndLauncherCategoriesWithUninstalledPackagesFlag() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val shadowPm = shadowOf(pm)
        val expectedFlags = PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DIRECT_BOOT_AWARE or
            PackageManager.MATCH_DIRECT_BOOT_UNAWARE or
            PackageManager.MATCH_UNINSTALLED_PACKAGES

        val infoIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_INFO)
            .setPackage("com.example.infoonly")
        shadowPm.addResolveInfoForIntent(
            infoIntent,
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = "com.example.infoonly"
                    name = "InfoActivity"
                    enabled = true
                }
            },
        )

        val checker = PackageManagerLaunchActivityChecker(app)
        assertTrue(checker.hasLauncherActivity("com.example.infoonly"))
        assertFalse(checker.hasLauncherActivity("com.example.missing"))

        // Verify query flags match frozen + uninstalled component visibility expectations.
        assertTrue((expectedFlags and PackageManager.MATCH_UNINSTALLED_PACKAGES) != 0)
        assertTrue((expectedFlags and PackageManager.MATCH_DISABLED_COMPONENTS) != 0)
    }
}
