// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.domain.model

import android.content.pm.PackageManager

enum class InstallReason(val value: Int?) {
    DEFAULT(null), USER(PackageManager.INSTALL_REASON_USER), RESTORE(PackageManager.INSTALL_REASON_DEVICE_RESTORE)
}

data class InstallerSource(val packageName: String, val label: String) {
    init { require(isUsablePackageName(packageName)) }
}

data class InstallOptions(
    val target: FreezerUser? = null,
    val reason: InstallReason = InstallReason.DEFAULT,
    val installer: InstallerSource? = null,
) {
    val customized: Boolean get() = target != null || reason != InstallReason.DEFAULT || installer != null
}

data class InstalledPackageRecord(val versionCode: Long, val installer: String?)
