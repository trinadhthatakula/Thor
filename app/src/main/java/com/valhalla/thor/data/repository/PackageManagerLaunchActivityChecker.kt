// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.valhalla.thor.domain.repository.LaunchActivityChecker
import org.koin.core.annotation.Single

@Single(binds = [LaunchActivityChecker::class])
class PackageManagerLaunchActivityChecker(
    private val context: Context,
) : LaunchActivityChecker {

    override fun hasLauncherActivity(packageName: String): Boolean {
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or
            PackageManager.MATCH_DIRECT_BOOT_AWARE or
            PackageManager.MATCH_DIRECT_BOOT_UNAWARE or
            PackageManager.MATCH_UNINSTALLED_PACKAGES
        // Mirror PackageManager.getLaunchIntentForPackage category order (INFO first, then LAUNCHER).
        for (category in listOf(Intent.CATEGORY_INFO, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(category)
                .setPackage(packageName)
            val matches = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.queryIntentActivities(
                        intent,
                        PackageManager.ResolveInfoFlags.of(flags.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.queryIntentActivities(intent, flags)
                }
            } catch (_: Exception) {
                return false
            }
            if (matches.any { it.activityInfo?.enabled == true }) {
                return true
            }
        }
        return false
    }
}
