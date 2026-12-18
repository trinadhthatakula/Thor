// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.repository

import android.content.Context
import android.content.pm.PackageManager
import com.valhalla.thor.domain.model.ArchiveHeader
import com.valhalla.thor.domain.repository.ArchiveBundleVerification
import com.valhalla.thor.domain.repository.ArchiveBundleVerifier
import com.valhalla.thor.domain.repository.ParsedArchivePackageIdentity
import com.valhalla.thor.domain.repository.validateParsedArchiveBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single
import java.io.File
import java.util.UUID

@Single(binds = [ArchiveBundleVerifier::class])
class ArchiveBundleVerifierImpl(
    private val context: Context,
    @Named("io") private val ioDispatcher: CoroutineDispatcher,
) : ArchiveBundleVerifier {

    override suspend fun verify(
        bundle: File,
        header: ArchiveHeader,
    ): ArchiveBundleVerification = withContext(ioDispatcher) {
        val scratch = File(context.cacheDir, "archive-verify-${UUID.randomUUID()}")
        try {
            val inspection = inspectArchiveBundle(bundle, header.packageName)
            val plan = inspection.plan
            if (plan.installSet.isEmpty()) return@withContext ArchiveBundleVerification.Refused

            scratch.mkdirs()
            BundleZip.extractEntries(
                bundle,
                plan.installSet.map { it.substringAfterLast('/') },
                scratch,
            )

            // Verify the certificate of each selected split before trusting this archive.
            val info = context.packageManager.verifiedCluster(
                scratch,
                PackageManager.GET_SIGNING_CERTIFICATES,
            ) ?: return@withContext ArchiveBundleVerification.Refused
            val parsed = ParsedArchivePackageIdentity(
                packageName = info.packageName,
                versionCode = info.longVersionCode,
                signerSha256 = info.currentSignerSha256(),
                apkCount = 1 + info.splitNames.orEmpty().size,
            )
            validateParsedArchiveBundle(
                header = header,
                installSet = plan.installSet,
                parsed = parsed,
                resolvedObbCount = inspection.resolvedObbCount,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ArchiveBundleVerification.Refused
        } finally {
            // No suspension: verification scratch is removed even when the coroutine is cancelled.
            scratch.deleteRecursively()
        }
    }
}

internal data class ArchiveBundleInspection(
    val plan: BundleInstallPlan,
    val resolvedObbCount: Int,
)

private fun readArchiveBundle(bundle: File, packageName: String?): ArchiveBundleInspection {
    val contents = BundleZip.read(bundle, setOf("manifest.json", "info.json"))
    val manifest = contents.bytes["manifest.json"]?.let { parseXapkManifest(String(it)) }
    val apkm = contents.bytes["info.json"]?.let { parseApkmInfo(String(it)) }
    val packageHint = manifest?.packageName?.takeIf { it.isNotBlank() }
        ?: apkm?.packageName?.takeIf { it.isNotBlank() }
    val plan = resolveBundlePlan(
        contents.entryNames,
        manifest?.splitApkFiles(),
        manifest?.baseApkFile(),
        packageHint,
        requireCompleteManifest = manifest != null,
    )
    val obbCount = if (packageName != null) {
        resolveExpansions(
            packageName = packageName,
            declared = manifest?.expansions.orEmpty(),
            entryNames = contents.entryNames,
        ).size
    } else {
        0
    }
    return ArchiveBundleInspection(plan = plan, resolvedObbCount = obbCount)
}

internal fun inspectArchiveBundle(bundle: File, packageName: String): ArchiveBundleInspection =
    readArchiveBundle(bundle, packageName)

internal fun archiveBundlePlan(bundle: File): BundleInstallPlan =
    readArchiveBundle(bundle, packageName = null).plan
