# Thor website and store screenshots

Capture the app at its native resolution, in dark theme with AMOLED off. Leave the real clock, signal and battery visible. Clear private notifications before capture. The website draws its own frame around the raw PNG. Store captions and backgrounds are rendered separately.

## Device states and placements

| File under `web/src/assets/screenshots/` | What must be visible | Where it appears |
|---|---|---|
| `01-home-bento.png` | Physical phone, populated active, frozen and suspended counts and the Home actions. Check that your chosen app source has all three states. | Home hero, Features and first Play frame |
| `02-freezer-active-and-frozen.png` | Populated Freezer watchlist with visibly different active and frozen entries and its actions. | Home, Features, Freezer guide and Play |
| `03-system-app-guidance.png` | System apps, with the UAD Recommended filter selected. The caption describes browsing the rating. | Home, Features and Play |
| `04-app-list-system.png` | System app grid on a device without an available privileged provider. An unprivileged emulator is suitable here. | Home and Play |
| `05-settings-work-mode.png` | The Settings Active Engine selector with two providers available. This control is conditional. | Home, Features, access-mode guide and Play |
| `06-extension-manager.png` | Extension Manager with its consent notice in view. | Privacy |
| `07-backup-restore.png` | Backup & Restore Hub with both actions and the archive search. An empty library illustrates the starting state. | Backup guide and Play |
| `08-guardians.png` | Guardians with actual recent task outcomes and no personal file paths. | Backup guide and Play |

The reference Home was captured on a REDMI Turbo 4 Pro at 1280 × 2772, with 101 active, eight frozen and one suspended in the selected view. These counts describe that capture. Future captures should use the current counts on the device. Use your connected physical device for populated phone states. Use a separate clean emulator for unprivileged browsing and the stable release for tablet and foldable layouts.

## Capture and review

1. Check the installed package and version with `adb -s <serial> shell dumpsys package com.valhalla.thor`. Check the public release separately. Record differences in [the listing notes](../../docs/store-listing.md).
2. Open the intended screen. Let any loading or transition finish. Check the foreground application and the visible result before saving.
3. Save the native image with `adb -s <serial> exec-out screencap -p > capture.png`. On a foldable emulator, specify the active screen using `screencap -p -d <display-id>`. Check the folded and unfolded states separately.
4. Inspect the full image. Check the app, privacy, displayed actions and badge states. For tablets, use native landscape screenshots and inspect both panes. For a foldable, capture the square inner, wide inner and outer portrait layouts.
5. Update each image import, alt text and caption whose meaning changed. Run the listing renderer and review the first frames at carousel size. For guide social cards, run `python3 web/scripts/build-guide-previews.py`.
6. Under `web/`, run `npm test`, `REQUIRE_SCREENSHOTS=1 npm run build` and `npm run check:a11y`. The screenshot gate detects placeholders. A visual review verifies the state in each image.
