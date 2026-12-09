# Changelog

All notable changes to this project are documented here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.3.0] - 2026-12-09

### Added
- Keyboard: an eye button hides the text being typed (shown as dots, e.g. for passwords); the phone keyboard then switches to password mode, so it neither learns nor suggests what is typed.

## [1.2.0] - 2026-12-08

### Changed
- Runs on Android 13 (API 33) and newer instead of Android 16 only.
- Keyboard screen fits smaller phones: special keys take two rows (modifiers, then navigation / F1–F12 / shortcuts / media picked from a menu) so the text field stays usable with the phone keyboard open; Clear is an ✕ in the field; the mode buttons no longer wrap.

### Fixed
- Android 13: the app briefly showed "registration failed" at start although Bluetooth worked (the system reports a failure, then registers the app). A failure is now reported only if registration does not follow within 3 s.
- Hosts: a computer paired while the screen is open now appears without leaving the screen.
- Scan & type crashed on Android 17 as soon as the camera opened (CameraX 1.5 did not know a new dynamic-range profile); CameraX is now 1.7.0.
- USB mode on Windows PCs with an ADB driver installed for the phone: the driver took over the whole phone, so the keyboard never appeared. While USB mode is active the phone now uses the generic composite-gadget USB ID (1d6b:0104), and its own ID comes back when USB mode stops. adb keeps working.

## [1.1.0] - 2026-12-08

### Added
- USB mode for rooted phones: type, move the pointer and present over a USB cable (computers and OTG phones). Hidden when no root is detected; needs a kernel with USB HID gadget support.
- Release workflow: pushing a `v*` tag builds the release APK and attaches it to a GitHub release. It is signed with the release key from the repository secrets, or with a debug key (`*-debug-signed.apk`) when none is set.

### Fixed
- Report queue: a cancel or failure that arrived while a job was sending its last report stayed pending and could stop the sending thread on the next mouse report, so nothing more was sent until the app restarted, or cancel the next text sent (Bluetooth too). Such stale requests are now dropped once no job is queued.

## [1.0.1] - 2026-10-10

### Changed
- No foreground service any more: no persistent notification and no notification permission. The connection is held while the app is in use and stops when the app is idle and closed. Android disconnects the keyboard about 15 s after the app leaves the screen; reopening the app reconnects to the last computer.

### Removed
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` and `POST_NOTIFICATIONS` permissions.
- Privacy policy hosted at https://nosari20.github.io/apps/bluetooth-hid/privacy/, with a contact section.

### Changed
- New flat app icon (keyboard + mouse + Bluetooth badge) with a monochrome layer for themed icons; legacy bitmap launcher icons removed.

## [1.0.0] - 2026-10-10

### Added
- Bluetooth HID device: composite keyboard, mouse (wheel, horizontal pan) and consumer-control descriptor.
- Scan & type: CameraX + ML Kit (bundled) scanner, preview with unmappable characters highlighted, progress, cancel, resume after interruption, optional auto-type and Enter at end.
- Keyboard: live IME forwarding, block mode, special-keys bar with sticky modifiers, shortcuts and media keys.
- Mouse: touchpad with acceleration, tap/two-finger tap clicks, two-finger scroll, drag lock, hold buttons.
- Presenter: PageDown/PageUp zones, volume keys change slides, PowerPoint video play/pause, media play/pause, vibration feedback, keep-screen-on, YouTube-style screen lock.
- Keyboard layouts: US, French AZERTY (Windows), French AZERTY (Linux), French AZERTY (Mac), with dead-key accents; layout remembered per host.
- Paced report queue (Fast / Normal / Safe) with retries; all keys released on cancel, failure or disconnect.
- Foreground service keeping the connection across screens; auto-reconnect to the last host; follows Bluetooth on/off.
- English and French UI; per-app language setting.

[Unreleased]: ../../compare/v1.3.0...HEAD
[1.3.0]: ../../compare/v1.2.0...v1.3.0
[1.2.0]: ../../compare/v1.1.0...v1.2.0
[1.1.0]: ../../compare/v1.0.1...v1.1.0
[1.0.1]: ../../compare/v1.0.0...v1.0.1
[1.0.0]: ../../releases/tag/v1.0.0
