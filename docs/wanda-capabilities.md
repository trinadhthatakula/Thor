# Wanda app actions

Wanda uses WADB to connect Thor to wireless debugging on the same Android device. It requires Android 12 or later. Pair from **Settings → Vision work mode → WADB → Pair in Thor**, and enter Android’s pairing code. Thor closes the pairing notifications, connects automatically and verifies shell UID 2000 before enabling Wanda. If discovery fails, tap **Connect** to retry or enter the connection port. **Auto-connect on app start** is opt-in and reconnects a paired device when wireless debugging is on. With auto-connect enabled, Wanda can connect alongside another provider. Check **Connect only when no other privilege is available** to use it only as a fallback. Select Wanda in the work-mode sheet to use it when another provider is also available. The same setup page is accessible from **Home → Privilege Check → Vision work mode**. The VADB tab previews the Vision companion.

| Action | How it works with Wanda |
| --- | --- |
| Install from file | Install a single APK or a split APK set for the current Android user. The portable installer offers Wanda while its shell is connected. For archives with OBB game data, Thor checks access to the game data folder before installing and reports the placement result. |
| Home → Reinstall All | When the Home card is enabled and Thor finds eligible user apps, it opens the existing Fix Store picker. Confirm the apps to reinstall. Thor stages the installed base APK and every split in one install session, then checks the current-user installation and Google Play installer attribution. |
| Freeze and unfreeze | Disable an eligible app for the selected Android user while keeping its APK and data. Wanda records whether the app was explicitly enabled or used its manifest default, then restores that setting on unfreeze. Android and device administrators can restrict changes to particular packages. |
| Suspend and unsuspend | Thor records a per-package, per-user marker. It checks both the recorded owner and the live launcher marker before lifting a shell suspension. Another shell tool’s pause stays in place. |
| Watchlists, profiles and shortcuts | Freeze and restore individually or in bulk from the Freezer. The Freezer tile and launcher shortcuts act on the watchlist or profile. Screen-off auto-freeze uses the selected Freezer mode when enabled, the device is locked, and the process has a connected provider. |
| Secondary users and work profiles | An administrator can select an eligible secondary user or an active, permitted work profile. Thor checks the user ID and serial before acting and stores scoped membership and disable state by serial. |
| App info → General → Check with Wanda | Check whether a package is installed for Thor’s current Android user. |

Home also offers **Clear All Cache**. Enable Usage Access so Thor can calculate the free-space target and measure the result. Android chooses which caches to reclaim. Clearing one app’s cache still requires Root.

With **Reconnect after restart** enabled, Thor waits for Wi-Fi and makes up to four attempts to discover and connect to the paired device. Android schedules retries with exponential backoff. Missing local network permission or a missing pairing key prompts attention immediately. Manual Connect still makes one attempt.

## Shizuku parity audit

The stock and Tely Magisk Android 17 emulators both returned UID 2000 through Thor’s paired WADB session. The rows below distinguish a working shell operation from a working Thor screen or background job. Root-started Shizuku can also run at UID 0.

