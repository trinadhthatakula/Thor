// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Several getAllApps collectors can miss Room simultaneously. Serialize the native
 * APK resource loads and share only strings until the last overlapping scan exits.
 */
internal class ScanLabels {
    private data class Key(val pkg: String, val version: Long, val updated: Long, val locale: String)

    private val lock = Mutex()
    private var scans = 0
    private val labels = mutableMapOf<Key, String>()

    suspend fun duringScan(block: suspend () -> Unit) {
        synchronized(labels) { scans++ }
        try {
            block()
        } finally {
            synchronized(labels) {
                if (--scans == 0) labels.clear()
            }
        }
    }

    suspend fun resolve(
        packageName: String,
        version: Long,
        updated: Long,
        locale: String,
        load: () -> String,
    ): String = lock.withLock {
        val key = Key(packageName, version, updated, locale)
        labels[key] ?: try {
            load().also { labels[key] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            packageName
        }
    }
}
