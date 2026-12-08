# USB HID for Rooted Phones Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** On rooted phones, offer "USB cable" as a host so every screen types/moves/presents over a USB cable (Linux configfs HID gadget), alongside the unchanged Bluetooth path.

**Architecture:** A root helper (`UsbRootHelper`, run from the app's own APK through `su` + `app_process`) configures the gadget and writes reports to `/dev/hidgN`. The app talks to it over the helper's stdin (binary frames) and stdout (text lines) via `UsbHidTransport`. `HIDService` switches its `HIDReportQueue` sender between Bluetooth and USB and uses a pure `TransportPolicy` to keep Bluetooth events from clobbering a USB session.

**Tech Stack:** Kotlin, Jetpack Compose, JUnit 4, `java.lang.ProcessBuilder`, Linux USB gadget configfs (`f_hid`), toybox `sh`.

**Spec:** `docs/superpowers/specs/2026-12-08-usb-hid-root-design.md`

## Global Constraints

- Never change `HIDDescriptor` (CLAUDE.md rule 1). USB descriptors are separate copies.
- No stuck keys: cancel, failure, cable pull, disconnect, helper exit all end with keys up or the gadget removed (rule 2).
- TDD: every pure class below gets its JUnit test written and seen failing first (rule 3). Tests run on the JVM on Windows: no `sh`, no `/dev`, no root in tests.
- Strings in `values/strings.xml` **and** `values-fr/strings.xml`, identical keys, parity check from CLAUDE.md passes (rule 4).
- No network: helper ↔ app only over the helper process's stdin/stdout pipes; no sockets (rule 5).
- USB option hidden unless root is detected; detection never runs `su`.
- USB never auto-connects; root prompt only after the user taps Connect.
- Using USB never writes `Preferences.LAST_HOST`. Layout for USB stored under `Preferences.hostLayoutKey("usb")`.
- Helper stdout carries protocol lines only (nothing else may print there).
- Gadget function names: `hid.bthid_kbd`, `hid.bthid_ptr`. Existing gadget functions (adb, mtp) are never removed.
- Package for all new USB code: `com.fnosari.bluetoothhid.connectivity.usb` (`app/src/main/java/com/fnosari/bluetoothhid/connectivity/usb/`), tests mirrored under `app/src/test/...`.
- Build check after each task: `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` (lint 0 errors).
- Commits: Conventional Commits, each ending with the attribution lines in use for this session.

## Review Focus

1. **Root denied or `su` missing** → state returns to Idle (or Bluetooth's `Unavailable`), an error is shown, never stuck in "Waiting for cable". Pinned in Task 6 (`suExitsBeforeReady_reportsNoRoot`, `suMissing_reportsNoRoot`).
2. **Paired Bluetooth computer auto-reconnects during a USB session** (`onAppRegistered(true)` triggers auto-reconnect, or the host connects in) → Bluetooth must not take over. Pinned in Task 5 (`usbActive_appRegistered_ignored`, `usbActive_hostConnected_refused`).
3. **`su` / root manager prints noise on stdout** (banners, "Permission denied") → ignored, no crash, no false ack. Pinned in Task 2 (`parse_unknownLine_returnsNull`) and Task 6 (`noiseLines_areIgnored`).
4. **Cable pulled mid-typing** → the write times out or errors, `send` returns false, the job ends `Failed` (resume prompt). Pinned in Task 6 (`errAck_returnsFalse`, `noAck_timesOutFalse`); queue behaviour already covered by `HIDReportQueueTest`.
5. **Android rebuilds the gadget repeatedly** (USB mode toggling) → setup retried at most 3 times per 60 s, then `FATAL SETUP_FAILED` instead of a loop. Pinned in Task 4 (`retryBudget_allowsThreePerWindow`).

---

### Task 1: USB descriptors

**Files:**
- Create: `connectivity/usb/UsbDescriptors.kt`
- Test: `connectivity/usb/UsbDescriptorsTest.kt`

**Interfaces:**
- Produces: `object UsbDescriptors { val KEYBOARD: ByteArray; const val KEYBOARD_REPORT_LENGTH = 8; val POINTER: ByteArray; const val POINTER_REPORT_LENGTH = 6 }`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun keyboard_isStandardBootKeyboard() {
    val expected = bytes(
        0x05,0x01, 0x09,0x06, 0xA1,0x01, 0x05,0x07, 0x19,0xE0, 0x29,0xE7, 0x15,0x00, 0x25,0x01,
        0x75,0x01, 0x95,0x08, 0x81,0x02, 0x95,0x01, 0x75,0x08, 0x81,0x03, 0x95,0x05, 0x75,0x01,
        0x05,0x08, 0x19,0x01, 0x29,0x05, 0x91,0x02, 0x95,0x01, 0x75,0x03, 0x91,0x03, 0x95,0x06,
        0x75,0x08, 0x15,0x00, 0x25,0x65, 0x05,0x07, 0x19,0x00, 0x29,0x65, 0x81,0x00, 0xC0)
    assertArrayEquals(expected, UsbDescriptors.KEYBOARD)   // HID 1.11 Appendix B.1, no report ID
}

@Test fun pointer_equalsMouseAndConsumerPartOfBluetoothDescriptor() {
    val bt = HIDDescriptor.BYTES
    val start = indexOf(bt, bytes(0x05,0x01, 0x09,0x02, 0xA1,0x01))   // Mouse collection
    assertArrayEquals(bt.copyOfRange(start, bt.size), UsbDescriptors.POINTER)
}

@Test fun reportLengths() {
    assertEquals(8, UsbDescriptors.KEYBOARD_REPORT_LENGTH)   // boot report, no ID
    assertEquals(6, UsbDescriptors.POINTER_REPORT_LENGTH)    // ID + 5-byte mouse
}
```

(`bytes` and `indexOf` are small private helpers in the test.)

- [ ] **Step 2: Run, expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "*UsbDescriptorsTest"` → unresolved reference `UsbDescriptors`.
- [ ] **Step 3: Implement `UsbDescriptors`** — `KEYBOARD` as the literal above; `POINTER` as a literal byte copy of the mouse + consumer collections from `HIDDescriptor` (do not reference `HIDDescriptor.BYTES` in main code). KDoc: why separate (boot protocol for BIOS/login screens; USB hosts read descriptors at each enumeration).
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `feat(usb): add USB boot keyboard and pointer descriptors`

---

### Task 2: Frames, routing, helper line protocol

**Files:**
- Create: `connectivity/usb/UsbFrame.kt`, `connectivity/usb/UsbReportRouter.kt`, `connectivity/usb/HelperMessage.kt`, `connectivity/usb/UsbError.kt`
- Test: `connectivity/usb/UsbFrameTest.kt`, `UsbReportRouterTest.kt`, `HelperMessageTest.kt`

**Interfaces:**
- Consumes: `HIDReport` (`id`, `toBytes()`), IDs 1/2/3.
- Produces:
  - `object UsbFrame { fun encode(report: HIDReport): ByteArray /* [id] + toBytes() */; fun payloadLength(id: Int): Int /* 1→8, 2→5, 3→2, else -1 */; fun read(input: InputStream): ByteArray? /* full frame incl. id; null on clean EOF; IOException on unknown id or EOF mid-frame */ }`
  - `enum class UsbNode { KEYBOARD, POINTER }`; `data class Routed(val node: UsbNode, val bytes: ByteArray)` (override equals/hashCode with `contentEquals`); `object UsbReportRouter { fun route(frame: ByteArray): Routed }` — ID 1 → `KEYBOARD`, payload only (8 bytes); ID 2/3 → `POINTER`, whole frame (ID-prefixed).
  - `enum class UsbError { NO_ROOT, NO_HID_GADGET, SETUP_FAILED, HELPER_DIED }`
  - `sealed class HelperMessage { data object Ok; data class Err(val reason: String); data class State(val udcState: String); data class Ready(val keyboardNode: String, val pointerNode: String); data object RoleHint; data class Fatal(val error: UsbError) ; fun format(): String; companion object { fun parse(line: String): HelperMessage? } }`
  - Wire format (one per line): `OK`, `ERR <reason>`, `STATE <state>`, `READY <kbdNode> <ptrNode>`, `HINT OTG`, `FATAL <UsbError.name>`.

- [ ] **Step 1: Write the failing tests**

```kotlin
// UsbFrameTest
@Test fun encode_keyboard() = assertArrayEquals(
    byteArrayOf(1, 2, 0, 4, 0, 0, 0, 0, 0), UsbFrame.encode(HIDReport.Keyboard(2, listOf(4))))
@Test fun encode_consumer() = assertArrayEquals(byteArrayOf(3, 0xE9.toByte(), 0), UsbFrame.encode(HIDReport.Consumer(0xE9)))
@Test fun read_roundTripsSeveralFrames() { /* encode Keyboard, Mouse(1,-3,5), Consumer(0xE9) back to back; read() returns each frame, then null */ }
@Test(expected = IOException::class) fun read_unknownId_throws() { UsbFrame.read(ByteArrayInputStream(byteArrayOf(9, 0))) }
@Test(expected = IOException::class) fun read_truncatedFrame_throws() { UsbFrame.read(ByteArrayInputStream(byteArrayOf(1, 0, 0))) }

// UsbReportRouterTest
@Test fun keyboard_goesToKeyboardNode_withoutId() =
    assertEquals(Routed(UsbNode.KEYBOARD, byteArrayOf(2,0,4,0,0,0,0,0)), UsbReportRouter.route(UsbFrame.encode(HIDReport.Keyboard(2, listOf(4)))))
@Test fun mouse_goesToPointerNode_withId() =
    assertEquals(Routed(UsbNode.POINTER, byteArrayOf(2,1,-3,5,0,0)), UsbReportRouter.route(UsbFrame.encode(HIDReport.Mouse(1,-3,5))))
@Test fun consumer_goesToPointerNode_withId() { /* ID 3 frame → POINTER, 3 bytes */ }

// HelperMessageTest
@Test fun formatParse_roundTripsEveryMessage() { /* each subclass: parse(m.format()) == m */ }
@Test fun parse_unknownLine_returnsNull() {
    assertNull(HelperMessage.parse("Permission denied"))
    assertNull(HelperMessage.parse(""))
    assertNull(HelperMessage.parse("FATAL BOGUS"))
}
@Test fun parse_errKeepsWholeReason() = assertEquals(HelperMessage.Err("write timeout"), HelperMessage.parse("ERR write timeout"))
```

- [ ] **Step 2: Run, expect FAIL** — `--tests "*UsbFrameTest" --tests "*UsbReportRouterTest" --tests "*HelperMessageTest"`.
- [ ] **Step 3: Implement** the four files per Interfaces. `read` uses `DataInputStream.readFully` for the payload.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `feat(usb): add report framing, routing and helper protocol`

---

### Task 3: Gadget shell scripts

**Files:**
- Create: `connectivity/usb/UsbGadgetScript.kt`
- Test: `connectivity/usb/UsbGadgetScriptTest.kt`

**Interfaces:**
- Consumes: `UsbDescriptors` (Task 1).
- Produces:
  - `object UsbGadgetScript`
    - `const val FUNC_KBD = "hid.bthid_kbd"`, `const val FUNC_PTR = "hid.bthid_ptr"`
    - Exit codes: `const val EXIT_NO_CONFIGFS = 10`, `EXIT_NO_UDC = 11`, `EXIT_NO_HID_FUNCTION = 12`, `EXIT_BIND_FAILED = 13`
    - `fun setup(): String` — script; on success its last stdout line is `GADGET <gadgetDir> <configDir> <udc>`.
    - `fun teardown(gadgetDir: String, configDir: String, udc: String): String`
    - `fun forceDeviceRole(): String` — prints `ROLE <portDir> <previousRole>` if it switched a `[host]` port to `device`, `ROLE ok` if already device, `ROLE none` if no `/sys/class/typec/port*/data_role`.
    - `fun restoreRole(portDir: String, previousRole: String): String`
    - `fun printfBytes(bytes: ByteArray): String` — `printf '\NNN…'` with 3-digit octal escapes (toybox printf has no reliable `\x`).
    - `fun exitToError(exitCode: Int): UsbError` — 10/11/12 → `NO_HID_GADGET`, else `SETUP_FAILED`.
    - `fun resolveNode(functionDev: String, nodes: Map<String, String>): String?` — `functionDev` is the content of `<gadget>/functions/<f>/dev` (`"major:minor"`); `nodes` maps `hidgN` → content of `/sys/class/hidg/hidgN/dev`; returns `"/dev/hidgN"` or null.

Setup script order (spec "Components"): `[ -d /config/usb_gadget ]` else exit 10 → gadget = first `/config/usb_gadget/*` whose `UDC` is non-empty, else the first gadget dir (bind it ourselves) → udc = that `UDC` content, else first entry of `/sys/class/udc`, else exit 11 → config = first `$G/configs/*` → run teardown body for leftovers → `mkdir $G/functions/hid.bthid_kbd` (fail → exit 12) and `hid.bthid_ptr` → write `protocol`/`subclass`/`report_length`/`report_desc` (kbd: 1/1/8/KEYBOARD; ptr: 0/0/6/POINTER) → `echo "" > $G/UDC` → `ln -s` both into `$config` → `echo $udc > $G/UDC` (fail → exit 13) → print `GADGET …`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun printfBytes_octal() = assertEquals("printf '\\005\\001\\300'", UsbGadgetScript.printfBytes(byteArrayOf(5, 1, 0xC0.toByte())))
@Test fun setup_writesBothFunctionsWithDescriptors() {
    val s = UsbGadgetScript.setup()
    assertTrue(s.contains("functions/hid.bthid_kbd")); assertTrue(s.contains("functions/hid.bthid_ptr"))
    assertTrue(s.contains(UsbGadgetScript.printfBytes(UsbDescriptors.KEYBOARD)))
    assertTrue(s.contains(UsbGadgetScript.printfBytes(UsbDescriptors.POINTER)))
    assertTrue(s.contains("exit 10")); assertTrue(s.contains("exit 11")); assertTrue(s.contains("exit 12")); assertTrue(s.contains("exit 13"))
    assertTrue(s.contains("echo GADGET"))
}
@Test fun setup_neverTouchesOtherFunctions() {
    // every rm / rmdir / unlink in setup and teardown names one of our two functions
    listOf(UsbGadgetScript.setup(), UsbGadgetScript.teardown("/config/usb_gadget/g1", "/config/usb_gadget/g1/configs/b.1", "a600000.dwc3"))
        .flatMap { it.lines() }.filter { Regex("\\b(rm|rmdir|unlink)\\b").containsMatchIn(it) }
        .forEach { assertTrue(it, it.contains("bthid_")) }
}
@Test fun teardown_isGuarded() {
    // every removal is guarded so a second run (or a run after a crash) succeeds
    UsbGadgetScript.teardown("/g", "/g/configs/b.1", "udc").lines()
        .filter { Regex("\\b(rm|rmdir)\\b").containsMatchIn(it) }
        .forEach { assertTrue(it, it.contains("[ -e") || it.contains("[ -L") || it.contains("2>/dev/null")) }
}
@Test fun resolveNode_matchesMajorMinor() =
    assertEquals("/dev/hidg1", UsbGadgetScript.resolveNode("236:1", mapOf("hidg0" to "236:0", "hidg1" to "236:1")))
@Test fun resolveNode_noMatch_null() = assertNull(UsbGadgetScript.resolveNode("236:5", mapOf("hidg0" to "236:0")))
@Test fun exitToError() {
    assertEquals(UsbError.NO_HID_GADGET, UsbGadgetScript.exitToError(12))
    assertEquals(UsbError.SETUP_FAILED, UsbGadgetScript.exitToError(13))
}
@Test fun forceDeviceRole_reportsNoneOkOrSwitch() {
    val s = UsbGadgetScript.forceDeviceRole()
    assertTrue(s.contains("data_role")); assertTrue(s.contains("ROLE none")); assertTrue(s.contains("ROLE ok"))
}
```

- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement** per Interfaces and the setup order above. Trim `dev` values before comparing.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `feat(usb): add configfs gadget setup and teardown scripts`

---

### Task 4: Retry budget and root detection

**Files:**
- Create: `connectivity/usb/RetryBudget.kt`, `utils/RootDetector.kt`
- Test: `connectivity/usb/RetryBudgetTest.kt`, `utils/RootDetectorTest.kt`

**Interfaces:**
- Produces:
  - `class RetryBudget(private val max: Int = 3, private val windowMs: Long = 60_000, private val clock: () -> Long) { fun tryAcquire(): Boolean }`
  - `object RootDetector { val SU_DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/debug_ramdisk"); val MANAGER_PACKAGES = listOf("com.topjohnwu.magisk", "me.weishu.kernelsu", "me.bmax.apatch"); fun isRooted(path: String?, fileExists: (String) -> Boolean, packageInstalled: (String) -> Boolean): Boolean }`

- [ ] **Step 1: Write the failing tests**

```kotlin
// RetryBudgetTest
@Test fun retryBudget_allowsThreePerWindow() {
    var now = 0L; val b = RetryBudget(clock = { now })
    assertTrue(b.tryAcquire()); assertTrue(b.tryAcquire()); assertTrue(b.tryAcquire())
    assertFalse(b.tryAcquire())
    now = 60_001; assertTrue(b.tryAcquire())
}

// RootDetectorTest
@Test fun suInPath_isRooted() = assertTrue(RootDetector.isRooted("/foo:/bar", { it == "/bar/su" }, { false }))
@Test fun suInKnownDir_isRooted() = assertTrue(RootDetector.isRooted(null, { it == "/debug_ramdisk/su" }, { false }))
@Test fun managerInstalled_isRooted() = assertTrue(RootDetector.isRooted("/x", { false }, { it == "me.weishu.kernelsu" }))
@Test fun nothing_notRooted() = assertFalse(RootDetector.isRooted("/system/bin:/vendor/bin", { false }, { false }))
@Test fun emptyPathEntries_ignored() = assertFalse(RootDetector.isRooted("::", { it == "/su" }, { false }))
```

- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement** both. `RetryBudget` keeps timestamps of the last `max` acquisitions.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `feat(usb): add retry budget and root detection`

---

### Task 5: Transport policy

**Files:**
- Create: `services/TransportPolicy.kt`
- Test: `services/TransportPolicyTest.kt`

**Interfaces:**
- Consumes: `HIDState`, `HIDDevice.HIDDeviceExitCode`.
- Produces:
  - `enum class Transport { BLUETOOTH, USB }`
  - `sealed class BtEvent { data object AdapterOff; data class AppRegistered(val registered: Boolean); data class Error(val code: HIDDeviceExitCode); data object HostConnecting; data object HostConnected; data object HostDisconnected }`
  - `enum class BtAction { APPLY, IGNORE, REFUSE }`
  - `object TransportPolicy { fun onBluetoothEvent(active: Transport?, event: BtEvent): BtAction; fun stateAfterUsb(bluetoothError: HIDDeviceExitCode?): HIDState }`
  - Rules: `active != USB` → `APPLY` for all. `active == USB` → `HostConnecting`/`HostConnected` → `REFUSE`; everything else → `IGNORE`. `stateAfterUsb(null)` → `Idle`; `stateAfterUsb(code)` → `Unavailable(code)`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun noUsb_everythingApplies() { /* active null and BLUETOOTH × every BtEvent → APPLY */ }
@Test fun usbActive_adapterOff_ignored() = assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AdapterOff))
@Test fun usbActive_appRegistered_ignored() {
    assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AppRegistered(true)))   // no auto-reconnect
    assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AppRegistered(false)))
}
@Test fun usbActive_hostConnected_refused() {
    assertEquals(BtAction.REFUSE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.HostConnecting))
    assertEquals(BtAction.REFUSE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.HostConnected))
}
@Test fun usbActive_hostDisconnected_ignored() { /* IGNORE: must not failJobs() the USB typing */ }
@Test fun stateAfterUsb() {
    assertEquals(HIDState.Idle, TransportPolicy.stateAfterUsb(null))
    assertEquals(HIDState.Unavailable(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED), TransportPolicy.stateAfterUsb(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED))
}
```

- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** — `feat(service): add transport policy for Bluetooth events during USB`

---

### Task 6: App-side transport (`UsbHidTransport`)

**Files:**
- Create: `connectivity/usb/UsbHidTransport.kt`
- Test: `connectivity/usb/UsbHidTransportTest.kt`

**Interfaces:**
- Consumes: `UsbFrame.encode`, `HelperMessage.parse`, `UsbError`.
- Produces:
  ```kotlin
  class UsbHidTransport(
      private val command: List<String>,
      private val callbackExecutor: Executor,
      private val listener: Listener,
      private val ackTimeoutMs: Long = 1500,
      private val processFactory: (List<String>) -> Process = { ProcessBuilder(it).start() }
  ) {
      interface Listener {
          fun onReady()
          fun onConfigured(configured: Boolean)   // STATE == "configured" → true, any other state → false; only on change
          fun onRoleHint()
          fun onFatal(error: UsbError)            // at most once per transport
      }
      fun start()
      fun send(report: HIDReport): Boolean        // synchronous; called from the queue thread
      fun close()                                 // close stdin, wait ≤ 3 s, then destroy; no onFatal after close()
      companion object {
          const val HELPER_CLASS = "com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper"
          fun suCommand(apkPath: String): List<String> =
              listOf("su", "-c", "CLASSPATH=$apkPath app_process /system/bin $HELPER_CLASS")
      }
  }
  ```
- Behaviour: a reader thread reads stdout lines; `Ok`/`Err` go to an ack queue for `send`; `Ready`/`State`/`RoleHint`/`Fatal` go to the listener on `callbackExecutor`; `null` parse results are dropped. `start()` IOException → `onFatal(NO_ROOT)`. Process ends (stdout EOF) before `READY` → `NO_ROOT`; after `READY` → `HELPER_DIED`, unless `close()` was called or a `FATAL` already arrived. `send` before `READY`, after close, on write IOException, on `ERR`, or with no ack within `ackTimeoutMs` → false.

- [ ] **Step 1: Write the failing tests** (fake `Process`: subclass `java.lang.Process` over `PipedInputStream`/`PipedOutputStream`; test drives helper stdout lines and reads frames from the transport's stdin; `callbackExecutor = Executor { it.run() }`)

```kotlin
@Test fun readyThenConfigured_notifiesInOrder()          // READY, STATE configured → onReady, onConfigured(true)
@Test fun send_writesFrame_andReturnsTrueOnOk()          // frame bytes == UsbFrame.encode(report); fake replies OK
@Test fun errAck_returnsFalse()
@Test fun noAck_timesOutFalse()                          // ackTimeoutMs = 100, fake never replies
@Test fun noiseLines_areIgnored()                        // "Permission denied", "magisk: foo" before READY and between OK acks
@Test fun stateLineBetweenSendAndAck_doesNotBreakAck()   // STATE not attached, then OK → send true, onConfigured(false)
@Test fun suExitsBeforeReady_reportsNoRoot()             // close fake stdout without READY → onFatal(NO_ROOT) once
@Test fun suMissing_reportsNoRoot()                      // processFactory throws IOException
@Test fun exitAfterReady_reportsHelperDied()
@Test fun fatalLine_reportedOnce_noHelperDiedAfter()     // FATAL NO_HID_GADGET then EOF → only onFatal(NO_HID_GADGET)
@Test fun close_closesStdin_andSuppressesFatal()
@Test fun sendBeforeReady_returnsFalse()
@Test fun suCommand_shape() = assertEquals(
    listOf("su", "-c", "CLASSPATH=/data/app/x/base.apk app_process /system/bin com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper"),
    UsbHidTransport.suCommand("/data/app/x/base.apk"))