| Feature | Evidence through WADB | Available in Thor with Wanda |
| --- | --- | --- |
| Install APKs and splits, manual Fix Store, freeze, restore and suspension | The production installer, reinstall queue and Freezer passed the earlier device checks below. | Yes. The unselected Freezer toolbar uses the displayed type by default. **Settings → Freezer → Include both app types in bulk actions** widens it to both types in the watchlist. Search and explicit selections still narrow the targets. |
| Force-stop | Launched a fixture, observed its PID, stopped it, then verified the PID was gone and Package Manager reported the stopped flag. | Available in the app actions and multi-select toolbar. Thor checks Android’s stopped flag. |
| Clear app data and uninstall for the current user | Clearing removed a private marker while keeping the APK. Per-user uninstall removed the fixture from user 0. | Both actions use the selected Wanda shell and name Thor’s Android user. |
| Restrict background activity, App Ops, usage access | Read back both directions of the background restriction. Changed a package-scoped op, a UID-scoped op and the usage-access op on a disposable package. | Background restriction, App Ops and the usage-access grant use the Wanda shell. The editor keeps its shared-UID confirmation and verifies the requested scope. |
| Runtime permissions | Granted and revoked the fixture’s declared camera permission and checked both results through Android’s PackageManager. | The permission manager and Thor’s self-grant path use Wanda, with Package Manager readback. Fixed, protected and OEM permissions need their own checks. |
| OEM package visibility | On REDMI, a separate read-only host ADB check found the vendor permission. The two named app-op aliases were unknown, while numeric op 10022 returned an existing allow state. | A WADB grant/revoke and resulting package visibility on this ROM are unverified. |
| Settings Editor | Read all three tables and Android properties with Thor’s packaged bridge. A short write, stale-write conflict and deletion passed. Direct shell writes to System, Secure and Global were independently read back and restored. | Sett Edit runs its packaged bridge through Wanda. Requests and full-table replies use temporary URI grants, so they can exceed WADB’s 4,000-byte command and 1 MiB capture limits. The editor retains its consent, compare-before-write and history checks. |
| OBBs, shared app data, privileged file reads | Read back the exact bytes after Thor’s OBB placement command. Archived and restored a shared-data marker and copied it into Thor’s private cache through the existing read-staging helper. The private directory probe was denied. | The portable installer and archive restore can install with Wanda. The archive capability probe checks shared and private access separately. Shared-file reads and OBB placement use the chosen shell. An encrypted shared-data backup and restore round-tripped a fixture file on the stock emulator. Cold background jobs and discovery of files belonging to other apps in Downloads remain unverified. |
| Clear all caches | On a disposable copy of the stock emulator, volume trim removed a **64 MiB** cache file and retained the fixture’s ordinary data marker. Android selects the victims. | Home shows Clear All Cache for Wanda. It uses the same measured target and before/after accounting as Shizuku. |
| Clear one app’s cache | The per-app command timed out on both emulators. The marker remained, and Package Manager logged that UID 2000 lacks `INTERNAL_DELETE_CACHE_FILES`. | Thor currently requires Root. |
| Change Play attribution after install | Both emulators refused direct `pm set-installer` because the caller and Play Store had different certificates. The existing Fix Store install session sets Play as installer and preserves splits. | Manual Fix Store works. See the automatic-attribution device check below. |
| Protected system apps and removal fallback | The stock emulator rejected `pm uninstall -k --user` for a system package in a disposable secondary user, explicitly requiring root. | Wanda uses disable-user and can try install-existing on restore. The optional Shizuku removal fallback is provider- and ROM-specific. |
| Component changes, private activity launch, stop service, reboot | The shell was refused a component-state change and a non-exported activity launch. An exported activity launched. Thor gates its general stop-service action on UID 0 and its reboot action on Root. | Keep the existing privilege requirements for these controls. Reconnecting Wanda after a reboot is a separate, verified operation. |
| Extensions, launcher integration and background automation | Source inspection shows that trusted Freezer IPC delegates to existing Freeze/Unfreeze handlers. Generic extension commands use the general system shell gateway. | The extension manager opens with Wanda alone. Commands still depend on the permissions of the shell UID. Trusted external IPC, arbitrary extension commands, cold background execution and screen-off auto-freeze with a secure lock need their own end-to-end checks. Prior queue, profile, tile and shortcut coverage is described below. |

The new mutation probes used disposable apps on emulators. The REDMI’s existing app and permission state was preserved. Android 12–16, OEM policy differences, and individual extension workflows remain open.

## Device verification

- With WADB 1.0.2 from Maven Central, the stock Android 17 emulator verified shell UID 2000, installed the split archive fixture and read back its OBB data. After a reboot with Wireless debugging initially off, the second scheduled attempt discovered the new port and verified the shell. App-start auto-connect was off.
- On a disposable copy of the stock Android 17 emulator, **Home → Clear All Cache → Proceed** reported **82 MB** freed. The fixture’s 64 MiB cache file disappeared and its ordinary data marker survived. The Home tile and the updated Supported features card appeared on both stock and Magisk after connecting Wanda.
- On both emulators, the selected Wanda repository returned UID 2000, force-stopped the fixture, granted and revoked Camera, toggled background restriction, wrote and reset package and UID App Ops, cleared fixture data and uninstalled it for the current user. The per-app cache action was refused even with Root available on Magisk.
- On both emulators, Thor’s archive installer reinstalled a split XAPK and placed its declared OBB. A privileged read through Thor recovered the exact OBB bytes. Shared-storage probing succeeded and private-data probing was denied. Sett Edit read System, Secure, Global and Android properties, and its file transport round-tripped 1.2 MB intact. On the disposable stock emulator, a 6,400-character Secure setting was written, read back, protected against a stale overwrite and removed through Undo. Thor also published an encrypted backup of a fixture’s shared app data, authenticated the published archive and restored the original file over a changed copy.

- On both the stock and Tely Magisk Android 17 emulators, with Wanda connected and selected, **Settings → Installing & sharing → Auto Reinstall Apps** corrected a user app update and a fresh split install while Thor was in the background. Android reported Google Play as the installer of record for both. The update retained its existing private data marker and the split app retained both APKs. Thor logged one verified replacement per package and neither update timestamp changed again during observation. The switch was restored to off and the fixtures removed. This path runs only while Thor has a live Wanda connection.
- The stock and Magisk emulator toolbar tests exercised the default scope, the opt-in scope across both types, search, the combined list, and explicit selection. On stock Android, the Freezer switch persisted across a process restart, and Fonts was accessible under Appearance.

