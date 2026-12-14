// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.wanda

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.valhalla.superuser.utils.escapeForShell
import com.valhalla.thor.data.source.local.thorUserId
import java.io.File

/** A unique private file, granted only to the shell for the lifetime of this request. */
private inline fun <T> Context.shellFile(write: Boolean, block: (File, String) -> T): T {
    val file = File.createTempFile("wanda_", ".tmp", cacheDir)
    try {
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
        val flags = if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION
        grantUriPermission("com.android.shell", uri, flags)
        try {
            val verb = if (write) "write" else "read"
            return block(file, "content $verb --user $thorUserId --uri ${uri.toString().escapeForShell()}")
        } finally {
            revokeUriPermission("com.android.shell", uri, flags)
        }
    } finally {
        file.delete()
    }
}

/** Keep Settings values out of command arguments and carry the full table outside WADB's output buffer. */
internal suspend fun WandaConnection.settingsBridge(context: Context, bridge: String, payload: String): Pair<Int, String> =
    withShell {
        context.shellFile(write = false) { input, read ->
            input.writeText(payload)
            context.shellFile(write = true) { output, write ->
                val (code, _) = result("set -o pipefail; $read | $bridge - | $write", 40_000)
                code to if (code == 0) output.readText() else ""
            }
        }
    }

internal suspend fun WandaConnection.execute(context: Context, command: String, timeoutMillis: Int): Pair<Int, String> =
    withShell {
        require(command.isNotBlank() && '\u0000' !in command)
        if (command.toByteArray().size <= 4_000) return@withShell result(command, timeoutMillis)
        context.shellFile(write = false) { input, read ->
            input.writeText(command)
            // Finish transferring the entire script before executing its first mutation.
            val staged = """f=${'$'}(mktemp /data/local/tmp/thor_cmd_XXXXXXXX) || exit 1
                |trap 'rm -f "${'$'}f"' EXIT
                |$read > "${'$'}f" && [ "${'$'}(wc -c < "${'$'}f")" -eq ${input.length()} ] && sh "${'$'}f"
            """.trimMargin()
            result(staged, timeoutMillis)
        }
    }
