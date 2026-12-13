// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 31)
class PairedWandaTest {
    /** Opt in after pairing this debug installation from Thor's work-mode sheet. */
    @Test
    fun verifiedSessionReadsItsOwnPackageForTheCurrentUser() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pairedWanda") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val connection = WandaConnection(context)
        assertTrue(connection.state.value.paired)
        try {
            assertTrue(connection.connect())
            assertEquals(true, connection.installed(context.packageName))
            assertEquals(false, connection.installed(context.packageName + ".wanda_missing_fixture"))
        } finally {
            connection.disconnect()
        }
        assertFalse(connection.state.value.connected)
        assertTrue(connection.state.value.paired)
    }
}
