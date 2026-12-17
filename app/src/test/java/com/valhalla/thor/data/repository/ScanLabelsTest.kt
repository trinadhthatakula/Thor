// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanLabelsTest {
    @Test
    fun overlappingScansShareLabelsUntilLastScanIsCancelled() = runTest {
        val labels = ScanLabels()
        val ready = CompletableDeferred<Unit>()
        var loads = 0
        suspend fun resolve(version: Long = 1, updated: Long = 1, locale: String = "en") =
            labels.resolve("pkg", version, updated, locale) { "label ${++loads}" }

        val first = launch {
            labels.duringScan {
                resolve()
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        ready.await()
        labels.duringScan {
            assertEquals("label 1", resolve())
            assertEquals("label 2", resolve(locale = "de"))
            assertEquals("label 3", resolve(version = 2))
            assertEquals("label 4", resolve(updated = 2))
        }
        first.cancelAndJoin()
        labels.duringScan { assertEquals("label 5", resolve()) }
    }

    @Test
    fun failedLookupDoesNotReplaceTheNextScansLabel() = runTest {
        val labels = ScanLabels()
        labels.duringScan {
            assertEquals("pkg", labels.resolve("pkg", 1, 1, "en") { error("unavailable") })
            assertEquals("App", labels.resolve("pkg", 1, 1, "en") { "App" })
        }
    }

    @Test
    fun managedErrorFallsBackToPackageNameWithoutPoisoningNextLookup() = runTest {
        val labels = ScanLabels()
        labels.duringScan {
            assertEquals("pkg", labels.resolve("pkg", 1, 1, "en") { throw AssertionError("bad resource") })
            assertEquals("App", labels.resolve("pkg", 1, 1, "en") { "App" })
        }
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotSwallowedByLabelFallback() = runTest {
        val labels = ScanLabels()
        labels.duringScan {
            labels.resolve("pkg", 1, 1, "en") { throw CancellationException("cancelled") }
        }
    }
}
