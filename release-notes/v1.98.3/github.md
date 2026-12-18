# Thor v1.98.3

## ✨ Highlights

- **Preferred installer selection and protection.** Choose a default installer package under **Settings → Installing & sharing → Preferred installer** for Root, Shizuku, and Wanda installs, override it per install in Advanced Install Options, and keep the chosen installer intact for installs Thor records in the current process when **Auto Reinstall Apps** is enabled.
- **Resilient external activity launches.** Missing or restricted activities when opening apps, app settings, the share chooser, uninstall prompts, or Home community links now display localized feedback without interrupting subsequent launches.
- **Platform, Material 3, and Odin 1.2.0 upgrades.** Updated Android dependencies (Material 3 `TextFieldState` inputs/sheets, Play Billing 9.2.1), adopted Odin `1.2.0` with explicit application-context initialization, and reduced duplicate APK label loading during overlapping scans.

## What's Changed

### 📦 Installer attribution and protection

- Added saved preferred installer selection in Settings (scoped to Root, Shizuku, and Wanda, excluding Dhizuku), marketplace discovery including OEM stores, Thor attribution fallback when a chosen store is unavailable or rejected, readback receipts using resolved install options, and in-process protection against `AutoReinstallReceiver` overwriting installers Thor recorded for those installs—including when shell confirmation times out after Android commits. [PR #667](https://github.com/trinadhthatakula/Thor/pull/667)
- Updated **Auto Reinstall Apps** (`AutoReinstallRow`, `AutoReinstallReceiver`, `WandaAutoReinstall`, and `PreferenceRepository.getInstallerArg`) with its own expandable target-installer picker (defaulting to Google Play Store, separate from manual APK install preference) while **Reinstall All** / **Fix Store** always uses Google Play Store and remains protected against in-process background overwrites.

### 💬 Activity launch resilience and app-list scanning

- Centralized external `startActivity` handling in `startExternalActivity` across `MainScreen` and Home’s community links (`Play Store`, `GitHub`, `Telegram`) so `ActivityNotFoundException` and `SecurityException` show localized toast feedback and allow subsequent launches to succeed. [PR #666](https://github.com/trinadhthatakula/Thor/pull/666)
- Serialized and shared APK label lookups across overlapping `getAllApps()` scans via `ScanLabels` while preserving per-package fallback to package name on label errors without swallowing coroutine cancellation. [PR #666](https://github.com/trinadhthatakula/Thor/pull/666)

## 🔧 Dependencies, CI, and Testing

- Upgraded `com.trinadhthatakula:odin` from `1.1.0` to `1.2.0` and wired `Shell.Builder.setContext(this)` in `ThorShellConfig.init(this)` from `ThorApplication.onCreate()`, with regression coverage in `ThorShellConfigTest`.
- Upgraded Android dependencies (including Material 3 `TextFieldState` migration across sheets and dialogs, and Play Billing 9.2.1 purchase items) and Gradle wrapper. [PR #661](https://github.com/trinadhthatakula/Thor/pull/661)
- Skipped Android CI and Java/Kotlin CodeQL for web-only PRs and updated website dependencies (`Astro` / `css-what`). [PR #663](https://github.com/trinadhthatakula/Thor/pull/663) · [PR #664](https://github.com/trinadhthatakula/Thor/pull/664)

## 🛠 Commits Log

Since `v1.98.2-dev-192`, in chronological order (plus the Odin 1.2.0 and release-prep changes in this PR).

- `977d9882` Upgrade Android dependencies and migrate Material 3 and Play Billing APIs (#661)
- `5a4fa1a7` Skip Android CI and Java/Kotlin CodeQL for web-only PRs (#663)
- `fdca3f19` Upgrade web dependencies and patch css-what (#664)
- `4710417c` Handle unavailable activities and community links, and reduce duplicate APK label loads (#666)
- `a175c9a9` Let users choose the installer recorded by Android (#667)
