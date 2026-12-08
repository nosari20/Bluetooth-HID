package com.fnosari.bluetoothhid.connectivity.usb

/**
 * Builds the root shell scripts (run with `sh -c`, Android mksh + toybox) that add
 * our two HID functions to the phone's existing configfs USB gadget and remove them.
 *
 * Android's USB HAL owns the gadget (usually `/config/usb_gadget/g1`); its own
 * functions (adb/ffs, mtp, ...) are never removed: every removal names
 * [FUNC_KBD] or [FUNC_PTR] and is guarded so it is a no-op when already gone.
 * No `set -e`: guards like `[ -L x ] && rm x` are expected to "fail" when x is absent.
 */
object UsbGadgetScript {

    const val FUNC_KBD = "hid.bthid_kbd"
    const val FUNC_PTR = "hid.bthid_ptr"

    /** `/config/usb_gadget` missing, or no gadget directory in it. */
    const val EXIT_NO_CONFIGFS = 10
    /** No UDC bound to the gadget and none in `/sys/class/udc`. */
    const val EXIT_NO_UDC = 11
    /** `mkdir functions/hid.*` failed: kernel without configfs HID function. */
    const val EXIT_NO_HID_FUNCTION = 12
    /** Writing the UDC name back to bind the gadget with our functions failed. */
    const val EXIT_BIND_FAILED = 13

    /**
     * Temp file the report descriptor is printf'd into, then copied with one `cat`:
     * f_hid replaces the descriptor on every write() and printf may split at `\012`.
     */
    const val DESC_TMP = "/data/local/tmp/bthid_desc.\$\$"

    /**
     * USB IDs used while our functions are in the gadget: Linux Foundation
     * "Multifunction Composite Gadget". An OEM ADB driver on a Windows PC matches the
     * phone's own VID/PID (adb-only entry) and claims the whole device, so Windows
     * never splits the composite and never sees our keyboard. adb keeps working under
     * these IDs through the gadget's Microsoft OS descriptors (WinUSB).
     */
    const val HID_VENDOR_ID = "0x1d6b"
    const val HID_PRODUCT_ID = "0x0104"

    /**
     * The phone's own `idVendor idProduct`, saved by [setup] and put back by teardown.
     * In /dev: root-only tmpfs (the shell user can't plant a symlink there, unlike
     * /data/local/tmp) and cleared on reboot, like the gadget's IDs themselves.
     */
    const val IDS_FILE = "/dev/bthid_usb_ids"

    private const val KBD ="\"\$G/functions/$FUNC_KBD\""
    private const val PTR = "\"\$G/functions/$FUNC_PTR\""
    private const val KBD_LINK = "\"\$C/$FUNC_KBD\""
    private const val PTR_LINK = "\"\$C/$FUNC_PTR\""

