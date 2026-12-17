// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor

import com.valhalla.thor.data.receivers.AutoReinstallReceiver
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.rosan.dhizuku.api.Dhizuku
import com.valhalla.bypass.Bypass
import com.valhalla.thor.core.ThorShellConfig
import com.valhalla.thor.data.backup.ArchiveOrphanSweeper
import com.valhalla.thor.data.backup.job.LaunchSweepBarrier
import com.valhalla.thor.data.freezer.PrivilegeSweepReconciler
import com.valhalla.thor.data.permission.SelfPermissionGranter
import com.valhalla.thor.data.service.AutoFreezeManager
import com.valhalla.thor.data.source.local.dhizuku.DhizukuHelper
import com.valhalla.thor.domain.repository.PreferenceRepository
import com.valhalla.thor.domain.repository.SystemRepository
import com.valhalla.thor.presentation.settings.BillingProcessor
import com.valhalla.thor.presentation.share.ReadyShareRetentionStartup
import com.valhalla.thor.presentation.utils.AppIconFetcher
import com.valhalla.thor.presentation.utils.AppIconKeyer
import com.valhalla.thor.presentation.utils.ArchiveIconFetcher
import com.valhalla.thor.presentation.utils.ArchiveIconKeyer
import com.valhalla.thor.util.AppLocale
import com.valhalla.thor.util.LocaleManager
import com.valhalla.thor.util.LocaleRevision
import com.valhalla.thor.util.LocalizedResources
import com.valhalla.thor.util.Logger
import com.valhalla.thor.util.koinLogLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.androidx.workmanager.koin.workManagerFactory
import org.koin.core.annotation.KoinApplication
import org.koin.core.qualifier.named
import org.koin.plugin.module.dsl.startKoin

@KoinApplication
open class ThorApplication : Application(), SingletonImageLoader.Factory {

    /**
     * The application context's locale, at process start **and afterwards**.
     *
     * [attachBaseContext] is the only wrap this object will ever get —
     * `ContextWrapper.attachBaseContext` throws `IllegalStateException("Base context already set")`
     * on a second call — so it alone freezes the application context at whatever the mirror said
     * when the process started. [getResources] is what makes it track a later change; see
     * [LocalizedResources] for why one `getResources()` override moves every `getString` in the
     * process.
     *
     * ### What tracks a runtime language change, and what does not
     *
     * **Tracks it, immediately.** Everything that resolves a string through the Koin
     * `androidContext()` — which is this object — reads [getResources] at the moment it resolves,
     * so it is correct from the next call onwards: `ShizukuSystemGateway` and `DhizukuSystemGateway`
     * (`freeze_system_app_requires_root` and `freeze_system_app_removal_failed`, toasted by
     * `FreezerViewModel`), `AppBundleFileStoreImpl` (export destination names), the suspended-app
     * dialog strings in `Shizuku.kt` / `Dhizuku.kt`, `FreezerShortcutManager.disableAppShortcut`,
     * and `BulkResultNotifier`'s notification title.
     *
     * **Tracks it at the next publish, not at the change.** `BulkResultNotifier`'s *channel* name:
     * `ensureChannel` runs on every `post()` and `createNotificationChannel` updates the name of an
     * existing channel, so it is corrected the next time a bulk run reports — not the moment the
     * user picks a language.
     *
     * **Only tracks it because something re-publishes.** The Freeze-all / Unfreeze-all *dynamic*
     * shortcut labels are a copy held by the launcher, and `getResources()` cannot reach a copy. It
     * is [onCreate]'s `appliedTag` collector that re-runs `syncShortcuts`, and only for the
     * dynamic pair. A bulk shortcut the user has **pinned** keeps its old label until they pin it
     * again: `ShortcutManager` rate-limits background updates and re-pushing every pinned id on a
     * language change would spend that budget on cosmetics.
     *
     * **Never tracks it, on any API level.** The QS tile's manifest `android:label`, read by
     * SystemUI out of Thor's APK with SystemUI's own resources — see `FreezerTileService`.
     *
     * A no-op above API 32, where `ActivityThread` merges the platform's per-app locale into this
     * context's own configuration and there is nothing left to do — see
     * [AppLocale.overridesConfiguration].
     */
    override fun attachBaseContext(base: Context) {
        // The RAW base, deliberately, not getBaseContext() afterwards: LocalizedResources must
        // rebuild from the ContextImpl the framework keeps current, not from a wrap of a wrap.
        localizedResources = LocalizedResources(base)
        systemLocaleTag = firstLocaleTag(base.resources.configuration)
        super.attachBaseContext(AppLocale.wrap(base))
    }

