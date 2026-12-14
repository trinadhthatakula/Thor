// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import com.valhalla.thor.R
import com.valhalla.thor.domain.model.AnalyzedPackage
import com.valhalla.thor.domain.model.AppMetadata
import com.valhalla.thor.domain.model.InstallGroup
import com.valhalla.thor.domain.model.StagedPackage
import com.valhalla.thor.util.getDisplayName
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser

private class SelectionTooLarge : IOException("The selected APKs exceed the staging limit")

private data class Member(val file: File, val packageName: String, val split: String?)

// PackageManager's single-APK parser rejects a standalone config split. Its manifest can still
// identify the group; the platform cluster parser verifies all bytes and signers before review.
private fun readMember(context: Context, file: File): Member {
    val source = ApplicationInfo().apply {
        packageName = context.packageName
        sourceDir = file.path
        publicSourceDir = file.path
    }
    val resources = context.packageManager.getResourcesForApplication(source)
    return resources.assets.openXmlResourceParser("AndroidManifest.xml").use { xml ->
        while (xml.eventType != XmlPullParser.START_TAG && xml.eventType != XmlPullParser.END_DOCUMENT) xml.next()
        require(xml.name == "manifest")
        val pkg = requireNotNull(xml.getAttributeValue(null, "package")).also { require(it.isNotBlank()) }
        Member(file, pkg, xml.getAttributeValue(null, "split")?.takeIf(String::isNotEmpty))
    }
}

internal suspend fun analyzeLooseApks(
    context: Context,
    uris: List<Uri>,
    staging: File,
    metadata: suspend (PackageInfo, File) -> AppMetadata,
): List<InstallGroup> {
    val scratch = Files.createTempDirectory(staging.toPath(), "batch-").toFile()
    val owned = mutableListOf<File>()
    val ctx = currentCoroutineContext()
    try {
        val members = mutableListOf<Member>()
        val result = mutableListOf<InstallGroup>()
        var remaining = MAX_EXTRACTED_TOTAL_BYTES
        for ((index, uri) in uris.withIndex()) {
            ctx.ensureActive()
            val file = File(scratch, "$index.apk")
            try {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                input.use { source ->
                    file.outputStream().use { output ->
                        if (source.copyAtMostTo(output, remaining, checkActive = ctx::ensureActive) == null) {
                            throw SelectionTooLarge()
                        }
                    }
                }
                members += readMember(context, file)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (size: SelectionTooLarge) {
                throw size
            } catch (_: Exception) {
                val name = runCatching { uri.getDisplayName(context) }.getOrNull() ?: uri.lastPathSegment.orEmpty()
                result += InstallGroup(name, problem = R.string.error_parse_package)
            } finally {
                remaining -= file.length()
            }
        }
        for ((pkg, group) in members.groupBy { it.packageName }) {
            ctx.ensureActive()
            val base = group.singleOrNull { it.split == null }
            if (base == null || group.distinctBy { it.split }.size != group.size) {
                val problem = if (group.none { it.split == null }) R.string.install_missing_base else R.string.install_conflicting_files
                result += InstallGroup(pkg, problem = problem)
                continue
            }
            val dir = File(scratch, "group-${result.size}").also { check(it.mkdir()) }
            val files = (listOf(base) + group.filter { it !== base }).mapIndexed { i, member ->
                File(dir, if (i == 0) "base.apk" else "split_$i.apk").also { check(member.file.renameTo(it)) }
            }
            val info = try {
                context.packageManager.verifiedCluster(dir, PackageManager.GET_PERMISSIONS)
            } catch (_: Exception) {
                null
            }
            if (info?.packageName != pkg || info.currentSignerSha256().isEmpty() ||
                info.splitNames.orEmpty().toSet() != group.mapNotNull { it.split }.toSet()
            ) {
                result += InstallGroup(pkg, problem = R.string.install_conflicting_files)
                continue
            }
            val meta = try {
                metadata(info, files.first())
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: OutOfMemoryError) {
                // An APK icon can exhaust the bitmap heap during preview.
                null
            } catch (_: Exception) {
                null
            }
            if (meta == null) {
                result += InstallGroup(pkg, problem = R.string.error_parse_package)
                continue
            }
            val output = File.createTempFile("staged_", if (files.size == 1) ".apk" else ".apks", staging)
            owned.add(output)
            val entries = if (files.size == 1) {
                check(files.first().renameTo(output))
                null
            } else {
                ZipOutputStream(output.outputStream().buffered()).use { zip ->
                    zip.setLevel(0)
                    files.forEach { file ->
                        zip.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { input ->
                            checkNotNull(input.copyAtMostTo(zip, file.length(), checkActive = ctx::ensureActive))
                        }
                        zip.closeEntry()
                    }
                }
                files.map(File::getName)
            }
            result += InstallGroup(pkg, AnalyzedPackage(meta, StagedPackage(output, output.name, entries)), files.size)
            dir.deleteRecursively()
        }
        ctx.ensureActive()
        return result
    } catch (failure: Throwable) {
        owned.forEach(File::delete)
        throw failure
    } finally {
        scratch.deleteRecursively()
    }
}