    /**
     * Finds the gadget, removes leftovers of a previous run, creates and configures
     * both HID functions, links them into the gadget's first config and (re)binds it.
     *
     * Gadget = first `/config/usb_gadget/` entry bound to a UDC, else the first entry
     * (bound by us); UDC = the bound one, else the first in `/sys/class/udc`.
     *
     * Stdout: on success the last line is `GADGET <gadgetDir> <configDir> <udc>`, exit 0.
     * Exit codes: [EXIT_NO_CONFIGFS], [EXIT_NO_UDC], [EXIT_NO_HID_FUNCTION],
     * [EXIT_BIND_FAILED], or 1 for any other failure (no config, leftovers that
     * can't be removed, attribute write or symlink failed). On any failure after our
     * functions were created they are removed again and the gadget is rebound to the
     * UDC it had at start (if any), so the phone's USB is left as it was found.
     */
    fun setup(): String = listOf(
        "[ -d /config/usb_gadget ] || exit $EXIT_NO_CONFIGFS",
        "G=",
        "U=",
        "for d in /config/usb_gadget/*; do",
        "  [ -d \"\$d\" ] || continue",
        "  u=\$(cat \"\$d/UDC\" 2>/dev/null)",
        "  if [ -n \"\$u\" ]; then G=\"\$d\"; U=\"\$u\"; break; fi",
        "done",
        "if [ -z \"\$G\" ]; then",
        "  for d in /config/usb_gadget/*; do",
        "    if [ -d \"\$d\" ]; then G=\"\$d\"; break; fi",
        "  done",
        "fi",
        "[ -n \"\$G\" ] || exit $EXIT_NO_CONFIGFS",
        "WAS=\"\$U\"",
        "if [ -z \"\$U\" ]; then",
        "  for u in /sys/class/udc/*; do",
        "    if [ -e \"\$u\" ]; then U=\"\${u##*/}\"; break; fi",
        "  done",
        "fi",
        "[ -n \"\$U\" ] || exit $EXIT_NO_UDC",
        "C=",
        "for c in \"\$G\"/configs/*; do",
        "  if [ -d \"\$c\" ]; then C=\"\$c\"; break; fi",
        "done",
        "[ -n \"\$C\" ] || exit 1",
        "bthid_rollback() {",
        "  rm -f \"$DESC_TMP\"",
        "  [ -L $KBD_LINK ] && rm $KBD_LINK",
        "  [ -L $PTR_LINK ] && rm $PTR_LINK",
        "  [ -d $KBD ] && rmdir $KBD 2>/dev/null",
        "  [ -d $PTR ] && rmdir $PTR 2>/dev/null",
    ).plus(restoreIds("  ")).plus(listOf(
        "  if [ -n \"\$WAS\" ] && [ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]; then echo \"\$WAS\" > \"\$G/UDC\" 2>/dev/null; fi",
        "}",
    )).plus(teardownBody()).plus(listOf(
        "if [ -d $KBD ] || [ -d $PTR ]; then exit 1; fi",
        "mkdir $KBD || exit $EXIT_NO_HID_FUNCTION",
        "mkdir $PTR || { bthid_rollback; exit $EXIT_NO_HID_FUNCTION; }",
    )).plus(writeFunction(FUNC_KBD, 1, 1, UsbDescriptors.KEYBOARD_REPORT_LENGTH, UsbDescriptors.KEYBOARD))
        .plus(writeFunction(FUNC_PTR, 0, 0, UsbDescriptors.POINTER_REPORT_LENGTH, UsbDescriptors.POINTER))
        .plus(listOf(
            "if [ -n \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]; then echo \"\" > \"\$G/UDC\"; fi",
            "v=\$(cat \"\$G/idVendor\" 2>/dev/null); p=\$(cat \"\$G/idProduct\" 2>/dev/null)",
            "if [ -n \"\$v\" ] && [ \"\$v\" != \"$HID_VENDOR_ID\" ] && [ \"\$p\" != \"$HID_PRODUCT_ID\" ]; then",
            "  echo \"\$v \$p\" > \"$IDS_FILE\" || { bthid_rollback; exit 1; }",
            "fi",
            "echo $HID_VENDOR_ID > \"\$G/idVendor\" || { bthid_rollback; exit 1; }",
            "echo $HID_PRODUCT_ID > \"\$G/idProduct\" || { bthid_rollback; exit 1; }",
            "ln -s $KBD $KBD_LINK || { bthid_rollback; exit 1; }",
            "ln -s $PTR $PTR_LINK || { bthid_rollback; exit 1; }",
            "echo \"\$U\" > \"\$G/UDC\" || { bthid_rollback; exit $EXIT_BIND_FAILED; }",
            "echo GADGET \"\$G\" \"\$C\" \"\$U\"",
        )).joinToString("\n", postfix = "\n")

    private fun writeFunction(func: String, protocol: Int, subclass: Int, length: Int, desc: ByteArray): List<String> {
        val dir = "\"\$G/functions/$func"
        val fail = "|| { bthid_rollback; exit 1; }"
        return listOf(
            "echo $protocol > $dir/protocol\" $fail",
            "echo $subclass > $dir/subclass\" $fail",
            "echo $length > $dir/report_length\" $fail",
            "${printfBytes(desc)} > \"$DESC_TMP\" $fail",
            "cat \"$DESC_TMP\" > $dir/report_desc\" $fail",
            "rm -f \"$DESC_TMP\"",
        )
    }

