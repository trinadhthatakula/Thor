// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.data.repository

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valhalla.thor.domain.model.InstallOptions
import com.valhalla.thor.domain.model.InstallSessionUnresolved
import com.valhalla.thor.domain.model.InstallerSource
import com.valhalla.thor.domain.model.PrivilegeCommandClass
import com.valhalla.thor.domain.model.ShellCommandTimedOut
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ReviewedInstallerChoicesTest {
    private val chosenSource = InstallerSource("org.fdroid.fdroid", "F-Droid")
    private val options = InstallOptions(installer = chosenSource)

    @Test
    fun pendingChoiceDoesNotWaiveEventBeforeCommitChangesTimestamp() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val pkg = "com.example.choice.precommit"
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = pkg
            lastUpdateTime = 1_000L
        })
        shadowOf(pm).setInstallSourceInfo(pkg, chosenSource.packageName, chosenSource.packageName)

        ReviewedInstallerChoices.duringInstall(pm, pkg, options, onSuccess = {}, fallbackInstaller = app.packageName) { onCommitted ->
            // Before Android commits, lastUpdateTime is unchanged so a stale pending event is not waived.
            assertFalse(ReviewedInstallerChoices.appliesTo(app, pkg))

            // Once Android commits and advances lastUpdateTime, active protection applies before onCommitted.
            shadowOf(pm).installPackage(PackageInfo().apply {
                packageName = pkg
                lastUpdateTime = 2_000L
            })
            shadowOf(pm).setInstallSourceInfo(pkg, chosenSource.packageName, chosenSource.packageName)
            assertTrue(ReviewedInstallerChoices.appliesTo(app, pkg))

            onCommitted()
        }

        assertTrue(ReviewedInstallerChoices.appliesTo(app, pkg))
    }

    @Test
    fun timedOutCommitRemainsProtectedAfterDuringInstallExits() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val cases = listOf(
            "com.example.choice.shizuku.timeout" to { throw InstallSessionUnresolved("Shizuku timed out") },
            "com.example.choice.root.timeout" to { throw ShellCommandTimedOut(PrivilegeCommandClass("installer.session")) },
        )

        cases.forEachIndexed { index, (pkg, throwTimeout) ->
            shadowOf(pm).installPackage(PackageInfo().apply {
                packageName = pkg
                lastUpdateTime = 1_000L + index
            })

            var caught: Throwable? = null
            try {
                ReviewedInstallerChoices.duringInstall(pm, pkg, options, onSuccess = {}, fallbackInstaller = app.packageName) { _ ->
                    // Android committed the package (using Thor fallback attribution) before the shell reply timed out.
                    shadowOf(pm).installPackage(PackageInfo().apply {
                        packageName = pkg
                        lastUpdateTime = 2_000L + index
                    })
                    shadowOf(pm).setInstallSourceInfo(pkg, app.packageName, app.packageName)
                    throwTimeout()
                }
            } catch (t: Throwable) {
                caught = t
            }

            assertTrue(caught is InstallSessionUnresolved || caught is ShellCommandTimedOut)
            assertTrue("Timed-out committed install for $pkg must stay protected", ReviewedInstallerChoices.appliesTo(app, pkg))
        }
    }

    @Test
    fun timedOutOrFailedInstallWithoutCommitDoesNotProtect() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val pkg = "com.example.choice.nocommit"
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = pkg
            lastUpdateTime = 1_000L
        })
        shadowOf(pm).setInstallSourceInfo(pkg, chosenSource.packageName, chosenSource.packageName)

        try {
            ReviewedInstallerChoices.duringInstall(pm, pkg, options, onSuccess = {}, fallbackInstaller = app.packageName) { _ ->
                throw InstallSessionUnresolved("Timed out before commit")
            }
        } catch (_: InstallSessionUnresolved) {
        }

        assertFalse(ReviewedInstallerChoices.appliesTo(app, pkg))
    }

    @Test
    fun unresolvedResultValueWithCommittedPackageRemainsProtected() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val pkg = "com.example.choice.result.timeout"
        val playOptions = InstallOptions(installer = InstallerSource("com.android.vending", "com.android.vending"))
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = pkg
            lastUpdateTime = 1_000L
        })

        val outcome = ReviewedInstallerChoices.duringInstall(
            pm = pm,
            app = pkg,
            options = playOptions,
            onSuccess = {},
            fallbackInstaller = app.packageName,
            isUnresolved = { it.exceptionOrNull() is ShellCommandTimedOut },
        ) { _ ->
            shadowOf(pm).installPackage(PackageInfo().apply {
                packageName = pkg
                lastUpdateTime = 2_000L
            })
            shadowOf(pm).setInstallSourceInfo(pkg, "com.android.vending", "com.android.vending")
            Result.failure<Unit>(ShellCommandTimedOut(PrivilegeCommandClass("reinstall")))
        }

        assertTrue(outcome.isFailure)
        assertTrue(ReviewedInstallerChoices.appliesTo(app, pkg))
    }

    @Test
    fun retainsMoreThan64CompletedChoicesDuringBulkSweep() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val playOptions = InstallOptions(installer = InstallerSource("com.android.vending", "com.android.vending"))
        val total = 100
        val packages = (1..total).map { "com.example.choice.bulk.$it" }

        packages.forEachIndexed { index, pkg ->
            shadowOf(pm).installPackage(PackageInfo().apply {
                packageName = pkg
                lastUpdateTime = 1_000L + index
            })
            ReviewedInstallerChoices.duringInstall(
                pm = pm,
                app = pkg,
                options = playOptions,
                onSuccess = {},
                fallbackInstaller = app.packageName,
            ) { onCommitted ->
                shadowOf(pm).installPackage(PackageInfo().apply {
                    packageName = pkg
                    lastUpdateTime = 5_000L + index
                })
                shadowOf(pm).setInstallSourceInfo(pkg, "com.android.vending", "com.android.vending")
                onCommitted()
            }
        }

        assertTrue(
            "Earliest package in a $total-package sweep must still be protected",
            ReviewedInstallerChoices.appliesTo(app, packages.first()),
        )
        assertTrue(ReviewedInstallerChoices.appliesTo(app, packages.last()))
    }
}
