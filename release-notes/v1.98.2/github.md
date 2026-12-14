# Thor v1.98.2

## ✨ Highlights

- **Use Thor with Wireless debugging.** On Android 12 or later, open **Settings → Vision work mode → WADB → Pair in Thor** and enter the system pairing code in Thor’s notification. Once connected, select Wanda to install APKs, freeze or suspend apps, and use Reinstall All.
- **Freeze apps in the right profile.** The Freezer can target an eligible secondary user or active work profile. Toolbar actions follow the visible list by default. A Freezer setting lets you include both user and system apps.
- **Choose which store Android records.** Under **Settings → Installing & sharing → Preferred installer**, choose a store installed on your device. The installer’s gear can override that choice once. After installation, the receipt names the store Android actually recorded.

## What's Changed

### 🪄 Wanda pairing and recovery

- Pairing connects automatically and dismisses the pairing notifications. Startup auto-connect can run alongside other privilege modes or only when none is available. Home’s **Clear All Cache** works with Wanda when Usage Access is granted. [PR #656](https://github.com/trinadhthatakula/Thor/pull/656)
- **Reconnect after restart** gives Wireless debugging time to come back. Thor makes up to four connection attempts over Wi-Fi, then offers manual recovery. A missing pairing key or local network permission prompts attention sooner. [PR #658](https://github.com/trinadhthatakula/Thor/pull/658)

### ❄️ Freezer and appearance

- Frozen state and watchlists are scoped to the selected Android user. The Freezer checks the profile again before acting, including when work is queued. Root now uses Android’s per-user disable operation so Wanda can restore an app frozen this way. [PR #639](https://github.com/trinadhthatakula/Thor/pull/639) · [PR #656](https://github.com/trinadhthatakula/Thor/pull/656)
- App fingerprints have their own display setting and row. Find Fonts under **Appearance**. [PR #656](https://github.com/trinadhthatakula/Thor/pull/656)

### 📦 Installer and App Distribution

- Open or share several APKs together. Thor groups matching splits, flags invalid groups individually, and retries failed rows. Only apps marked test-only show the test-install control. Batch installs honor the saved policies for older Android apps and downgrades. [PR #658](https://github.com/trinadhthatakula/Thor/pull/658)
- The gear in single-app review offers an eligible profile, install reason, and installer attribution when using Root, Shizuku, or Wanda. The store picker includes enabled marketplaces such as Galaxy Store on Samsung devices. If a chosen store is unavailable or Android rejects it when creating the install session, Thor records itself as the installer. Archives with external game data install in the current profile. [PR #658](https://github.com/trinadhthatakula/Thor/pull/658)
- In Home’s **App Distribution**, open **Others** to see individual sources and tap one to view its apps within the selected user or system app list. [PR #658](https://github.com/trinadhthatakula/Thor/pull/658)

## 🔧 Build, website, and testing

- Thor uses WADB 1.0.2 from Maven Central. Installer tests cover split grouping, per-app retry policies, recorded sources, unavailable stores, and Galaxy Store discovery. [PR #658](https://github.com/trinadhthatakula/Thor/pull/658)
- The Play listing has refreshed screenshots, and the website has new guides for Freezer, access modes, and backups. [PR #643](https://github.com/trinadhthatakula/Thor/pull/643)
- Updated the Gradle wrapper, Dhizuku API, dependency catalog, GitHub Actions, and website dependencies. Repository automation now handles owner PR approval. [PR #640](https://github.com/trinadhthatakula/Thor/pull/640) · [PR #645](https://github.com/trinadhthatakula/Thor/pull/645) · [PR #646](https://github.com/trinadhthatakula/Thor/pull/646) · [PR #651](https://github.com/trinadhthatakula/Thor/pull/651)

## 🛠 Commits Log

Since `v1.98.1-dev-180`, in chronological order.

- `7d024f13` Automate owner PR approval (#640)
- `0ca71715` Support Freezer across Android users and work profiles (#639)
- `758b94fb` Refresh the Play listing and add Freezer, access, and backup guides (#643)
- `6bdc90c9` Update GitHub Actions (#642)
- `27d9828a` Update website dependencies (#641)
- `1c82d952` Update the Dhizuku API (#645)
- `d6d575bc` Update Gradle to 9.9.3 (#646)
- `91ef5861` Update website dependencies (#649)
- `126f1778` Update GitHub Actions (#648)
- `5e9c3133` Update the dependency catalog and pin Kotlin 2.4.21 (#651)
- `dba18d44` Update GitHub Actions (#655)
- `c3c4c6a5` Add Wanda wireless debugging (#656)
- `7bd10e30` Retry Wanda boot recovery when Wireless debugging starts late
- `be9e52bb` Use published WADB 1.0.2
- `42fb181e` Review multi-APK and profile installs and explore install sources
- `dbff1dd3` Correct batch install policy, expansion detection, and Wanda recovery
- `50888b15` Let users choose the installer recorded by Android
