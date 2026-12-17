// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.Installers

/** Some OEM stores register only vendor-specific links. Each candidate still has to be installed. */
internal val knownInstallerPackages = Installers.PACKAGE_INSTALLERS + setOf(
    Installers.PLAY_STORE, Installers.F_DROID,
    "com.sec.android.app.samsungapps", "com.xiaomi.mipicks", "com.xiaomi.market",
    "com.huawei.appmarket", "com.heytap.market", "com.oppo.market",
    "com.bbk.appstore", "com.vivo.appstore", "com.amazon.venezia",
)

internal fun Context.currentInstallerSources(): List<InstallerSource> {
    val markets = listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MARKET),
        Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri()),
    ).flatMap { intent -> packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName } }
    return (knownInstallerPackages + packageName + markets).mapNotNull { pkg ->
        try {
            val app = packageManager.getApplicationInfo(pkg, 0)
            if (app.enabled) InstallerSource(pkg, app.loadLabel(packageManager).toString()) else null
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }.sortedBy { it.label.lowercase() }
}
