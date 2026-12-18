// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import androidx.annotation.RequiresApi
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.Koin

@SdkSuppress(minSdkVersion = 31)
class PairedWandaTest {
    /** Opt in after pairing this debug installation on the WADB tab in Vision work mode. */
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

@RequiresApi(31)
internal suspend fun withWanda(koin: Koin, action: suspend (WandaConnection) -> Unit) {
    val connection = koin.get<WandaConnection>()
    val prefs = koin.get<PreferenceRepository>()
    val original = prefs.userPreferences.first().preferredPrivilegeMode
    assertTrue("Connect the paired test installation", connection.connect())
    try {
        prefs.setPrivilegeMode(PrivilegeMode.WANDA)
        withTimeout(20_000) { koin.get<PrivilegeStateProvider>().state.first { it.isReady && it.active == PrivilegeMode.WANDA } }
        action(connection)
    } finally {
        prefs.setPrivilegeMode(original)
    }
}