    /** Rebuilt on a language change; see [attachBaseContext]. Never read before it is assigned. */
    @Volatile
    private var localizedResources: LocalizedResources? = null

    /**
     * The **system** locale as last seen, which is not necessarily the one Thor renders in.
     *
     * Seeded from the raw base in [attachBaseContext] so that the first [onConfigurationChanged] —
     * which may well be a night-mode or font-scale change — is not mistaken for a language change.
     */
    @Volatile
    private var systemLocaleTag: String? = null

    override fun getResources(): Resources =
        localizedResources?.current() ?: super.getResources()

    /**
     * Two jobs, both of them consequences of holding a context the framework cannot re-attach.
     *
     * `AppLocale.wrap` pins the whole configuration and not only the locale (see its KDoc), so the
     * cached `Resources` must be dropped whenever the system's configuration moves. Cheap: this
     * fires on device-language, night-mode, density and font-scale changes, all of them user-driven,
     * and the rebuild is one `createConfigurationContext`.
     *
     * The locale comparison then covers the language changes that [AppLocale.appliedTag] cannot see:
     * a change made in *system* Settings → Apps → Thor → Language on API 33+, and a device-wide
     * language change for a user who left Thor on "System default" on any API level. Neither writes
     * Thor's mirror, and a device-wide language change since API 24 recreates activities without
     * restarting the process — so without this, the launcher labels would keep the old language
     * until the next cold start.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        localizedResources?.invalidate()
        val tag = firstLocaleTag(newConfig)
        if (tag != systemLocaleTag) {
            systemLocaleTag = tag
            republishLocalisedLabels()
        }
    }

    private fun firstLocaleTag(configuration: Configuration): String? =
        configuration.locales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()

    /**
     * Re-resolves the localised strings that have already been **copied** somewhere [getResources]
     * cannot reach.
     *
     * [getResources] fixes every string Thor resolves *on demand*. A copy is a different problem,
     * and there are two kinds:
     *
     * - **In this process.** The app-label cache in Room holds a label per row, resolved at scan
     *   time. [LocaleRevision] is how the repository hears about the change; see its KDoc for the
     *   one half of the problem it deliberately leaves to `ACTION_LOCALE_CHANGED`.
     * - **In someone else's process.** A launcher shortcut label is a copy `ShortcutManager` handed
     *   the launcher at publish time. Only the dynamic Freeze-all / Unfreeze-all pair is re-pushed:
     *   `syncShortcuts` is idempotent and takes the enabled flag from the preference, so this
     *   publishes nothing a user has turned off. Pinned per-app shortcuts are deliberately left —
     *   re-pushing every pinned id on a language change spends `ShortcutManager`'s background update
     *   budget on cosmetics.
     *
     * Both call sites below are language changes this process can actually observe, which is why
     * this is the only place that emits on [LocaleRevision].
     */
    private fun republishLocalisedLabels() {
        LocaleRevision.bump()
        appScope.launch {
            runCatching {
                val prefs = preferenceRepository.userPreferences.first()
                freezerShortcutManager.syncShortcuts(!prefs.settingsLost && !prefs.disableShortcuts)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                Logger.e("ThorApp", "Shortcut label refresh failed", throwable)
            }
        }
    }

