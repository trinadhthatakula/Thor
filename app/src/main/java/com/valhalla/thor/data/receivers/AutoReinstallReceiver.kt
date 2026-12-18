// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.receivers

import com.valhalla.thor.data.repository.ReviewedInstallerChoices
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.valhalla.thor.ThorApplication
import com.valhalla.thor.data.repository.readInstallerOfRecord
import com.valhalla.thor.data.source.local.thorUserId
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.model.PackageLeaseResult
import com.valhalla.thor.domain.model.PackageOperationOwner
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.PrivilegeExecutionContext
import com.valhalla.thor.domain.model.PrivilegeExecutionLane
import com.valhalla.thor.domain.model.PrivilegeExecutionTimeouts
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.isUsablePackageName
import com.valhalla.thor.domain.repository.PackageOperationCoordinator
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.SystemRepository
import com.valhalla.thor.util.Logger
import com.valhalla.superuser.utils.escapeForShell
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class AutoReinstallReceiver(private val wandaOnly: Boolean = false) : BroadcastReceiver(), KoinComponent {

    private val preferenceRepository: PreferenceRepository by inject()
    private val systemRepository: SystemRepository by inject()
    private val privilege: PrivilegeStateProvider by inject()
    private val wandaReinstall: WandaAutoReinstall by inject()
    private val operations: PackageOperationCoordinator by inject()

    companion object {
        /** Modern Android delivers implicit package additions and replacements to a live receiver. */
        fun registerWandaListener(context: Context): AutoReinstallReceiver {
            val receiver = AutoReinstallReceiver(wandaOnly = true)
            val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            return receiver
        }

        private const val TAG = "AutoReinstallReceiver"
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9._]+$")
        internal val refusedCustomReinstalls = ConcurrentHashMap<String, Set<Long>>()
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_PACKAGE_ADDED && action != Intent.ACTION_PACKAGE_REPLACED) return

        val packageName = intent.data?.schemeSpecificPart ?: return
        if (packageName.isBlank() || !PACKAGE_NAME_REGEX.matches(packageName)) return
        if (packageName == context.packageName) return

        if (wandaOnly && privilege.state.value.active != PrivilegeMode.WANDA) return
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Leave time to finish the pending broadcast even when a privilege probe stalls.
                withTimeout(8_000) {
                    val prefs = preferenceRepository.userPreferences.first()
                    if (!prefs.autoReinstallEnabled) {
                        return@withTimeout
                    }
                    if (ReviewedInstallerChoices.appliesTo(context, packageName)) return@withTimeout
                    val targetInstaller = prefs.autoReinstallInstallerPackage ?: Installers.PLAY_STORE
                    if (privilege.state.first { it.isReady }.active == PrivilegeMode.WANDA) {
                        val stamp = wandaReinstall.candidateStamp(packageName, targetInstaller) ?: return@withTimeout
                        // The paired shell belongs to this live Thor process. A large split set can
                        // outlast the broadcast deadline, so release it after dispatch.
                        (context.applicationContext as ThorApplication).launchInApplicationScope(Dispatchers.IO) {
                            wandaReinstall.run(packageName, stamp)
                        }
                        return@withTimeout
                    }
                    if (wandaOnly) return@withTimeout
                    if (targetInstaller == Installers.PLAY_STORE) {
                        val execution = autoReinstallExecutionContext(packageName)
                        preserveGooglePlayInstaller(
                            packageName = packageName,
                            privilege = privilege,
                            currentInstaller = {
                                context.packageManager.readInstallerOfRecord(packageName)
                            },
                            execute = { command -> systemRepository.executeShellCommand(command, execution) },
                        )
                    } else {
                        val stamp = customReinstallCandidateStamp(context, packageName, targetInstaller)
                            ?: return@withTimeout
                        if (isCustomReinstallRefused(refusedCustomReinstalls, packageName, targetInstaller, stamp)) {
                            return@withTimeout
                        }
                        (context.applicationContext as ThorApplication).launchInApplicationScope(Dispatchers.IO) {
                            runCustomAutoReinstall(context, packageName, targetInstaller, stamp)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Logger.e(TAG, "Error in AutoReinstallReceiver process.", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun runCustomAutoReinstall(
        context: Context,
        packageName: String,
        targetInstaller: String,
        eventStamp: Long,
    ) {
        try {
            val lease = operations.withPackageLease(
                packageName,
                PackageOperationOwner.REINSTALL,
                PrivilegeExecutionTimeouts.SWEEP_COMMAND,
            ) {
                val prefs = preferenceRepository.userPreferences.first()
                val snapshot = readCustomReinstallSnapshot(context, packageName, targetInstaller)
                if (!prefs.autoReinstallEnabled ||
                    (prefs.autoReinstallInstallerPackage ?: Installers.PLAY_STORE) != targetInstaller ||
                    ReviewedInstallerChoices.appliesTo(context, packageName) ||
                    isCustomReinstallRefused(refusedCustomReinstalls, packageName, targetInstaller, eventStamp) ||
                    snapshot == null ||
                    snapshot.stamp != eventStamp
                ) return@withPackageLease

                val execution = autoReinstallExecutionContext(packageName)
                val outcome = preserveCustomInstallerOutcome(
                    packageName = packageName,
                    userId = thorUserId,
                    targetInstaller = targetInstaller,
                    privilege = privilege,
                    currentInstaller = { context.packageManager.readInstallerOfRecord(packageName) },
                    execute = { command -> systemRepository.executeShellCommand(command, execution) },
                    allowTestOnly = snapshot.allowTestOnly,
                    expectedPaths = snapshot.apkPaths,
                )
                recordCustomReinstallResult(
                    refusals = refusedCustomReinstalls,
                    packageName = packageName,
                    targetInstaller = targetInstaller,
                    eventStamp = eventStamp,
                    outcome = outcome,
                    readCurrentStamp = { customReinstallCandidateStamp(context, packageName, targetInstaller) },
                )
            }
            if (lease is PackageLeaseResult.Busy) Logger.w(TAG, "Package is busy: $packageName")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Logger.e(TAG, "Custom auto-reinstall failed for $packageName", t)
        }
    }

}

internal fun autoReinstallExecutionContext(packageName: String): PrivilegeExecutionContext =
    PrivilegeExecutionContext(
        lane = PrivilegeExecutionLane.SWEEP,
        commandClass = PrivilegeCommandClass("sweep.reinstall"),
        packageName = packageName,
        commandTimeout = PrivilegeExecutionTimeouts.SWEEP_COMMAND,
    )

internal data class CustomInstallerPreserveOutcome(
    val verified: Boolean,
    val sessionCommitted: Boolean,
)

internal fun customReinstallRefusalKey(packageName: String, targetInstaller: String): String =
    "$packageName|$targetInstaller"

internal fun isCustomReinstallRefused(
    refusals: Map<String, Set<Long>>,
    packageName: String,
    targetInstaller: String,
    stamp: Long,
): Boolean = refusals[customReinstallRefusalKey(packageName, targetInstaller)]?.contains(stamp) == true

internal fun recordCustomReinstallResult(
    refusals: MutableMap<String, Set<Long>>,
    packageName: String,
    targetInstaller: String,
    eventStamp: Long,
    outcome: CustomInstallerPreserveOutcome,
    readCurrentStamp: () -> Long?,
) {
    val key = customReinstallRefusalKey(packageName, targetInstaller)
    if (outcome.verified) {
        refusals.remove(key)
        return
    }
    val committedStamp = if (outcome.sessionCommitted) readCurrentStamp() else null
    refusals[key] = buildSet {
        add(eventStamp)
        if (committedStamp != null) add(committedStamp)
    }
}

@Suppress("DEPRECATION")
internal fun isTestOnlyPackage(context: Context, packageName: String): Boolean = try {
    val flags = context.packageManager.getPackageInfo(packageName, 0).applicationInfo?.flags ?: 0
    (flags and ApplicationInfo.FLAG_TEST_ONLY) != 0
} catch (_: PackageManager.NameNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

internal data class CustomReinstallSnapshot(
    val stamp: Long,
    val apkPaths: List<String>,
    val allowTestOnly: Boolean,
)

@Suppress("DEPRECATION")
internal fun readCustomReinstallSnapshot(
    context: Context,
    packageName: String,
    targetInstaller: String,
): CustomReinstallSnapshot? {
    if (packageName == context.packageName) return null
    val pm = context.packageManager
    return try {
        val info = pm.getPackageInfo(packageName, 0)
        if (pm.readInstallerOfRecord(packageName) == targetInstaller) return null
        val appInfo = info.applicationInfo
        val appFlags = appInfo?.flags ?: 0
        if (appFlags and ApplicationInfo.FLAG_SYSTEM != 0) return null
        val apkPaths = buildList {
            appInfo?.sourceDir?.takeIf { it.startsWith("/") && it.endsWith(".apk") }?.let(::add)
            appInfo?.splitSourceDirs?.filter { it.startsWith("/") && it.endsWith(".apk") }?.let(::addAll)
        }
        val allowTestOnly = (appFlags and ApplicationInfo.FLAG_TEST_ONLY) != 0
        CustomReinstallSnapshot(
            stamp = info.lastUpdateTime,
            apkPaths = apkPaths,
            allowTestOnly = allowTestOnly,
        )
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

internal fun customReinstallCandidateStamp(
    context: Context,
    packageName: String,
    targetInstaller: String,
): Long? = readCustomReinstallSnapshot(context, packageName, targetInstaller)?.stamp

internal fun reinstallExistingPackageSessionCommand(
    packageName: String,
    userId: Int,
    installerPackage: String,
    allowTestOnly: Boolean = false,
    expectedPaths: List<String> = emptyList(),
): String {
    require(isUsablePackageName(packageName) && isUsablePackageName(installerPackage) && userId >= 0)
    val pkg = packageName.escapeForShell()
    val installer = installerPackage.escapeForShell()
    val testOnlyFlag = if (allowTestOnly) " -t" else ""
    val template = """
        (
        case "${'$'}(id -u)" in 0|2000) ;; *) exit 1 ;; esac
        PATHS=${'$'}(pm path --user $userId $pkg) || exit 1
        [ -n "${'$'}PATHS" ] || exit 1
        __EXPECTED_GUARD__
        CREATE_OUT=${'$'}(pm install-create -r$testOnlyFlag -i $installer --user $userId --install-reason 0 2>&1)
        SID=${'$'}(printf '%s\n' "${'$'}CREATE_OUT" | sed -n 's/.*\[\([0-9]*\)\].*/\1/p')
        [ -n "${'$'}SID" ] || { printf '%s\n' "${'$'}CREATE_OUT" 1>&2; exit 1; }
        IDX=0
        while IFS= read -r LINE; do
            APK=${'$'}{LINE#package:}
            [ -n "${'$'}APK" ] || continue
            case "${'$'}APK" in
                /*.apk) ;;
                *) pm install-abandon "${'$'}SID" 2>/dev/null; exit 1 ;;
            esac
            if ! WERR=${'$'}(pm install-write "${'$'}SID" "split${'$'}IDX.apk" "${'$'}APK" 2>&1); then
                pm install-abandon "${'$'}SID" 2>/dev/null
                printf '%s\n' "${'$'}WERR" 1>&2
                exit 1
            fi
            IDX=${'$'}((IDX + 1))
        done <<EOF
        ${'$'}PATHS
        EOF
        if [ "${'$'}IDX" -eq 0 ]; then
            pm install-abandon "${'$'}SID" 2>/dev/null
            exit 1
        fi
        COMMIT=${'$'}(pm install-commit "${'$'}SID" 2>&1)
        case "${'$'}COMMIT" in
            *Success*) exit 0 ;;
            *) pm install-abandon "${'$'}SID" 2>/dev/null; printf '%s\n' "${'$'}COMMIT" 1>&2; exit 1 ;;
        esac
        )
    """.trimIndent()
    val expectedGuard = if (expectedPaths.isEmpty()) {
        ""
    } else {
        val expectedLines = expectedPaths
            .map { "package:$it" }
            .sorted()
            .joinToString("\n")
            .escapeForShell()
        "[ \"\$(printf '%s\\n' \"\$PATHS\" | sort)\" = $expectedLines ] || exit 1"
    }
    return if (expectedGuard.isEmpty()) {
        template.replace("__EXPECTED_GUARD__\n", "")
    } else {
        template.replace("__EXPECTED_GUARD__", expectedGuard)
    }
}

internal suspend fun preserveCustomInstaller(
    packageName: String,
    userId: Int,
    targetInstaller: String,
    privilege: PrivilegeStateProvider,
    currentInstaller: () -> String?,
    execute: suspend (String) -> Result<Pair<Int, String?>>,
    allowTestOnly: Boolean = false,
    expectedPaths: List<String> = emptyList(),
): Boolean = preserveCustomInstallerOutcome(
    packageName = packageName,
    userId = userId,
    targetInstaller = targetInstaller,
    privilege = privilege,
    currentInstaller = currentInstaller,
    execute = execute,
    allowTestOnly = allowTestOnly,
    expectedPaths = expectedPaths,
).verified

internal suspend fun preserveCustomInstallerOutcome(
    packageName: String,
    userId: Int,
    targetInstaller: String,
    privilege: PrivilegeStateProvider,
    currentInstaller: () -> String?,
    execute: suspend (String) -> Result<Pair<Int, String?>>,
    allowTestOnly: Boolean = false,
    expectedPaths: List<String> = emptyList(),
): CustomInstallerPreserveOutcome {
    require(isUsablePackageName(packageName) && isUsablePackageName(targetInstaller) && userId >= 0)
    val active = privilege.state.first { it.isReady }.active
    if (active != PrivilegeMode.ROOT && active != PrivilegeMode.SHIZUKU) {
        return CustomInstallerPreserveOutcome(verified = false, sessionCommitted = false)
    }
    if (currentInstaller() == targetInstaller) {
        return CustomInstallerPreserveOutcome(verified = true, sessionCommitted = false)
    }

    val result = execute(
        reinstallExistingPackageSessionCommand(
            packageName = packageName,
            userId = userId,
            installerPackage = targetInstaller,
            allowTestOnly = allowTestOnly,
            expectedPaths = expectedPaths,
        )
    )
    result.exceptionOrNull()?.let { error ->
        if (error is CancellationException) throw error
        Logger.e("AutoReinstallReceiver", "Failed to run custom installer session", error)
        return CustomInstallerPreserveOutcome(verified = false, sessionCommitted = false)
    }
    val (exitCode, output) = result.getOrThrow()
    val sessionCommitted = exitCode == 0
    val verified = sessionCommitted && currentInstaller() == targetInstaller
    if (verified) {
        Logger.i("AutoReinstallReceiver", "Verified $targetInstaller installer for $packageName")
    } else {
        Logger.e("AutoReinstallReceiver", "Installer was not changed to $targetInstaller for $packageName ($exitCode): $output")
    }
    return CustomInstallerPreserveOutcome(verified = verified, sessionCommitted = sessionCommitted)
}

/** The background equivalent of Fix Store must honor the same capability and readback. */
internal suspend fun preserveGooglePlayInstaller(
    packageName: String,
    privilege: PrivilegeStateProvider,
    currentInstaller: () -> String?,
    execute: suspend (String) -> Result<Pair<Int, String?>>,
    targetInstaller: String = Installers.PLAY_STORE,
): Boolean {
    require(isUsablePackageName(targetInstaller))
    val active = privilege.state.first { it.isReady }.active
    if (active != PrivilegeMode.ROOT && active != PrivilegeMode.SHIZUKU) return false
    if (currentInstaller() == targetInstaller) return true

    val escapedPackage = packageName.escapeForShell()
    val escapedInstaller = targetInstaller.escapeForShell()
    // The active gateway can change after the probe. Do not attempt set-installer if routing
    // falls back to an ordinary device-owner UID in the meantime.
    val command = "( case \"\$(id -u)\" in 0|2000) " +
        "pm set-installer $escapedPackage $escapedInstaller;; *) exit 1;; esac )"
    val result = execute(command)
    result.exceptionOrNull()?.let { error ->
        if (error is CancellationException) throw error
        Logger.e("AutoReinstallReceiver", "Failed to run set-installer command", error)
        return false
    }
    val (exitCode, output) = result.getOrThrow()
    val verified = exitCode == 0 && currentInstaller() == targetInstaller
    if (verified) {
        Logger.i("AutoReinstallReceiver", "Verified $targetInstaller installer for $packageName")
    } else {
        Logger.e("AutoReinstallReceiver", "Installer was not changed to $targetInstaller for $packageName ($exitCode): $output")
    }
    return verified
}
