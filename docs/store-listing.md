# Store listing source and publication

The Google Play title, short description and full description live in
`fastlane/metadata/android/{en-US,en-GB,hi-IN}/`. Keep the English Shizu Store
copy in `shizu_store.json` aligned with `en-US`, and its Hindi copy aligned with
`hi-IN`, including the localized title. The main app name in the Shizu manifest
follows the en-US Play title. The website
homepage and feature page should use the same feature vocabulary and limits.

Fastlane currently has Play listing text only for `en-US`, `en-GB`, and `hi-IN`.
Shizu Store also has Arabic, Spanish, French, European Portuguese, and Chinese
descriptions and localized app names in `shizu_store.json`. These Shizu-only
translations do not automatically create Google Play locale listings. Review
every localized claim against the current app before reusing that copy on Play.

## Current upload set

The English and Hindi phone galleries each have eight 1080 × 1920 PNGs, in filename order, and a 1024 × 500 feature graphic. Use the English gallery for both English listings. Hindi captions accompany the real English interface because the app does not ship a Hindi locale. The shared icon is 512 × 512.

| Play Console field | Source in this repository |
|---|---|
| Phone and feature graphic | `fastlane/metadata/android/{en-US,hi-IN}/images/` |
| 7-inch tablet | `en-US/images/sevenInchScreenshots/` under Fastlane metadata, four 1920 × 1080 images |
| 10-inch tablet | `en-US/images/tenInchScreenshots/` under Fastlane metadata, four 2560 × 1440 images |
| Foldable screenshots | `fastlane/assets/captures/foldable/` with square inner (1728 × 1728), wide inner (2048 × 1536) and folded outer (1080 × 1728) screens |

The November 2026 Home, Freezer, UAD, work-mode, backup and Guardians phone captures come from a REDMI Turbo 4 Pro running Play-installed v1.98.1. The screens show functionality shared with public v1.98.0. The unprivileged phone grid, navigation preview, tablet and foldable captures use the released v1.98.0 Store APK in Android emulators. Use a physical phone for the next populated refresh and check the current public build before advertising newer features.

The renderer reads native images from `web/src/assets/screenshots/` and `fastlane/assets/captures/`. Run `python3 fastlane/scripts/build-listing-images.py` with Pillow, Pango’s `pango-view`, Fontconfig and the Medium and ExtraBold faces of Mukta installed. The artwork uses the app’s bundled Outfit for English and the Thor wordmark, and Mukta for Hindi. The helmet comes from the Play icon. Inspect Hindi conjuncts at full size. Tablet and foldable PNGs retain their native UI. [Capture checklist](../web/docs/screenshot-checklist.md)

Play allows 30 characters for the title. The current submission uses all 80
characters for each short description and all 4,000 for each full description,
including paragraph breaks. Use precise terms people search for, but describe
the actual capability: uninstalling a system app removes it for the current
Android user, not from the system partition; some actions require a configured
Root, Shizuku or Dhizuku mode. Screenshots must depict the behavior they name.

The release Fastlane lanes deliberately set `skip_upload_metadata`,
`skip_upload_images` and `skip_upload_screenshots` to true. **Merging a listing
change does not update Google Play.** Publish the reviewed text and images
through Play Console's store listing editor as a separate listing change after
the PR lands. A listing change does not require a new `versionCode` or a binary
upload. Use Play Console's preview and review flow to verify each locale and the
first two screenshots before submitting it. The live listing may lag approval;
measure search impressions and listing conversion in Play Console afterward
instead of treating keyword placement as a ranking guarantee.


## Publication and follow-up

In Play Console’s store settings, set the website to https://thor.trinadhthatakula.com/ and the privacy policy to https://thor.trinadhthatakula.com/privacy. Verify the public page after review.

Before submission, record the preceding 28 days of Google Play Search visitors, acquisitions and retained first-time installers by country and language. Save the submission and public-live dates. For a first-frame experiment, compare the new Home with the watchlist as the first frame, hold the remaining copy and gallery fixed, and use Play Console’s reported confidence interval before adopting a variant.

After the website publishes from master, inspect the three guide URLs in Search Console and compare branded and non-branded queries over equivalent windows. The Download page tags the Play referral with the campaign `download` and source `thor_website`. The site collects no click events. Check Play’s aggregate referral reporting before attributing installs.

The external Shizuku Apps directory previously described Thor as Android 8+ and Shizuku-only. Verify the live entry before requesting a correction. The official facts are Android 9+, browsing without setup, and privileged modes for Root, Shizuku and Dhizuku. Share the [setup guide](https://thor.trinadhthatakula.com/guides/root-shizuku-dhizuku) after it is public.
