// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.installer

import android.content.ClipData
import android.content.Intent
import android.content.Context
import android.net.Uri
import androidx.core.content.IntentCompat

/** Home picks and external documents share the same retained installer Activity and routing. */
internal fun createPortableInstallerIntent(context: Context, uri: Uri): Intent =
    Intent(context, PortableInstallerActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        data = uri
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

/**
 * Extract one document or local file; readability is established by the analyzer's staged copy.
 * The portable installer offers a document picker when a local file cannot be analyzed.
 * Intent extras never select slots or dispatch.
 */
internal fun portableInstallerUri(intent: Intent): Uri? = runCatching {
    val uri = when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> {
            val clip = intent.clipData
            if (clip != null && clip.itemCount != 1) return null
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?: clip?.getItemAt(0)?.uri
        }
        else -> null
    }
    uri?.takeIf { it.scheme == "content" || it.scheme == "file" }
}.getOrNull()

internal fun createPortableInstallerIntent(context: Context, uris: List<Uri>): Intent {
    require(uris.isNotEmpty())
    if (uris.size == 1) return createPortableInstallerIntent(context, uris.single())
    return Intent(context, PortableInstallerActivity::class.java).apply {
        action = Intent.ACTION_SEND_MULTIPLE
        type = "application/vnd.android.package-archive"
        clipData = ClipData.newRawUri(null, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun portableInstallerSelection(intent: Intent): List<Uri> {
    if (intent.action != Intent.ACTION_SEND_MULTIPLE) return listOfNotNull(portableInstallerUri(intent))
    return runCatching {
        val clip = intent.clipData
        val items = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: clip?.let { (0 until it.itemCount).map { index -> it.getItemAt(index).uri } }.orEmpty()
        require(items.isNotEmpty() && items.all { it?.scheme == "content" })
        items.filterNotNull().distinct()
    }.getOrDefault(emptyList())
}