```

- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement** per Interfaces (`ArrayBlockingQueue<HelperMessage>` for acks, drained before each send so a stale ack can't answer a new frame).
- [ ] **Step 4: Run, expect PASS** (run the class 3× to catch timing flakiness).
- [ ] **Step 5: Commit** — `feat(usb): add app-side transport to the root helper`

---

### Task 7: Root helper (`UsbRootHelper`)

Runs as root on the phone only; not unit-testable beyond the pure pieces it uses. Keep it thin.

**Files:**
- Create: `connectivity/usb/UsbRootHelper.kt`

**Interfaces:**
- Consumes: `UsbGadgetScript` (all), `UsbFrame.read`, `UsbReportRouter.route`, `HelperMessage.format`, `RetryBudget`, `UsbDescriptors`.
- Produces: `object UsbRootHelper { @JvmStatic fun main(args: Array<String>) }` (class name must equal `UsbHidTransport.HELPER_CLASS`).

- [ ] **Step 1: Implement `main`**, in this order:
  1. **Never** print to `System.out` except via one synchronized `emit(msg: HelperMessage)` that prints `msg.format()` and flushes.
  2. Run `sh -c UsbGadgetScript.setup()`; non-zero exit → `emit(Fatal(exitToError(code)))`, exit. Parse the `GADGET` line.
  3. Run `forceDeviceRole()`; on `ROLE none` emit nothing; remember `ROLE <port> <prev>` for restore.
  4. Resolve both nodes via `resolveNode` (read `<gadget>/functions/<f>/dev` and `/sys/class/hidg/*/dev`); missing → `Fatal(SETUP_FAILED)` after teardown. Emit `Ready(kbd, ptr)`.
  5. Watch thread, every 500 ms: read `/sys/class/udc/<udc>/state`, emit `State` on change; if either `<config>/hid.bthid_*` symlink is gone → `RetryBudget.tryAcquire()` ? re-run setup and re-resolve nodes : `Fatal(SETUP_FAILED)` + cleanup + exit. If state stays not-`configured` for 10 s after `Ready` and a role switch was not possible, emit `RoleHint` once.
  6. A daemon thread reads and discards keyboard LED output reports from the keyboard node.
  7. Main loop: `UsbFrame.read(System.in)` → `route` → write to the node with a 1 s timeout (single-thread writer executor + `Future.get(1, SECONDS)`; on timeout replace the executor) → `emit(Ok)` or `emit(Err(reason))`.
  8. On `read` returning null (app closed stdin / died) or any fatal: best effort write all-zero 8 bytes to the keyboard node, `restoreRole`, `teardown`, `exit(0)`.
- [ ] **Step 2: Build** — `./gradlew :app:assembleDebug` succeeds; confirm the class is in the APK: `unzip -l app/build/outputs/apk/debug/app-debug.apk` lists `classes*.dex`, and the helper loads with `adb shell su -c "CLASSPATH=$(adb shell pm path com.fnosari.bluetoothhid | cut -d: -f2) app_process /system/bin com.fnosari.bluetoothhid.connectivity.usb.UsbRootHelper" < /dev/null` (prints `READY …` or `FATAL …`, then exits because stdin is empty). Only on a rooted test phone; skip and note if none is attached.
- [ ] **Step 3: Commit** — `feat(usb): add root helper that drives the HID gadget`

---

### Task 8: `HIDService` integration

**Files:**
- Modify: `services/HIDService.kt`

**Interfaces:**
- Consumes: `UsbHidTransport` (Task 6), `TransportPolicy`/`Transport`/`BtEvent`/`BtAction` (Task 5), `UsbError`.
- Produces (used by Task 9):
  - `companion object { const val USB_ADDRESS = "usb" }`
  - `val usbErrors: SharedFlow<UsbError>` (extraBufferCapacity 4)
  - `val usbRoleHint: StateFlow<Boolean>` (reset to false on each USB connect)
  - `connect(address)` accepts `USB_ADDRESS`; `disconnect()` ends USB when it is active.

- [ ] **Step 1: Implement**
  - Fields: `activeTransport: Transport?`, `usb: UsbHidTransport?`, `bluetoothError: HIDDeviceExitCode?` (set on `STATE_OFF` / `onError`, cleared on `onAppRegistered(true)`, tracked whatever the transport).
  - Queue sender: `{ r -> if (activeTransport == Transport.USB) usb?.send(r) ?: false else device.sendReport(r) }`.
  - `usbHost()` = `Host(USB_ADDRESS, getString(R.string.usb_host_name))`.
  - `connect(USB_ADDRESS)`: if a Bluetooth host is connected → `queue.cancelJobs()` + `device.disconnect()`; `activeTransport = USB`; `_usbRoleHint.value = false`; `state = Connecting(usbHost())`; create the transport with `UsbHidTransport.suCommand(applicationInfo.sourceDir)` and `mainExecutor`; `start()`.
  - `connect(<bluetooth address>)` while USB active → `stopUsb()` first.
  - Listener: `onConfigured(true)` → `Connected(usbHost())`, `_layout.value = layoutFor(USB_ADDRESS)` (no `LAST_HOST` write); `onConfigured(false)` → `queue.failJobs()`, `Connecting(usbHost())`; `onRoleHint` → `_usbRoleHint.value = true`; `onFatal(e)` → `queue.failJobs()`, `stopUsb()`, `_usbErrors.tryEmit(e)`.
  - `stopUsb()`: `queue.cancelJobs()`, `usb?.close()` (off the main thread: it can wait up to 3 s), `usb = null`, `activeTransport = null`, `state = TransportPolicy.stateAfterUsb(bluetoothError)`, `_layout.value = Layouts.byId(defaultLayoutId())`.
  - `disconnect()`: USB active → `stopUsb()`, else existing.
  - Route `adapterReceiver` STATE_OFF, `onAppRegistered`, `onConnectionStateChanged`, `onError` through `TransportPolicy.onBluetoothEvent(activeTransport, …)`: `APPLY` → existing code; `IGNORE` → only update `bluetoothError`; `REFUSE` → `device.disconnect()`. Set `activeTransport = BLUETOOTH` on Bluetooth `STATE_CONNECTED` applied, `null` on applied disconnect.
  - `onDestroy`: `stopUsb()` before `queue.stop()`.
  - `setLayoutForCurrentHost` already uses `host.address` → works for `"usb"` unchanged.
- [ ] **Step 2: Build check** — `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passes.
- [ ] **Step 3: Commit** — `feat(service): route reports over USB when the USB host is selected`

---

### Task 9: UI, manifest, strings

**Files:**
- Modify: `activities/main/screens/DevicesScreen.kt`, `activities/main/screens/HomeScreen.kt`, `AndroidManifest.xml`, `res/values/strings.xml`, `res/values-fr/strings.xml`
- Create: `utils/RootCheck.kt` (Android wrapper: `fun isRootDetected(context: Context): Boolean` = `RootDetector.isRooted(System.getenv("PATH"), { File(it).exists() }, { pkg -> runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess })`)

**Interfaces:**
- Consumes: `HIDService.USB_ADDRESS`, `usbErrors`, `usbRoleHint`, `connect`, `disconnect` (Task 8); `RootDetector` (Task 4); `UsbError`.

- [ ] **Step 1: Strings** — add to both files (FR given):

| key | en | fr |
|---|---|---|
| `usb_section` | USB (root) | USB (root) |
| `usb_host_name` | USB cable | Câble USB |
| `usb_waiting` | Waiting for cable… | En attente du câble… |
| `usb_role_hint` | Nothing yet? On the other device, enable USB host (OTG) or pick this phone as the USB device. | Rien ne se passe ? Sur l'autre appareil, activez l'hôte USB (OTG) ou choisissez ce téléphone comme périphérique USB. |
| `error_usb_no_root` | Root access was refused or is not available. | L'accès root a été refusé ou n'est pas disponible. |
| `error_usb_no_hid_gadget` | This phone's kernel can't act as a USB keyboard (no HID gadget support). | Le noyau de ce téléphone ne peut pas servir de clavier USB (pas de support HID gadget). |
| `error_usb_setup_failed` | Could not set up the USB port as a keyboard. Unplug, replug and retry. | Impossible de configurer le port USB en clavier. Débranchez, rebranchez et réessayez. |
| `error_usb_helper_died` | The USB connection stopped unexpectedly. | La connexion USB s'est arrêtée de façon inattendue. |

  Run the parity check from CLAUDE.md; expect no output.
- [ ] **Step 2: Manifest** — add `<queries>` with `<package android:name="…"/>` for the three `RootDetector.MANAGER_PACKAGES`. No new permission.
- [ ] **Step 3: DevicesScreen** — `var rooted by remember { mutableStateOf(false) }`, refreshed in the existing `ON_RESUME` effect via `isRootDetected(context)`. When `rooted`: before the "Paired devices" header, a `titleSmall` header `usb_section` and a `ListItem` for USB: headline `usb_host_name`; supporting text `usb_waiting` when connecting to `USB_ADDRESS`, plus `usb_role_hint` when `usbRoleHint` is true; trailing: connected → check icon + `TextButton(home_disconnect)`; connecting → spinner + `TextButton(typing_cancel)` (both call `service.disconnect()`); else `TextButton(devices_connect)` → `service.connect(USB_ADDRESS)`. Collect `usbErrors` into a `Card` above the list showing the matching `error_usb_*` string; cleared on the next Connect tap. `items(hosts)` must not include the USB host (it comes from `bondedHosts()`, so it doesn't).
- [ ] **Step 4: HomeScreen** — in the button row add `is HIDState.Connecting -> if (state.host.address == HIDService.USB_ADDRESS) OutlinedButton(disconnect) { Text(typing_cancel) }`. Nothing else: `Connecting`/`Connected` already replace the `Unavailable` block because the service sets them.
- [ ] **Step 5: Build check** — `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` passes, parity check clean.
- [ ] **Step 6: Commit** — `feat(ui): show the USB cable host on rooted phones`

---

### Task 10: Docs

**Files:**
- Modify: `CHANGELOG.md`, `PRIVACY.md`, `CLAUDE.md`, `../../nosari20.github.io/content/apps/bluetooth-hid/privacy.md`

- [ ] **Step 1: CHANGELOG** — under *Unreleased* › Added: "USB mode for rooted phones: type, move the pointer and present over a USB cable (computers and OTG phones). Hidden when no root is detected; needs a kernel with USB HID gadget support."
- [ ] **Step 2: PRIVACY.md** — in the stored-data bullet: layout may also be stored for the USB cable host; new line: "USB mode (rooted phones only) runs a helper with root rights solely to configure the phone's USB port as a keyboard/mouse. The app checks whether a root manager app (Magisk, KernelSU, APatch) is installed, only to decide whether to show this option." Then paste the body into the site repo file and bump `lastmod` to 2026-12-08 (rule 9). Commit there separately.
- [ ] **Step 3: CLAUDE.md** — Architecture: add `connectivity/usb/` line (descriptors, framing, gadget scripts, `UsbRootHelper` run as root via `app_process`, `UsbHidTransport`); `services/TransportPolicy`. Gotchas: "Android's USB HAL may rebuild the gadget (USB mode change, replug) and drop our `hid.bthid_*` functions; the helper re-applies setup (max 3/min)." and "USB mode needs `CONFIG_USB_CONFIGFS_F_HID`; most stock kernels lack it → `NO_HID_GADGET`."
- [ ] **Step 4: Commit** — `docs: document USB mode for rooted phones`

---

### Task 11: Verify on real phones

Use the `device-verifier` agent or adb directly (CLAUDE.md rule 7). **Ask the user before any step that sends keys to a host.**

- [ ] Non-rooted phone (or root hidden): Devices screen shows no USB section. Screenshot.
- [ ] Rooted phone, stock kernel: Connect → root prompt → `error_usb_no_hid_gadget` card, state back to Idle, adb still works.
- [ ] Rooted phone with HID gadget kernel, cable to PC (user's OK): Connect → "Waiting for cable…" → Connected; type a test password into a text editor; set layout on USB host and check it's remembered; mouse and presenter screens work.
- [ ] Cable pull mid-typing → resume prompt, no stuck key after replug (setup re-applied).
- [ ] Bluetooth off on the phone → USB connect works; after Disconnect, Home shows "Bluetooth is off" again.
- [ ] A paired Bluetooth computer in range during a USB session does not take over.
- [ ] Disconnect → `adb shell ls /config/usb_gadget/g1/functions` shows no `hid.bthid_*`, USB adb still works.
- [ ] Optional (user's choice): phone-to-phone over OTG; BIOS/boot screen.
- [ ] Record results (screenshots, logcat excerpts) in the PR description.
