// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.repository

/**
 * Checks whether [packageName] declares a launchable main activity, including when the package
 * itself is disabled or suspended.
 */
fun interface LaunchActivityChecker {
    fun hasLauncherActivity(packageName: String): Boolean
}
