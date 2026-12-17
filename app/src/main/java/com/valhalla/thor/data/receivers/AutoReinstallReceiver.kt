// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.data.receivers

import com.valhalla.thor.data.repository.ReviewedInstallerChoices
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.valhalla.thor.ThorApplication
import com.valhalla.thor.data.repository.readInstallerOfRecord
import com.valhalla.thor.domain.model.Installers
import com.valhalla.thor.domain.model.PrivilegeMode
import com.valhalla.thor.domain.model.isUsablePackageName
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.PrivilegeStateProvider
import com.valhalla.thor.domain.repository.SystemRepository
import com.valhalla.thor.util.Logger
import com.valhalla.superuser.utils.escapeForShell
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
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_PACKAGE_ADDED && action != Intent.ACTION_PACKAGE_REPLACED) return

        val packageName = intent.data?.schemeSpecificPart ?: return
        if (packageName.isBlank() || !PACKAGE_NAME_REGEX.matches(packageName)) return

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
                    val targetInstaller = prefs.preferredInstallerPackage ?: Installers.PLAY_STORE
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
                    preserveGooglePlayInstaller(
                        packageName = packageName,
                        privilege = privilege,
                        currentInstaller = {
                            context.packageManager.readInstallerOfRecord(packageName)
                        },
                        execute = { command -> systemRepository.executeShellCommand(command) },
                        targetInstaller = targetInstaller,
                    )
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
