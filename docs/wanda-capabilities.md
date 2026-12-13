# Wanda app actions

Wanda uses WADB to connect Thor to wireless debugging on the same Android device. It requires Android 12 or later. Pair from **Home → Privilege Check → Pair in Thor**, enter Android’s pairing code, then tap **Connect**. Thor verifies shell UID 2000 before enabling Wanda. Select Wanda in the work-mode sheet to use it when another provider is also available.

| Action | How it works with Wanda |
| --- | --- |
| Home → Reinstall All | When the Home card is enabled and Thor finds eligible user apps, it opens the existing Fix Store picker. Confirm the apps to reinstall. Thor stages the installed base APK and every split in one install session, then checks the current-user installation and Google Play installer attribution. |
| Freeze and unfreeze | Disable an eligible app for the selected Android user while keeping its APK and data. Wanda records whether the app was explicitly enabled or used its manifest default, then restores that setting on unfreeze. Android and device administrators can restrict changes to particular packages. |
| Suspend and unsuspend | Thor records a per-package, per-user marker. It checks both the recorded owner and the live launcher marker before lifting a shell suspension. Another shell tool’s pause stays in place. |
| Watchlists, profiles and shortcuts | Freeze and restore individually or in bulk from the Freezer. The Freezer tile and launcher shortcuts act on the watchlist or profile. Screen-off auto-freeze uses the selected Freezer mode when enabled, the device is locked, and the process has a connected provider. |
| Secondary users and work profiles | An administrator can select an eligible secondary user or an active, permitted work profile. Thor checks the user ID and serial before acting and stores scoped membership and disable state by serial. |
| App info → General → Check with Wanda | Check whether a package is installed for Thor’s current Android user. |

Wanda covers these package actions. Force-stop, general APK installation, cache clearing and private app data operations keep their existing provider requirements.

## Device verification

- On a stock Android 17 emulator, the Tely Magisk emulator and a REDMI Turbo 4 Pro, the production task queue disabled a disposable app, restored its manifest default, suspended it and lifted Thor’s suspension. Thor preserved a foreign shell suspension on all three. Reinstall retained the base and language split and recorded `com.android.vending` as installer.
- On the Tely Magisk emulator, selecting only the fixture in **Home → Reinstall All** completed one task and Android confirmed the installer. Wanda was selected while Root was available.
- On the stock emulator, freezing, restoring, suspending and unsuspending the fixture worked in both a secondary user and an active managed work profile. The primary user’s copy stayed enabled and unsuspended. Enabling quiet mode removed the work profile from the eligible user list.
- The stock emulator also exercised the profile shortcut, both watchlist tile directions and the bulk launcher shortcut through their production handlers. A Compose test checked which toolbar actions appear with Wanda alone.
- Reboot recovery on the stock emulator discovered the changed port with wireless debugging enabled. When debugging was turned off, Thor retained pairing and posted a recovery notification. Re-enabling debugging and entering the new connection port restored access.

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
