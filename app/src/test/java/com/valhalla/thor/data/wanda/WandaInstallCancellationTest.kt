// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import com.trinadhthatakula.wadb.WadbShellResult
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WandaInstallCancellationTest {
    @Test fun cancellationAfterWriteSkipsRemainingSplitsAndCommitButAbandonsSession() = runTest {
        // Cancel after the first write of a single-APK install and of a split install.
        for (splitCount in 1..2) {
            val sent = mutableListOf<String>()
            val install = launch {
                val shell = WandaShell { command, _ ->
                    sent += command
                    if (command.startsWith("pm install-write")) cancel()
                    val output = if (command == "pm install-create") "Success: created install session [7]" else "Success"
                    WadbShellResult(output, "", 0, false)
                }
                shell.installSession("pm install-create") { id ->
                    repeat(splitCount) { shell.command("pm install-write $id split$it.apk") }
                }
            }
            install.join()
            assertTrue(install.isCancelled)
            assertEquals(listOf("pm install-create", "pm install-write 7 split0.apk", "pm install-abandon 7"), sent)
        }
    }
}
