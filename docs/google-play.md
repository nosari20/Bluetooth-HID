# Google Play listing

Everything needed to publish **Bluetooth HID** on Google Play. Listing texts and graphics live in [`fastlane/metadata/android/en-US/`](../fastlane/metadata/android/en-US/) (the standard layout read by fastlane `supply`, F-Droid and most store tools). You can also copy them into the Play Console by hand.

## Store listing

| Field | Value / file |
|---|---|
| App name (≤30) | `title.txt` — *Bluetooth HID: Keyboard, Mouse* |
| Short description (≤80) | `short_description.txt` |
| Full description (≤4000) | `full_description.txt` (uses Play's `<b>` tags) |
| App icon 512×512 | `images/icon.png` |
| Feature graphic 1024×500 | `images/featureGraphic.png` |
| Phone screenshots (2–8, 9:16) | `images/phoneScreenshots/1_home.png` … `8_usb.png` (1080×1920) |
| Release notes (≤500) | `changelogs/<versionCode>.txt`. Play shows only the uploaded version's file, so it covers everything since the last **Play** release (`5.txt`: 1.0.1 → 1.3.0) |
| Category | **Tools** |
| Tags | Keyboard, Remote control, Productivity |
| Contact email | *(required — your support address)* |
| Website | https://nosari20.github.io/apps/bluetooth-hid/ |
| Privacy policy | https://nosari20.github.io/apps/bluetooth-hid/privacy/ (copy of `PRIVACY.md`, keep in sync) |

Screenshots (1.3.0) were captured on the rooted `Pixel_API_36` emulator (Android 16, dark theme, demo-mode status bar) connected in USB mode, then framed to 9:16 by `tools/frame_screenshots.py`, because raw 1080×2400 captures exceed Play's 2:1 aspect-ratio limit.

## App content (Policy › App content)

**Privacy policy** — https://nosari20.github.io/apps/bluetooth-hid/privacy/

**Ads** — No, the app contains no ads.

**App access** — All functionality is available without an account. Note for reviewers: *"Pair the phone with a computer via Hosts › Pair new host to use typing, mouse and presenter features. USB mode appears only on rooted phones and is optional; every feature also works over Bluetooth without root."*

**Content rating** (IARC questionnaire) — Category *Utility, productivity, communication or other*. Answer **No** to every content question (violence, sexuality, language, controlled substances, gambling, user interaction/sharing, location sharing, digital purchases). Expected rating: **Everyone / PEGI 3**.

**Target audience** — 13 and over (or 18+). Do not select under-13 ages, to stay out of the Families program.

**News app** — No. **COVID-19 app** — No. **Government app** — No. **Financial features** — None. **Health** — None.

### Data safety

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Is all of the user data collected by your app encrypted in transit? | Not applicable (no data collected) |
| Do you provide a way for users to request that their data is deleted? | Not applicable (all data stays on the device; uninstalling deletes it) |

Why "No" is accurate: the app has no internet permission (ML Kit's `INTERNET`/`ACCESS_NETWORK_STATE` are removed in the manifest). Camera frames are decoded on-device by the bundled ML Kit model and never stored. Typed text is sent only over Bluetooth to the computer the user connected. Preferences (layout per computer, settings) stay in app storage on the phone. Data that never leaves the device is not "collected" under Play's definition.

### Foreground service declaration

Not needed. Since 1.0.1 the app has **no foreground service** and no `FOREGROUND_SERVICE*` permission, so the Console does not ask for a declaration or a video. If a release still shows the question, the uploaded bundle is older than 1.0.1 (version code 2).

### Permissions

No restricted permissions (SMS, call log, location, accessibility, all-files) are used, so no extra declaration forms are needed. Root detection uses `<queries>` for three named packages (Magisk, KernelSU, APatch), not `QUERY_ALL_PACKAGES`, so no package-visibility declaration is needed. USB mode runs `su` only after the user taps Connect on the USB cable host. Nearby devices (Bluetooth) and Camera are standard runtime permissions explained in [PRIVACY.md](../PRIVACY.md).

## Release checklist

1. **Upload key + signing:** Play needs a signed **AAB**. Create an upload keystore (`keytool -genkeypair -v -keystore upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload`), keep it **out of git**, add a `release` `signingConfig` that reads it from `~/.gradle/gradle.properties` or environment variables, and enable Play App Signing.
2. Build: `./gradlew :app:bundleRelease` → `app/build/outputs/bundle/release/app-release.aab`.
3. Bump `versionCode`/`versionName` in `app/build.gradle.kts` for every upload, and add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
4. Start with **Internal testing**. New personal developer accounts must run a **closed test with at least 12 testers for 14 days** before production access.
5. Device catalog: the app requires Android 13 (API 33) and Bluetooth, so older phones won't see it on the store.

The application ID `com.fnosari.bluetoothhid` cannot change after the first upload.

## Regenerating the screenshots

1. Rooted emulator with USB gadget support (`Pixel_API_36`: userdebug image with Magisk, `CONFIG_USB_CONFIGFS_F_HID` and `dummy_udc`). In the AVD's `config.ini` set `hw.keyboard=no`, otherwise Gboard shows only a floating handle.
2. Prepare it (as root via `adb root`): `cmd uimode night yes`; demo-mode status bar (`settings put global sysui_demo_allowed 1`, then `am broadcast -a com.android.systemui.demo -e command enter`, `clock -e hhmm 0930`, `network -e wifi show -e level 4 -e fully true`, `network -e mobile hide`, `notifications -e visible false`). An emulator gadget `g1` has no function: give it a stand-in (`acm.gs0` linked in `configs/b.1`, bound to `dummy_udc.0`) so the helper has a gadget to extend.
3. In the app: Hosts › USB cable › Connect (the dummy UDC enumerates locally, nothing reaches a computer), host layout French AZERTY (Windows), Keyboard in **Block** mode.
4. `adb exec-out screencap -p > raw/<name>.png` for each capture named in `tools/frame_screenshots.py` (`home`, `presenter`, `presenter_locked`, `keyboard`, `password`, `mouse`, `layout_picker`, `usb_hosts`).
5. `python tools/frame_screenshots.py raw fastlane/metadata/android/en-US/images/phoneScreenshots` (Pillow; Segoe UI fonts from Windows). Titles and subtitles are in the script.
6. Never publish a *Hosts* screen with paired devices: it lists your other Bluetooth devices and their MAC addresses. The emulator has none.
