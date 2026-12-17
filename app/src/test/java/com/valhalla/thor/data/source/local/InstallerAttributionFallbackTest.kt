// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.source.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class InstallerAttributionFallbackTest {
    private fun runCreate(available: Boolean, firstReply: String, firstStatus: Int): Pair<Int, List<String>> {
        assumeTrue(File("/bin/sh").canExecute())
        val command = installSessionCreateCommand(10, false, false, " -i test.market", false,
            fallbackInstaller = "test.thor")
        val shell = """
            pm() {
                if [ "${'$'}1" = list ]; then
                    [ "$available" = true ] && echo package:test.market
                    return 0
                fi
                echo "attempt ${'$'}*" >&3
                case " ${'$'}* " in
                    *' -i test.market '*) echo '$firstReply'; return $firstStatus ;;
                    *' -i test.thor '*) echo 'Success: created install session [12]'; return 0 ;;
                esac
                return 1
            }
            exec 3>&1
            $command
        """.trimIndent()
        val process = ProcessBuilder("/bin/sh", "-c", shell).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readLines()
        return process.waitFor() to output
    }

    @Test fun missingOrRejectedSourceCreatesOneSessionWithThorForTheSameProfile() {
        for (available in listOf(false, true)) {
            val (status, output) = runCreate(available, "Invalid installer package name: test.market", 1)
            assertEquals(0, status)
            val attempts = if (available) listOf("test.market", "test.thor") else listOf("test.thor")
            assertEquals(attempts.map { "attempt install-create -r -i $it --user 10" } +
                "Success: created install session [12]", output)
        }
    }

    @Test fun successOrAnUnrelatedFailureNeverRetries() {
        for ((reply, exit) in listOf("Success: created install session [11]" to 0, "User does not exist" to 1,
            "Connection closed" to 1)) {
            assertEquals(exit to listOf("attempt install-create -r -i test.market --user 10", reply),
                runCreate(true, reply, exit))
        }
    }
}