- On the stock Android 17 emulator, submitting a fresh pairing code from the notification connected the shell and removed both pairing notifications. The startup checkbox allowed reconnection when no other privilege was available. On the Tely Magisk emulator with Root available, checking it skipped the connection and clearing it connected Wanda.
- Thor’s portable installer installed a single APK and a two-APK split bundle through Wanda on the Tely Magisk emulator. On that emulator the production Freezer queue also froze a fixture with Root using Android’s disabled-user state and unfroze it with Wanda.

- On a stock Android 17 emulator, the Tely Magisk emulator and a REDMI Turbo 4 Pro, the production task queue disabled a disposable app, restored its manifest default, suspended it and lifted Thor’s suspension. Thor preserved a foreign shell suspension on all three. Reinstall retained the base and language split and recorded `com.android.vending` as installer.
- On the Tely Magisk emulator, selecting only the fixture in **Home → Reinstall All** completed one task and Android confirmed the installer. Wanda was selected while Root was available.
- On the stock emulator, freezing, restoring, suspending and unsuspending the fixture worked in both a secondary user and an active managed work profile. The primary user’s copy stayed enabled and unsuspended. Enabling quiet mode removed the work profile from the eligible user list.
- The stock emulator also exercised the profile shortcut, both watchlist tile directions and the bulk launcher shortcut through their production handlers. A Compose test covers the Wanda multi-select toolbar, including force-stop and the Root-only per-app cache gate.
- Reboot recovery on the stock emulator discovered the changed port with wireless debugging enabled. When debugging was turned off, Thor retained pairing and posted a recovery notification. Re-enabling debugging and entering the new connection port restored access.
- With the local WADB candidate on stock Android 17, enabling Wireless debugging after the first boot attempt timed out let the next scheduled attempt find the new port and verify the shell. App-start auto-connect was off. Turning off **Reconnect after restart** cancelled a pending retry. With debugging off throughout, Thor posted the recovery notification after four attempts, including a process restart between attempts. The test advanced the last three scheduled jobs. Revoking local network permission produced the app-settings notification on the first attempt.

Device coverage for Android 12–16 and screen-off auto-freeze with a secure lock is still open.

### Repeat the fixture test

Pair the FOSS debug installation, install its Android test APK, and set `device` to the test device’s ADB serial. The fixture builder creates a disposable, locally signed base APK and language split in a temporary directory. Pass the installed SDK paths for your workstation.

```sh
fixture_dir=$(app/src/androidTest/fixtures/wanda/build.sh "$ANDROID_HOME/build-tools/37.0.0" "$ANDROID_HOME/platforms/android-37.0/android.jar")
adb -s "$device" install-multiple --user 0 "$fixture_dir/base.apk" "$fixture_dir/config.en.apk"
adb -s "$device" shell am instrument -w -e wandaFixture true \
  -e class com.valhalla.thor.data.wanda.WandaFreezerIntegrationTest#currentUserFreezerAndHomeReinstall \
  com.valhalla.thor.debug.test/com.valhalla.thor.ThorTestRunner
adb -s "$device" uninstall com.valhalla.wandafixture
```

With the same fixture installed, run `WandaActionsIntegrationTest#selectedWandaInstallsSplitArchiveAndGameData` to exercise the archive installer, OBB placement and readback. Run `#selectedWandaPackageActions` last because it uninstalls the fixture. The read-only Settings Editor test `#selectedWandaSettingsBridge` takes `-e pairedWanda true` and needs no fixture.

To exercise the mixed installer review, start with both fixture packages uninstalled. Copy the four APKs into Thor’s debug cache and run the selection tests on the paired device.

```sh
adb -s "$device" shell run-as com.valhalla.thor.debug mkdir -p cache/installer-fixtures
for apk in base.apk config.en.apk test.apk other-signer.apk; do
    adb -s "$device" shell -T "run-as com.valhalla.thor.debug sh -c 'cat > cache/installer-fixtures/$apk'" < "$fixture_dir/$apk"
done
adb -s "$device" shell am instrument -w -e installerFixtures true \
    -e class com.valhalla.thor.data.wanda.InstallerSelectionTest \
    com.valhalla.thor.debug.test/com.valhalla.thor.ThorTestRunner
adb -s "$device" uninstall com.valhalla.wandafixture
adb -s "$device" uninstall com.valhalla.wandafixture.testonly
```


For profile installs, pass `-e installerUser <id>` with the ID of a disposable secondary user and run `InstallerSelectionTest#installsForSelectedProfileAndReportsRecordedSource`. Start with the test-only fixture uninstalled. The test selects an installer available in that profile and checks Android’s recorded package name after installation. On the stock Android 17 emulator, Android recorded Google Play (`com.android.vending`) for the test APK in the secondary user.
