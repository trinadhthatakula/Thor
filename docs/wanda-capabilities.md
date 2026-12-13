# Wanda app actions

Wanda pairs Thor directly with Android’s wireless debugging service on Android 12 and later. Thor verifies UID 2000 before making the provider available. The first release includes a package check in **App info → General**. It reports whether the selected package is installed for Thor’s Android user.

## Proposed next actions

| Action | What worked on Android 17 | What Thor should verify before reporting success |
| --- | --- | --- |
| Freeze and unfreeze a user app | The paired shell disabled a disposable app for user 0 and enabled it again. The package appeared in the corresponding disabled and enabled lists after each change. | Read and retain the initial enabled setting so Unfreeze can restore an app that previously used its manifest default. Re-read the state for the same package and user. Start with ordinary user apps. |
| Reinstall with Google Play attribution | The paired shell replaced an installed APK using its installed path. Android’s package manager reported `com.android.vending` as the new installer. A second shell experiment retained both the base and language split of a split APK. | Include every installed split. Reuse Thor’s reinstall postcondition verifier to confirm installation for the selected user and the requested installer. A successful process exit alone is insufficient. |
| Suspend and unsuspend | The paired shell attached Thor’s launcher-extra token using `pm suspend --les`. Thor read it back through `LauncherApps` and detected a different token after another shell operation replaced it. Unsuspend cleared the fixture’s suspension. | Check ownership before modifying an existing suspension. Reuse the package/user token and suspension-owner checks. If ownership is absent, foreign or unreadable, leave the suspension alone. Read back the resulting state. |

Start with individually selected apps. If a write loses its connection before the result arrives, inspect the package using the same Android user before offering a retry. Protected packages, administrator policy, earlier Android releases and OEM implementations can produce different results. A shell connection alone cannot establish which operations an individual device will accept.

## Device evidence

- Both the stock Play Store emulator and the Tely Magisk emulator ran the fixture checks on Android 17. Both used shell UID 2000. The test fixtures were removed afterwards.
- On the REDMI Turbo 4 Pro, the **Check with Wanda** action verified the installed Calculator package for user 0. Device testing of write operations remains open on HyperOS and on Android 12–16.
- On the stock emulator, a real reboot changed the connection port and opt-in recovery found the new one. A second reboot with wireless debugging disabled produced a recovery notification and retained the pairing. Enabling debugging and entering the new connection port restored access.