    /**
     * Shared by [setup] (leftover cleanup) and [teardown]; uses `$G`, `$C`, `$U`.
     * Unbinds only if our links exist and the gadget is bound, and rebinds to `$U`
     * only in that case; with nothing of ours present it does not touch the UDC.
     */
    private fun teardownBody() = listOf(
        "B=\$(cat \"\$G/UDC\" 2>/dev/null)",
        "L=",
        "[ -L $KBD_LINK ] && L=1",
        "[ -L $PTR_LINK ] && L=1",
        // our IDs without our links (the HAL dropped our functions): still unbind to put them back
        "[ -f \"$IDS_FILE\" ] && { [ \"\$(cat \"\$G/idVendor\" 2>/dev/null)\" = \"$HID_VENDOR_ID\" ] || [ \"\$(cat \"\$G/idProduct\" 2>/dev/null)\" = \"$HID_PRODUCT_ID\" ]; } && L=1",
        "if [ -n \"\$L\" ] && [ -n \"\$B\" ]; then echo \"\" > \"\$G/UDC\"; fi",
        "[ -L $KBD_LINK ] && rm $KBD_LINK",
        "[ -L $PTR_LINK ] && rm $PTR_LINK",
        "[ -d $KBD ] && rmdir $KBD 2>/dev/null",
        "[ -d $PTR ] && rmdir $PTR 2>/dev/null",
    ).plus(restoreIds("")).plus(
        "if [ -n \"\$L\" ] && [ -n \"\$B\" ]; then echo \"\$U\" > \"\$G/UDC\"; fi",
    )

    /**
     * Puts the phone's own USB IDs back from [IDS_FILE], only while the gadget is
     * unbound, field by field: each only if it still carries ours (Android's USB HAL may
     * have rewritten one of them since, e.g. idProduct on a mode change: that value stays).
     * The file is removed either way.
     */
    private fun restoreIds(indent: String) = listOf(
        "if [ -f \"$IDS_FILE\" ] && [ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]; then",
        "  read V P < \"$IDS_FILE\"",
        "  if [ -n \"\$V\" ] && [ \"\$(cat \"\$G/idVendor\" 2>/dev/null)\" = \"$HID_VENDOR_ID\" ]; then echo \"\$V\" > \"\$G/idVendor\"; fi",
        "  if [ -n \"\$P\" ] && [ \"\$(cat \"\$G/idProduct\" 2>/dev/null)\" = \"$HID_PRODUCT_ID\" ]; then echo \"\$P\" > \"\$G/idProduct\"; fi",
        "  rm -f \"$IDS_FILE\" 2>/dev/null",
        "fi",
    ).map { indent + it }

    /**
     * Removes our symlinks from [configDir] and our function dirs from [gadgetDir];
     * unbinds/rebinds (to [udc]) around that only if our links were present and the
     * gadget was bound. Then, if the gadget is left unbound for any reason (a crash
     * between an unbind and its rebind, a failed rebind), binds it to [udc] so USB
     * adb/MTP come back. Idempotent: a rerun only repeats that final bind if needed.
     *
     * Stdout: `TEARDOWN ok` and exit 0 when both function dirs are gone and the gadget
     * is bound, otherwise `TEARDOWN incomplete` and exit 1 (e.g. a link to them remains
     * in another config, or binding [udc] was refused).
     */
    fun teardown(gadgetDir: String, configDir: String, udc: String): String = listOf(
        "G=${quote(gadgetDir)}",
        "C=${quote(configDir)}",
        "U=${quote(udc)}",
    ).plus(teardownBody()).plus(listOf(
        "if [ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]; then echo \"\$U\" > \"\$G/UDC\" 2>/dev/null; fi",
        "if [ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]; then echo TEARDOWN incomplete; exit 1; fi",
        "if [ -d $KBD ] || [ -d $PTR ]; then echo TEARDOWN incomplete; exit 1; fi",
        "echo TEARDOWN ok",
    )).joinToString("\n", postfix = "\n")

    /**
     * Looks at the first `/sys/class/typec/port*` that has a `data_role` and makes
     * the phone the USB device on it (needed when the host is another phone).
     *
     * Stdout (single line, exit 0): `ROLE <portDir> <previousRole>` if it switched a
     * `[host]` port to `device` (pass both to [restoreRole] on teardown), `ROLE ok`
     * if already device, `ROLE none` if no port has a `data_role`, `ROLE failed <portDir>`
     * if the port is host and writing `device` was refused.
     */
    fun forceDeviceRole(): String = listOf(
        "for p in /sys/class/typec/port*; do",
        "  [ -e \"\$p/data_role\" ] || continue",
        "  r=\$(cat \"\$p/data_role\" 2>/dev/null)",
        "  case \"\$r\" in",
        "    *\"[device]\"*|device) echo ROLE ok; exit 0 ;;",
        "  esac",
        "  if echo device > \"\$p/data_role\" 2>/dev/null; then echo ROLE \"\$p\" host; else echo ROLE failed \"\$p\"; fi",
        "  exit 0",
        "done",
        "echo ROLE none",
    ).joinToString("\n", postfix = "\n")

