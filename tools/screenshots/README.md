# Automated Screenshots & Layout Engine

This directory contains the automated toolchain for capturing and post-processing App Store phone screenshots across multiple languages (`de-DE`, `en-US`, `fr-FR`, `it-IT`). It is intentionally kept outside `metadata/`, which contains only the store metadata itself.

---

## 1. Quick Start Guide

### Full Pipeline (Capture on Emulator + Render Layout)
Make sure an Android Emulator is running, then execute:
```bash
./bin/fastlane screenshots
```
*This command builds the app, runs the UI test across target locales on the emulator, captures raw screenshots, and automatically applies the custom design.*

### Render Only (Post-process existing or raw screenshots)
Install Pillow once (the layout engine uses Pillow + the self-hosted fonts in `docs/assets/fonts`):
```bash
python3 -m pip install pillow
```

If you only want to re-render the styled screenshots without running emulator tests:
```bash
python3 tools/screenshots/process_screenshots.py
```
Useful options:
```bash
# Render only some locales
python3 tools/screenshots/process_screenshots.py --locales de-DE fr-FR

# Write a preview somewhere else instead of overwriting metadata/<locale>/images/...
python3 tools/screenshots/process_screenshots.py --locales en-US --output-root /tmp/preview

# Read raw captures from somewhere else than tmp/screenshots
python3 tools/screenshots/process_screenshots.py --raw-root /path/to/raw-captures

# Capture or process only one locale
./bin/fastlane capture locale:de-DE
./bin/fastlane process locale:de-DE
```
*(or via Fastlane: `./bin/fastlane process`)*

Raw screenshots are picked up from
`tmp/screenshots/<locale>/images/phoneScreenshots/<num>.png` first (or the
newest `<num>_*.png` capture), then from the `en-US` fallback in the same raw
tree.

Only the final rendered store screenshots are written to
`metadata/<locale>/images/phoneScreenshots/<num>.png`. Raw captures live
outside `metadata/` under `tmp/screenshots/` (already gitignored), so Play
Store/F-Droid never see or upload them.

---

## 2. Localization via Weblate (`strings/`)

All localized copy needed by the screenshot pipeline lives in its own Android string resources, separate from the app UI strings:

```text
tools/screenshots/strings/
  values/strings.xml      # English source
  values-de/strings.xml   # German
  values-fr/strings.xml   # French
```

Add this folder to Weblate as a second **Android String Resource** component (base path `tools/screenshots`, file mask `strings/values*/strings.xml`). New screenshot languages follow the same pattern: `tools/screenshots/strings/values-<language>/strings.xml`.

Besides the store headlines, the file contains the mock copy that is not part of the app UI:

* `screenshot_title_01`–`screenshot_title_08`: the headlines above each screenshot.
* `screenshot_sample_birthday_with_age`: the label typed into the dialog in screenshot 06; placeholders `{NAME}` and `{AGE}` must be kept.
* `screenshot_account_davx_title` and `screenshot_account_counters`: the mock account row overlaid on screenshot 04; placeholders `{CONTACTS}` and `{BIRTHDAYS}` must be kept.

The Android instrumentation test reads the screenshot 06 sample label from this same resource folder (`Birthday-Calendar/build.gradle` adds it to the `androidTest` resources), and the Python layout engine reads the remaining strings for headline and overlay rendering. Both fall back to English `values/strings.xml` when a translation is missing.

### How to Highlight Words in Weblate:
Wrap any word or phrase you want highlighted with **asterisks (`*...*`)** directly in the translation string:

* **English (`values/strings.xml`):**
  ```xml
  <string name="screenshot_title_01">Brings *contacts' events* to your calendar app.</string>
  ```
* **German (`values-de/strings.xml`):**
  ```xml
  <string name="screenshot_title_01">Bringt *die Termine deiner Kontakte* in deinen Kalender.</string>
  ```

The Python layout engine reads the file matching the requested locale and falls back to English `values/strings.xml` when a translation does not exist.

---

## 3. Toolchain Architecture

* **UI Test Navigation:** [`Birthday-Calendar/src/androidTest/java/fr/heinisch/birthdayadapter/ScreenshotTest.kt`](../../Birthday-Calendar/src/androidTest/java/fr/heinisch/birthdayadapter/ScreenshotTest.kt)
  Uses the Compose test API to switch tabs and scroll to the relevant preference sections. Applies the requested test locale via per-app locales, resets the stored event-title templates to that locale's localized defaults, and forces light mode for screenshots 01–07. Before screenshot 01 it seeds one sample contact with a birthday (so the main screen shows the regular setup steps instead of the empty-state card); before screenshot 08 it removes that contact again and switches to dark mode, so the dark-mode privacy shot shows the "No birthdays found" card that explains dates are read locally from the Contacts app. Raw screenshots are captured via `Screengrab.screenshot()`. The debug manifest declares `WRITE_CONTACTS` only for this seeding.
* **Fastlane Pipeline:** [`fastlane/Fastfile`](../../fastlane/Fastfile)
  Orchestrates Gradle builds, locale switching on the device, and execution of the post-processor script. Screengrab writes raw captures to the gitignored `tmp/screenshots/<locale>/images/phoneScreenshots/` directory and clears previous raw captures before each run; only processed screenshots are written into `metadata/`.
* **Layout Engine:** [`process_screenshots.py`](process_screenshots.py)
  Renders the store screenshots in Pillow with the original light-green
  backdrop, soft pastel/dot background graphics, a larger Fredoka headline
  with rotated sticker highlight, coloured offset backdrop, and the realistic
  device frame from [`phone_frame.png`](phone_frame.png) with drop shadow and
  tilt. The upper brand/number header is no longer drawn.
  Screenshot 03 uses the bundled calendar-apps collage in
  [`assets/`](assets/); screenshot 04 overlays
  localized sample account rows onto the Accounts Filter screen. Screenshot 07
  keeps the app bar and tabs sharp and applies neutral blur + green focus ring
  to the milestone card.
