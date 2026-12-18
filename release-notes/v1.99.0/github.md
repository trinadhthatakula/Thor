# Thor v1.99.0 Release Notes

Version **1.99.0 (1990)** is a cumulative stable release uniting everything shipped after
**v1.98.0 (1980)** through dev commit `51c8ffbb`. It consolidates the **v1.98.1**, **v1.98.2**,
and **v1.98.3** development releases together with all 13 audit and review improvements from
[PR #670](https://github.com/trinadhthatakula/Thor/pull/670).

Source comparison:
[`v1.98.0...51c8ffbb`](https://github.com/trinadhthatakula/Thor/compare/v1.98.0...51c8ffbbae1e9a085a46d3f19178889a1a18463a).
The `v1.98.0` production merge commit is not in `dev`'s history, though its tree is identical to
`c7cf4e35` (`chore(release): prepare 1.98.0`). The latest published development build is **v1.98.3**.

## ✨ Highlights

- 🪄 **Wanda wireless debugging:** Pair directly inside Thor on Android 12+ with automatic
  reconnection (including after reboot), installs, freezes, suspensions, Reinstall All, and
  **Clear All Cache**.
- ❄️ **Freezer shortcuts, icons & multi-user support:** Pin Freezer profiles with eight selectable
  icons to your home screen, and target secondary Android users or active work profiles with
  consistent suspension safety tiers.
- 📦 **Preferred installer, multi-APK installs & Auto Reinstall protection:** Pick which store
  Android records (with per-install overrides and OEM store discovery), review grouped multi-APK
  splits, distinguish exact reinstalls from updates, and protect Thor-recorded installers from
  background overwrites.
- 🔍 **APK fingerprints & readable exports:** Inspect base APK SHA-256 checksums across App Info,
  installer comparisons, Backup Hub previews, and CSV exports, and get readable filenames for
  exported APKs and bundles.
- 🛡️ **Installer-only restores & safer recovery:** Restore installer-only `.thorbak` archives
  without touching private app data, protect existing interrupted-restore notices, pre-check app
  launchability with restriction recovery, and keep search and large-text layouts reliable.
- 💬 **Resilient launches & platform upgrades:** Show clear feedback when Android cannot open an
  app, settings screen, share menu, uninstall prompt, or community link; adopt Material 3
  `TextFieldState`, Play Billing 9.2.1, WADB 1.0.2, and Odin 1.2.0.

## What's Changed

### 🪄 Wanda wireless debugging and recovery

[PR #656](https://github.com/trinadhthatakula/Thor/pull/656) and
[PR #658](https://github.com/trinadhthatakula/Thor/pull/658) (`c3c4c6a5`, `d55162ee`):

- Open **Settings → Vision work mode → WADB → Pair in Thor** on Android 12+ and enter the system
  pairing code in Thor's notification. Pairing connects automatically and dismisses pairing
  notifications.
- Choose startup auto-connect alongside other privilege modes or only when none is available.
  Home's **Clear All Cache** supports Wanda when Usage Access is granted.
- **Reconnect after restart** retries Wireless debugging up to four times over Wi-Fi before
  offering manual recovery; missing pairing keys or local network permission prompt sooner.

### ❄️ Freezer shortcuts, profiles, multi-user and safety

[PR #634](https://github.com/trinadhthatakula/Thor/pull/634),
[PR #635](https://github.com/trinadhthatakula/Thor/pull/635),
[PR #639](https://github.com/trinadhthatakula/Thor/pull/639),
[PR #656](https://github.com/trinadhthatakula/Thor/pull/656), and
[PR #670](https://github.com/trinadhthatakula/Thor/pull/670)
(`845a062a`, `235b9f14`, `0ca71715`, `c3c4c6a5`, `51c8ffbb`):

- Pin Freezer profiles via **Add to Home screen** and pick from eight icons (Freezer, Games,
  Office, Entertainment, Kids, Social, Communication, Music); icon updates refresh existing
  shortcuts in place.
- Scope frozen state, watchlists, and queued checks to eligible secondary users or active work
  profiles. Root uses Android's per-user disable operation so Wanda can restore frozen apps.
- Apply `FreezeTier` safety checks (`BLOCKED`/`EXPERT`/`NORMAL`) consistently across single and
  bulk **Suspend** while keeping **UnSuspend** ungated.
- Show distinct package names across Freezer add/main sheets and bulk Freeze/multi-app confirmation
  dialogs when labels match, and surface clearer grid-tile wrapping for long app names.
- Pre-check launchability (including info-only and hidden/uninstalled launch activities) before
  unfreezing or unsuspending, and offer recovery to restore previous restrictions using a fresh,
  policy-checked app target if launching fails.
- Refactor Freezer display state derivation (`deriveFreezerDisplayState`, `FreezerSheetOverlay`)
  and ensure automatic import dialogs never interrupt active overlays or discard drafts.

### 📦 Installer attribution, batch installs and Auto Reinstall

[PR #658](https://github.com/trinadhthatakula/Thor/pull/658),
[PR #667](https://github.com/trinadhthatakula/Thor/pull/667), and
[PR #670](https://github.com/trinadhthatakula/Thor/pull/670)
(`d55162ee`, `a175c9a9`, `51c8ffbb`):

- Configure a saved default installer under **Settings → Installing & sharing → Preferred
  installer** (for Root, Shizuku, and Wanda) with OEM marketplace discovery (such as Galaxy Store),
  single-install overrides in Advanced Install Options, fallback to Thor if a store is unavailable
  or rejected, and receipts showing the store Android actually recorded.
- Give **Auto Reinstall Apps** its own expandable target-installer picker (defaulting to Google
  Play Store), while **Reinstall All** / **Fix Store** always targets Play Store. In-process
  protection prevents background overwrites of installers Thor recorded during the session.
- Open or share multiple APKs together: group matching splits, flag invalid groups individually,
  retry failed rows, gate test-only controls to test-only APKs, and honor saved downgrade and
  older-SDK policies.
- Compare full install-set SHA-256 digests and version codes to distinguish exact **Reinstall**
  from updates, and separate **Installed via** mode from **Recorded installer**.
- Explore individual install sources under Home's **App Distribution → Others**.

### 🔍 APK fingerprints, exports and backup/restore reliability

[PR #627](https://github.com/trinadhthatakula/Thor/pull/627),
[PR #631](https://github.com/trinadhthatakula/Thor/pull/631),
[PR #633](https://github.com/trinadhthatakula/Thor/pull/633), and
[PR #670](https://github.com/trinadhthatakula/Thor/pull/670)
(`46158b46`, `1f31c83e`, `9c63b3fc`, `51c8ffbb`):

- Show the first 8 characters of the base APK SHA-256 below versions in App Info, installer
  comparisons, and Backup Hub previews (tap underlined versions in previews to copy the full
  digest), add a dedicated display toggle in Settings, and export `base_apk_sha256` in CSVs.
- Use readable app-name + version filenames for queued APK, APKS, and XAPK exports, recovering
  completed files cleanly on retry.
- Support authenticated installer-only `.thorbak` restores without touching private app data:
  label installer-only archives accurately in Backup Hub, bind confirmation to the verified bundle
  SHA-256 and OBB count, hide the OBB checkbox in installer-only mode while disclosing bundled OBB
  replacement, and preserve the user's OBB preference across class deselection and reselection.
- Protect earlier private-data and foreign-package interrupted-restore notices, emit a dedicated
  `ARCHIVE_RESTORE_INSTALL_UNCONFIRMED` result code for unconfirmed installs, and display
  install-only recovery wording in Settings and the restore sheet when no private data was touched.
- Propagate backup notices/warnings, retain warning-bearing backups for review, differentiate
  manual passphrase unlock messaging from saved-vault unlock, strengthen app-lock verification, and
  enforce size/storage limits during APK bundle extraction.

### 💬 Launch resilience, search and adaptive UI

[PR #656](https://github.com/trinadhthatakula/Thor/pull/656),
[PR #666](https://github.com/trinadhthatakula/Thor/pull/666), and
[PR #670](https://github.com/trinadhthatakula/Thor/pull/670)
(`c3c4c6a5`, `4710417c`, `51c8ffbb`):

- Centralize external `startActivity` calls (`startExternalActivity`) across `MainScreen` and Home
  community links so missing or restricted activities show localized feedback without breaking
  subsequent launches.
- Serialize overlapping APK label lookups during `getAllApps()` scans via `ScanLabels` with
  per-package fallback and proper cancellation handling.
- Move `ThorSearchField` to a single-owner `TextFieldState` with pending-echo handling so fast
  typing never drops characters, and trim surrounding whitespace across search filters.
- Improve readable light-mode snackbar contrast with dismiss actions, scale `AppActionRow` tile
  widths with font scale, auto-expand `AppInfoSheet` when action rows overflow, stack
  `HeroActionCards` cleanly on narrow screens or `fontScale >= 1.3f`, allow multi-line `BentoTile`
  labels, and move Fonts under **Appearance**.

## 🔧 Project: dependencies, database, CI and website

- **Room schema 13 → 14 (`PR #670`):** Forward-only `AutoMigration(from = 13, to = 14)` adding
  nullable columns for confirmed restore bundle scope.
- **Core & Android dependencies (`PR #645`, `PR #651`, `PR #658`, `PR #661`, `PR #668`):** Upgrade
  to Odin `1.2.0` (with explicit application-context initialization), WADB `1.0.2`, Dhizuku API,
  Material 3 `TextFieldState` inputs/sheets, Play Billing `9.2.1`, Kotlin `2.4.21` pin, and Gradle
  wrapper `9.9.3` (with distribution checksum pins from `PR #623` / `PR #630` / `PR #637` / `PR #646`).
- **CI & security (`PR #624`, `PR #625`, `PR #627`, `PR #640`, `PR #642`, `PR #648`, `PR #655`,
  `PR #663`):** Restore CodeQL coverage, skip Android CI and Java/Kotlin CodeQL for web-only PRs,
  automate owner PR approvals, and update GitHub Actions and Fastlane.
- **Website & Play listing (`PR #626`, `PR #641`, `PR #643`, `PR #649`, `PR #664`):** Refresh Play
  listing screenshots, add Freezer/access/backup guides, and update website dependencies (including
  `css-what`).
- **Release preparation:** Bump `versionCode` to `1990` (deriving `1.99.0`), add curated notes and
  Fastlane changelogs for all locales (`en-US`, `en-GB`, `hi-IN`), and prune `release-notes/v1.94.3`
  to retain the latest 20 release directories. Shizu manifest sync runs separately after production
  promotion per `release-notes/README.md`.

## 🛠 Commits Log

All non-merge commits after `c7cf4e35` (`chore(release): prepare 1.98.0`, tree-identical to tag
`v1.98.0`) through `51c8ffbb`, in chronological order:

- `d47adf7e` build: pin the Gradle 9.9.1 distribution checksum (#623)
- `6d74f734` chore(deps): bump the web group in /web with 6 updates (#626)
- `0b68c287` chore(deps): bump the actions group with 3 updates (#625)
- `6cbe20bd` chore(deps): bump fastlane from 2.241.2 to 2.242.0 in the fastlane group (#624)
- `46158b46` Verify app unlocks, constrain APK extraction, and restore CodeQL coverage (#627)
- `30e10c0a` chore(deps): bump the maven group with 8 updates (#630)
- `1f31c83e` Show base APK SHA-256 fingerprints alongside package versions (#631)
- `9c63b3fc` Use readable filenames for exported app packages (#633)
- `845a062a` Pin freezer profiles to the home screen (#634)
- `235b9f14` Let users choose freezer profile icons (#635)
- `b52bd6c3` chore(deps): bump the maven group across 1 directory with 4 updates (#637)
- `6f2723a1` chore(release): prepare 1.98.1 (#638)
- `7d024f13` Automate approval for Thor owner PRs (#640)
- `0ca71715` Support Freezer across Android users and work profiles (#639)
- `758b94fb` Refresh Play listing assets and add freezer, access and backup guides (#643)
- `6bdc90c9` chore(deps): bump the actions group with 2 updates (#642)
- `27d9828a` chore(deps): bump the web group in /web with 4 updates (#641)
- `1c82d952` chore(deps): bump io.github.iamr0s:Dhizuku-API (#645)
- `d6d575bc` chore(deps): bump gradle-wrapper from 9.9.2 to 9.9.3 in the maven group (#646)
- `91ef5861` chore(deps): bump the web group in /web with 3 updates (#649)
- `126f1778` chore(deps): bump the actions group with 2 updates (#648)
- `5e9c3133` chore(deps): update catalog and pin Kotlin 2.4.21 (#651)
- `dba18d44` chore(deps): bump the actions group with 2 updates (#655)
- `c3c4c6a5` Add Wanda wireless debugging as a Thor work mode (#656)
- `d55162ee` Improve Wanda recovery and add advanced APK install review (#658)
- `7cb35450` chore(release): prepare 1.98.2 (#659)
- `977d9882` Upgrade Android dependencies and migrate Material 3 and Play Billing APIs (#661)
- `5a4fa1a7` Skip Android CI and Java/Kotlin CodeQL for web-only PRs (#663)
- `fdca3f19` Upgrade web dependencies and patch css-what (#664)
- `4710417c` Handle unavailable activities and community links, and reduce duplicate APK label loads (#666)
- `a175c9a9` Let users choose the installer recorded by Android (#667)
- `832ee04e` chore(release): integrate Odin 1.2.0 and prepare Thor 1.98.3 (#668)
- `51c8ffbb` fix: resolve 1.98.3 dev audit findings (F01–F13) (#670)