    /**
     * Writes [previousRole] back into `<portDir>/data_role`.
     * Stdout: `ROLE restored` (exit 0), or `ROLE failed` (exit 1) if the port is gone
     * or the write was refused.
     */
    fun restoreRole(portDir: String, previousRole: String): String = listOf(
        "P=${quote(portDir)}",
        "R=${quote(previousRole)}",
        "if [ -e \"\$P/data_role\" ] && echo \"\$R\" > \"\$P/data_role\" 2>/dev/null; then echo ROLE restored; exit 0; fi",
        "echo ROLE failed",
        "exit 1",
    ).joinToString("\n", postfix = "\n")

    /** `printf '\NNN…'` writing [bytes] verbatim; 3-digit octal (toybox printf has no reliable `\x`). */
    fun printfBytes(bytes: ByteArray): String =
        bytes.joinToString("", prefix = "printf '", postfix = "'") {
            "\\" + (it.toInt() and 0xFF).toString(8).padStart(3, '0')
        }

    /** Setup exit code → app error: 10/11/12 mean the phone can't do it, the rest is a failure. */
    fun exitToError(exitCode: Int): UsbError = when (exitCode) {
        EXIT_NO_CONFIGFS, EXIT_NO_UDC, EXIT_NO_HID_FUNCTION -> UsbError.NO_HID_GADGET
        else -> UsbError.SETUP_FAILED
    }

    /**
     * [functionDev] is `<gadget>/functions/<f>/dev` ("major:minor"); [nodes] maps
     * `hidgN` → `/sys/class/hidg/hidgN/dev`. Returns `/dev/hidgN` or null.
     */
    fun resolveNode(functionDev: String, nodes: Map<String, String>): String? {
        val dev = functionDev.trim()
        if (dev.isEmpty()) return null
        return nodes.entries.firstOrNull { it.value.trim() == dev }?.let { "/dev/${it.key}" }
    }

    /** The gadget [setup] configured: arguments for [teardown]. */
    data class Gadget(val dir: String, val configDir: String, val udc: String)

    /** [setup]'s stdout → its last `GADGET <gadgetDir> <configDir> <udc>` line, or null. */
    fun parseGadget(stdout: String): Gadget? {
        val parts = stdout.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("GADGET ") }
            ?.split(' ')?.filter { it.isNotEmpty() } ?: return null
        return if (parts.size == 4) Gadget(parts[1], parts[2], parts[3]) else null
    }

    /** Outcome of [forceDeviceRole]. */
    sealed class RoleResult {
        /** Switched to device: pass both to [restoreRole] on teardown. */
        data class Switched(val portDir: String, val previousRole: String) : RoleResult()
        /** Already device (`ROLE ok`): nothing to restore. */
        data object AlreadyDevice : RoleResult()
        /** No port (`ROLE none`), write refused (`ROLE failed`) or unreadable output: nothing to restore. */
        data object Unavailable : RoleResult()
    }

    /** [forceDeviceRole]'s stdout → [RoleResult]. */
    fun parseRole(stdout: String): RoleResult {
        val parts = stdout.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("ROLE ") }
            ?.split(' ')?.filter { it.isNotEmpty() } ?: return RoleResult.Unavailable
        return when {
            parts.size == 2 && parts[1] == "ok" -> RoleResult.AlreadyDevice
            parts.size == 3 && parts[1] != "failed" -> RoleResult.Switched(parts[1], parts[2])
            else -> RoleResult.Unavailable
        }
    }

    /** A typec `data_role` file's content (`[host] device`, or `host` on some kernels) → the port is host now. */
    fun isHostRole(dataRole: String): Boolean {
        val r = dataRole.trim()
        return r.contains("[host]") || r == "host"
    }

    /**
     * Role to restore at teardown after a further [forceDeviceRole] run: the first
     * [RoleResult.Switched] wins (it holds the role from before we touched the port).
     */
    fun mergeRole(current: RoleResult, next: RoleResult): RoleResult =
        if (current is RoleResult.Switched || next !is RoleResult.Switched) current else next

    /** Single-quotes [s] for sh: `'` becomes `'\''`. */
    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