    private val systemRepository: SystemRepository by inject()

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(AppIconKeyer())
                add(AppIconFetcher.Factory(context))
                add(ArchiveIconKeyer())
                add(ArchiveIconFetcher.Factory(context, systemRepository))
            }
            .crossfade(true)
            .build()
    }

    private val preferenceRepository: PreferenceRepository by inject()
    private val localeManager: LocaleManager by inject()
    private var wandaInstallReceiver: AutoReinstallReceiver? = null
    private val autoFreezeManager: AutoFreezeManager by inject()
    private val freezerShortcutManager: com.valhalla.thor.data.launcher.FreezerShortcutManager by inject()
    private val archiveOrphanSweeper: ArchiveOrphanSweeper by inject()
    private val readyShareRetentionStartup: ReadyShareRetentionStartup by inject()
    private val sharePrepareCleanup: com.valhalla.thor.data.backup.job.SharePrepareCleanup by inject()
    private val privilegeSweepReconciler: PrivilegeSweepReconciler by inject()

    /**
     * Released once the sweep below is over, and the only thing standing between a re-run export and
     * the sweep deleting its staging tree. Resolved here rather than injected into the worker alone,
     * because a barrier only works if both halves hold the *same* instance — which is what `@Single`
     * guarantees and what a worker-side `LaunchSweepBarrier()` would silently not.
     */
    private val launchSweepBarrier: LaunchSweepBarrier by inject()

    /**
     * Resolved here because a Koin `@Single` nobody injects is never constructed, so its observer
     * would never start — the same reason [autoFreezeManager] is resolved eagerly.
     *
     * Constructing it resolves `PrivilegeStateProvider`, which brings the first privilege probe
     * forward from "when the first ViewModel is built" to `onCreate`. That is milliseconds on the
     * path this app already takes (`MainScreen` composes immediately) and the probe launches into
     * `PrivilegeManager`'s own scope rather than blocking here.
     */
    private val selfPermissionGranter: SelfPermissionGranter by inject()

    /**
     * The sweep's dispatcher, injected rather than hardcoded even here.
     *
     * [appScope] runs on `Dispatchers.Main.immediate`, and the sweeper blocks on whoever calls it —
     * the same convention as `FileArchiveBreadcrumbStore` and `RestoreAppArchiveUseCase`. Left on
     * Main, a launch after a killed backup would `deleteRecursively()` a multi-gigabyte bundle tree on
     * the UI thread.
     */
    private val ioDispatcher: CoroutineDispatcher by inject(named("io"))

    // Retained, cancellable application-lifetime scope. A SupervisorJob keeps one failing
    // child from cancelling the others, and holding the reference lets us cancel it in
    // onTerminate so launched work doesn't outlive the process.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Launches process-lifetime work without giving short-lived Android components their own scope. */
    internal fun launchInApplicationScope(
        dispatcher: CoroutineDispatcher,
        block: suspend CoroutineScope.() -> Unit,
    ) {
        appScope.launch(dispatcher, block = block)
    }

    // Keep the Lazy handle so we can tear the billing client down only if it was actually
    // created this run — resolving the delegate would otherwise spin up a billing connection at
    // shutdown, the opposite of what we want.
    private val billingProcessorLazy = inject<BillingProcessor>()
    private val billingProcessor by billingProcessorLazy

    /** Test applications may suppress process startup before Koin, WorkManager, or Room is touched. */
    protected open fun shouldStartApplicationRuntime(): Boolean = true

    override fun onCreate() {
        super.onCreate()
        if (!shouldStartApplicationRuntime()) return

        // Logger gates every level on this flag, `e` included, so a build with it false emits no
        // Thor logcat at all. PRIVILEGE_TRACE is OR-ed in because the benchmark build type is
        // release-shaped (DEBUG == false) and would otherwise take its startup timings and print
        // none of them. See docs/follow-ups/release-builds-emit-no-thor-logcat.md.
        com.valhalla.thor.extension.api.Logger.isDebug =
            BuildConfig.DEBUG || BuildConfig.PRIVILEGE_TRACE

        startKoin<ThorApplication> {
            androidContext(this@ThorApplication)
            androidLogger(Logger.koinLogLevel)
            // Constructor injection for @KoinWorker workers. Reads Context out of the root scope,
            // so it has to follow androidContext(). Also performs WorkManager.initialize(), which
            // is why the manifest removes the androidx.startup initializer.
            workManagerFactory()
        }

        // WorkManager is initialized by workManagerFactory() above. Reconcile only afterwards, in
        // the retained application scope. Nonterminal rows belong to service cutover/recovery;
        // cancelled or pruned legacy WorkInfo is not evidence of their operation outcome.
        appScope.launch {
            try {
                privilegeSweepReconciler.pruneRetained()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("ThorApp", "privilege sweep reconciliation failed", e)
            }
        }

        Bypass.setLogger { message, throwable ->
            Logger.e("Bypass", message, throwable)
        }
        // Install the on-disk offset cache BEFORE the first bypass use (prepareThor below). This
        // lets the expensive core-oj dex scan be persisted on first launch and reloaded on every
        // later cold start, instead of re-running the mmap + dex parse each time.
        Bypass.init(this)
        Bypass.prepareThor()
        ThorShellConfig.init(this)

        // Hand the outcome to DhizukuHelper rather than dropping it. This init runs once, at process
        // start — which for a first-run user is *before* they have authorised Thor in Dhizuku, so it
        // returns false and there is nothing here to retry it. Recording the answer is what lets the
        // later probe tell "already bound, just ask about permission" apart from "never bound, bind
        // now" instead of asking an unbound client whether it has permission and always hearing no.
        try {
            DhizukuHelper.markClientInitialised(Dhizuku.init(this))
        } catch (e: Exception) {
            Logger.e("ThorApp", "Dhizuku init failed", e)
            DhizukuHelper.markClientInitialised(false)
        }

        readyShareRetentionStartup.start(appScope)
        wandaInstallReceiver = AutoReinstallReceiver.registerWandaListener(this)
        autoFreezeManager.startObserving()

        // After the Dhizuku init above, not before: that call is what lets the Dhizuku rung of the
        // privilege probe answer truthfully on a first run, and this observer acts on the probe's
        // result. Nothing here blocks — it launches a collector and returns.
        selfPermissionGranter.startObserving()

        appScope.launch {
            runCatching {
                val prefs = preferenceRepository.userPreferences.first()
                // Reconcile BEFORE publishing shortcuts, not after: on the one start where the two
                // stores disagree — a cloud restore, where the DataStore preference travels and
                // AppLocale's mirror does not — this is what makes the labels below resolve in the
                // restored language instead of the device's.
                val reconciled = withContext(Dispatchers.Main) {
                    localeManager.reconcileOnStartup(prefs.language)
                }
                if (reconciled != prefs.language) {
                    // Only when the platform's per-app locale won (API 33+). Writing it back is what
                    // stops the Settings row saying "System default" over a screen the system
                    // language picker put in French.
                    //
                    // Logged rather than surfaced, unlike the two ViewModel callers: nobody asked
                    // for this write. It reconciles two stores behind the user's back during
                    // startup, so there is no action of theirs to report on and no screen to report
                    // it to. The cost of it failing is the mismatched Settings row above, which the
                    // next start attempts to fix again.
                    if (!preferenceRepository.setLanguage(reconciled)) {
                        Logger.w(
                            "ThorApp",
                            "Locale reconciled to $reconciled but the preference write was dropped"
                        )
                    }
                }
                val shortcutPrefs = preferenceRepository.userPreferences.first()
                freezerShortcutManager.syncShortcuts(!shortcutPrefs.settingsLost && !shortcutPrefs.disableShortcuts)
            }.onFailure { throwable ->
                // runCatching also catches CancellationException; rethrow it so appScope.cancel()
                // (onTerminate) isn't logged as a failure and cooperative cancellation is preserved.
                if (throwable is CancellationException) throw throwable
                Logger.e("ThorApp", "Startup preference sync failed", throwable)
            }

            // §10. After the locale block, not before: nothing here is on the path to first frame,
            // and it touches the filesystem. Deliberately not awaited and deliberately not fatal — a
            // launch that cannot delete a stale temp file is still a launch. The interruption warning
            // the report may carry is the restore screen's to show; Application has no UI, so the
            // report here is a log line and the breadcrumb is left standing for Task 17 to clear.
            try {
                runCatching {
                    withContext(ioDispatcher) {
                        try {
                            archiveOrphanSweeper.sweep()
                        } finally {
                            // No share runner can stage until this same launch barrier is released.
                            sharePrepareCleanup.sweepAfterProcessStart()
                        }
                    }
                }
                    .onFailure { throwable ->
                        // Same rethrow as above: runCatching swallows CancellationException, and
                        // appScope.cancel() in onTerminate must not be logged as a sweep failure.
                        if (throwable is CancellationException) throw throwable
                        Logger.e("ThorApp", "archive orphan sweep failed", throwable)
                    }
            } finally {
                // AppExportWorker blocks on this before it stages anything, because the sweep above
                // deletes `externalCacheDir/obb_out` wholesale and a worker WorkManager re-ran at
                // process start is writing into that very tree. See LaunchSweepBarrier.
                //
                // In a `finally`, so the release survives a sweep that threw and a scope that was
                // cancelled: neither is a reason to leave an export pinned on "Preparing" until the
                // barrier's own timeout, and a sweep that failed has still stopped deleting.
                launchSweepBarrier.markSwept()
            }
        }

        // Below API 33 nothing else notices a language change: the platform has no per-app locale to
        // broadcast, so no configuration change is dispatched and onConfigurationChanged above never
        // fires for it. AppLocale.appliedTag is the only signal. Inert on 33+, where that flow is
        // never written and the configuration path covers the same ground.
        appScope.launch {
            AppLocale.appliedTag.drop(1).collect { republishLocalisedLabels() }
        }
    }

    override fun onTerminate() {
        // Tear down the app-lifetime billing client + coroutine scope so the Play billing
        // service binding and scope don't outlive the process. onTerminate is only guaranteed
        // on emulators, but it is the correct application-lifetime teardown hook.
        // Only close if the singleton was already created this run; touching the delegate
        // otherwise would initialize billing at shutdown.
        if (billingProcessorLazy.isInitialized()) {
            billingProcessor.close()
        }
        wandaInstallReceiver?.let(::unregisterReceiver)
        appScope.cancel()
        super.onTerminate()
    }
}
