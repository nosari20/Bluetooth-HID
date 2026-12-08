# USB HID for rooted phones — design

Date: 2026-12-08. Status: approved. Builder check done; user answers folded in (decisions marked *user*, builder-level calls marked *call*).

## Intent

Sometimes the user needs to type a password (or other text) into a computer or another phone where Bluetooth is not an option: login/lock screens, boot/BIOS/disk-unlock prompts, locked-down machines, devices where Bluetooth settings can't be reached to pair. On a **rooted** phone the USB cable can carry the same keyboard/mouse/consumer reports: the phone presents itself as a USB HID device (Linux USB gadget, configfs `hid` function).

USB is an **additional transport**, not a replacement. Bluetooth stays the default and is unchanged.

## Goals

- "USB cable" appears as a host in the Devices list, next to the paired Bluetooth computers (user's choice, option A).
- **The USB option is hidden on phones where no root is detected** — *user*. Non-rooted users never see it.
- Picking it makes every existing screen (keyboard incl. text typing, scan & type, mouse, presenter) work over USB with no screen changes.
- USB host has its own remembered keyboard layout, like any Bluetooth host.
- Works in pre-OS / login contexts as far as possible (boot-protocol keyboard, see Design).
- Targets: computers **and other phones** (USB-C/OTG) — *user*.
- USB works while the phone's Bluetooth is **off** or unavailable — *user*.
- Clear message when the phone can't do it (no root, kernel without HID gadget support, setup failure).
- No stuck keys: cable pull, deselect, service stop, helper death all end with keys up (or the gadget gone).

## Non-goals

- Non-rooted phones (Android has no public API for USB HID gadgets).
- Running Bluetooth and USB at the same time; one active transport.
- Keeping USB alive after the app/service is gone.
- Shipping a custom kernel or kernel module.
- A HID-only "pre-OS mode" that drops adb/MTP: HID functions are added next to the existing ones; most UEFI/login screens handle a composite device — *user*. Revisit only if a real BIOS fails.
- USB-only path without the Bluetooth permission: `PermissionsGate` stays as is — *user*.

## Anti-goals

- Breaking USB adb / MTP / charging permanently: everything we add to the gadget is removed on teardown.
- Weakening SELinux or changing device-file permissions system-wide.
- Any network use (rule 5) — the helper talks to the app over its stdin/stdout pipes only.
- Changing `HIDDescriptor` (rule 1). USB uses its own descriptors (USB hosts read descriptors at every enumeration, nothing cached at pairing).
- Prompting for root at app start.

## Constraints (from the platform)

- Needs `su` (Magisk / KernelSU / APatch) and a kernel with `CONFIG_USB_CONFIGFS_F_HID`. Many stock kernels lack it: detect and say so.
- Android's USB HAL owns gadget `g1` and rebuilds it when USB mode changes (`sys.usb.config`); our functions may be dropped — treat as disconnect.
- Each report must be one `write()` to `/dev/hidgN`. Writes block while the host isn't reading (cable out, host asleep): the helper must time out.
- Emulator can't test this; real rooted phone + target computer required (rule 7, no keys without user OK).

## Approaches considered

1. **Root helper process (chosen).** App runs `su` once; it sets up the gadget and starts a helper from the app's own APK via `app_process` (scrcpy/Shizuku pattern). App sends framed reports on the helper's stdin; helper writes them to `/dev/hidgN` and acks on stdout. Works with any root, no SELinux edits, write errors flow back to the queue so jobs fail cleanly and the resume prompt works. Cost: more moving parts (process lifecycle, framing).
2. **chmod + live SELinux patch, write in-app.** Simplest code, but the policy tool differs per root solution, weakens SELinux for all apps, and must be redone every boot. Rejected.
3. **`su` shell pipe (`cat > /dev/hidg0`).** Pipes merge writes (one report per write breaks), no error feedback. Rejected.

## Design

### Components

All new logic is pure Kotlin with JUnit tests (rule 3), in `connectivity/usb/`:

- **`UsbDescriptors`** — two USB HID report descriptors:
  - *Keyboard interface*: boot keyboard (subclass 1, protocol 1), 8-byte report, **no report ID** — works in BIOS/UEFI and pre-OS screens. LED output report accepted and ignored.
  - *Pointer interface*: mouse (wheel + pan) and consumer control, with report IDs 2 and 3 exactly as in `HIDDescriptor` (bytes copied, not shared, so `HIDDescriptor` stays untouched). Subclass 0, protocol 0.
- **`UsbGadgetScript`** — builds the shell scripts run through `su`:
  - *probe*: `su` works, configfs mounted, `hid` function creatable, a UDC exists → result codes.
  - *setup*: find the active gadget (`/config/usb_gadget/*` bound to a UDC, usually `g1`), create `functions/hid.bthid_kbd` and `functions/hid.bthid_ptr` (protocol, subclass, report_length, report_desc written as raw bytes), unbind UDC, symlink both into the active config, rebind UDC. Existing functions (adb, mtp) untouched.
  - *no bound gadget* (charging only, adb off): bind the active gadget (`g1`) to the first UDC in `/sys/class/udc` ourselves — *call*.
  - *data role* (phone-to-phone): if `/sys/class/typec/port*/data_role` exists and the port is `[host]`, write `device`; remember the previous value and restore it on teardown. If not possible, the app shows a hint ("on the other phone, enable USB host / OTG") while waiting — *user*.
  - *teardown*: unbind, remove our two symlinks and function dirs, rebind. Idempotent (safe if already gone, safe at next setup to clean leftovers from a crash).
- **`UsbFrame`** — app→helper framing: `[reportId][payload]`, payload length fixed by ID (1→8, 2→5, 3→2). Helper→app: line protocol, `OK`, `ERR <reason>`, `STATE <udc state>`, `READY <kbdNode> <ptrNode>`, `FATAL <code>`. Encode/decode both sides tested.
- **`UsbReportRouter`** — maps a frame to (node, bytes): ID 1 → keyboard node, payload only (boot report); ID 2/3 → pointer node, ID-prefixed.
- **`UsbRootHelper`** (`main()` run by `app_process` as root) — thin: runs setup, resolves `/dev/hidgN` for each function from its `dev` major:minor, opens nodes, loop: read frame → route → `write()` with ~1 s timeout → `OK`/`ERR`. A side thread polls `/sys/class/udc/<udc>/state` every 500 ms and emits `STATE` on change; it also checks that our function symlinks still exist. If the HAL removed them (USB mode change, cable replug), the helper re-runs setup, at most 3 times per 60 s, then `FATAL SETUP_FAILED` — *call*. On stdin EOF (app/service gone) or any fatal error: send keyboard all-up if possible, teardown, exit.

Android-side (thin, no unit tests beyond what's pure):

- **`UsbHidTransport`** (`connectivity/usb/`) — starts `su -c 'CLASSPATH=<apk> app_process / com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper'`, owns its streams, exposes `send(report): Boolean` (write frame, wait for ack, timeout → false), `state` callbacks (configured / not), `close()` (close stdin → helper tears down; kill after timeout).
- **`HIDService`** — the queue's `ReportSender` becomes a switch: Bluetooth `HIDDevice::sendReport` or `UsbHidTransport::send`, depending on the active host. USB host = `Host(address = "usb", name = <string usb_host_name>)`.

### States and flow

- Tap **Connect** on "USB cable": disconnect Bluetooth host if connected (cancels typing, keys up), `HIDState.Connecting(usbHost)`, start helper (first time: root grant prompt from the root manager).
- Helper `READY` + `STATE configured` → `HIDState.Connected(usbHost)`; layout = `layoutFor("usb")`; `LAST_HOST` **not** overwritten by USB (keeps Bluetooth auto-reconnect meaningful).
- `STATE` leaves configured (cable out, HAL rebuilt gadget) → `queue.failJobs()` (resume prompt, keys up already guaranteed by queue), back to `Connecting(usbHost)` while helper waits for the cable again (and re-applies setup if needed, see helper). No timeout: the row shows "Waiting for cable…" and Disconnect stays available — *call*.
- **Disconnect** on USB host or service `onDestroy` → `queue.cancelJobs()`, `close()` transport → teardown → `Idle`.

### Bluetooth while USB is active — *user* (USB works with Bluetooth off)

- The Bluetooth HID app stays registered (no change to `HIDDevice`), but while the active transport is USB, `HIDService` ignores Bluetooth-side state changes: `STATE_OFF` receiver, `onAppRegistered(false)`, `onError` do not touch `state` or the queue; they only update a separate `bluetoothAvailable` flag.
- An incoming Bluetooth `STATE_CONNECTED` during a USB session is refused: `device.disconnect()` right away, state untouched.
- Selecting USB while Bluetooth is off/`Unavailable` is allowed. HomeScreen: when the state is a USB `Connecting`/`Connected`, show it instead of the "Enable Bluetooth"/"Retry" block; after USB ends, state goes back to `Unavailable(code)` if Bluetooth is still unavailable, else `Idle`.
- Pure helper (`TransportPolicy`, unit-tested) decides what each Bluetooth event does given the active transport.
- USB is never auto-connected at start (no root prompt without a tap).
- `ServicePolicy` unchanged: `Connecting`/`Connected` USB keeps the service alive like Bluetooth.

### Errors

New one-shot event (not `Unavailable`, which would block the Bluetooth side): `UsbError` with codes `NO_ROOT` (su missing or denied), `NO_HID_GADGET` (kernel lacks configfs hid / no UDC), `SETUP_FAILED`, `HELPER_DIED`. Devices screen shows a snackbar/card with the message; state returns to `Idle`.

### UI

- Devices screen: a "USB cable" row at the top, above "Paired", with the same trailing Connect / spinner / check pattern. **Shown only when root is detected** — *user*.
- **Root detection without a root prompt** (`RootDetector`, pure Kotlin, takes a `fileExists` function and `PATH`, unit-tested): root is "detected" if an executable `su` exists in any `PATH` directory or in the usual places (`/system/bin`, `/system/xbin`, `/sbin`, `/su/bin`, `/debug_ramdisk`), or a known root-manager app is installed (Magisk `com.topjohnwu.magisk`, KernelSU `me.weishu.kernelsu`, APatch `me.bmax.apatch`, declared in manifest `<queries>`; no `QUERY_ALL_PACKAGES`). Never runs `su` — *call*. Checked once per Devices screen resume (cheap file checks).
- False positive (root manager present but `su` denied, or kernel without HID gadget): the row shows; tapping Connect gives the `NO_ROOT` / `NO_HID_GADGET` message. False negative (root hidden from this app via Magisk DenyList): the row stays hidden; acceptable — *call*.
- Home screen connected text uses `host.name` → "Connected to USB cable" with no change.
- New strings in `values/` **and** `values-fr/` (rule 4): host name, subtitle, four error messages.

### Docs

- `CHANGELOG.md` *Unreleased* → Added: USB HID mode for rooted phones.
- `PRIVACY.md`: no new data; note USB mode uses root only to configure the USB port as a keyboard; per-host layout may be stored under key `usb`. Then sync to the site repo and bump `lastmod` (rule 9).
- `CLAUDE.md`: add `connectivity/usb/` to the architecture, a gotcha about HAL rebuilding the gadget.

## Testing

- JUnit, test-first: `UsbDescriptors` (boot keyboard bytes; pointer bytes equal the mouse+consumer part of `HIDDescriptor`), `UsbGadgetScript` (setup/teardown/probe script content, idempotent teardown), `UsbFrame` (round-trip, bad lengths rejected), `UsbReportRouter`, helper line-protocol parser, `TransportPolicy` (each Bluetooth event × active transport), `RootDetector` (su in PATH, su in fixed dirs, manager package, nothing → hidden).
- On device (rooted phone, user present, user's OK before any keys): non-rooted phone → no USB row; rooted phone with a stock kernel → `NO_HID_GADGET` message; on a capable phone: connect, type a password into a text editor on the PC, cable pull mid-typing → resume prompt and no stuck key, disconnect → adb still works, BIOS/boot screen typing if user wants to try; Bluetooth off then USB connect works; phone-to-phone target (role switch or hint).

## Left to the builder

- Exact su invocation and APK path lookup (`context.applicationInfo.sourceDir`).
- Timeout values (ack wait, write timeout, kill-after-close) within the ranges above.
- How the helper implements the write timeout (non-blocking fd + poll, or a writer thread).
- Exact wording of strings.
- Keeping the helper class from being stripped if minification is ever turned on (it's off today).
- Discarding keyboard LED output reports on the keyboard node.
