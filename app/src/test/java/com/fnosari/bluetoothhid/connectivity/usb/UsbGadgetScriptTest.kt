package com.fnosari.bluetoothhid.connectivity.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbGadgetScriptTest {

    private val removal = Regex("\\b(rm|rmdir|unlink)\\b")

    @Test fun printfBytes_octal() =
        assertEquals("printf '\\005\\001\\300'", UsbGadgetScript.printfBytes(byteArrayOf(5, 1, 0xC0.toByte())))

    @Test fun printfBytes_zeroAndHighBytes() =
        assertEquals("printf '\\000\\377\\045'", UsbGadgetScript.printfBytes(byteArrayOf(0, -1, 0x25)))

    @Test fun setup_writesBothFunctionsWithDescriptors() {
        val s = UsbGadgetScript.setup()
        assertTrue(s.contains("functions/hid.bthid_kbd")); assertTrue(s.contains("functions/hid.bthid_ptr"))
        assertTrue(s.contains(UsbGadgetScript.printfBytes(UsbDescriptors.KEYBOARD)))
        assertTrue(s.contains(UsbGadgetScript.printfBytes(UsbDescriptors.POINTER)))
        assertTrue(s.contains("exit 10")); assertTrue(s.contains("exit 11")); assertTrue(s.contains("exit 12")); assertTrue(s.contains("exit 13"))
        assertTrue(s.contains("echo GADGET"))
    }

    @Test fun setup_writesProtocolSubclassAndLength() {
        val s = UsbGadgetScript.setup()
        assertTrue(s.contains("echo 1 > \"\$G/functions/hid.bthid_kbd/protocol\""))
        assertTrue(s.contains("echo 1 > \"\$G/functions/hid.bthid_kbd/subclass\""))
        assertTrue(s.contains("echo ${UsbDescriptors.KEYBOARD_REPORT_LENGTH} > \"\$G/functions/hid.bthid_kbd/report_length\""))
        assertTrue(s.contains("echo 0 > \"\$G/functions/hid.bthid_ptr/protocol\""))
        assertTrue(s.contains("echo 0 > \"\$G/functions/hid.bthid_ptr/subclass\""))
        assertTrue(s.contains("echo ${UsbDescriptors.POINTER_REPORT_LENGTH} > \"\$G/functions/hid.bthid_ptr/report_length\""))
    }

    @Test fun setup_bindsAfterLinkingAndPrintsGadgetLast() {
        val s = UsbGadgetScript.setup()
        val link = s.lastIndexOf("ln -s")
        val bind = s.lastIndexOf("echo \"\$U\" > \"\$G/UDC\"")
        assertTrue(link in 0 until bind)
        assertTrue(s.trimEnd().lines().last().startsWith("echo GADGET"))
    }

    @Test fun setup_neverTouchesOtherFunctions() {
        // every rm / rmdir / unlink in setup and teardown names one of our two functions
        listOf(UsbGadgetScript.setup(), UsbGadgetScript.teardown("/config/usb_gadget/g1", "/config/usb_gadget/g1/configs/b.1", "a600000.dwc3"))
            .flatMap { it.lines() }.filter { removal.containsMatchIn(it) }
            .forEach { assertTrue(it, it.contains("bthid_")) }
    }

    @Test fun setup_hasNoSetE() =
        // a failing guard ([ -L x ] && rm x) must not abort the script half way
        assertFalse(UsbGadgetScript.setup().contains("set -e"))

    @Test fun teardown_isGuarded() {
        // every removal is guarded so a second run (or a run after a crash) succeeds
        UsbGadgetScript.teardown("/g", "/g/configs/b.1", "udc").lines()
            .filter { Regex("\\b(rm|rmdir)\\b").containsMatchIn(it) }
            .forEach { assertTrue(it, it.contains("[ -e") || it.contains("[ -L") || it.contains("2>/dev/null")) }
    }

    @Test fun teardown_leavesGadgetBoundOrReportsIncomplete() {
        // a crash between unbind and rebind (setup's or teardown's own) must not leave adb down
        val lines = UsbGadgetScript.teardown("/g", "/g/configs/b.1", "udc").lines()
        val rebind = lines.indexOfLast { it.contains("[ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]") && it.contains("echo \"\$U\" > \"\$G/UDC\"") }
        val check = lines.indexOfFirst { it.contains("[ -z \"\$(cat \"\$G/UDC\" 2>/dev/null)\" ]") && it.contains("TEARDOWN incomplete") && it.contains("exit 1") }
        val ok = lines.indexOfFirst { it.contains("echo TEARDOWN ok") }
        assertTrue(rebind >= 0); assertTrue(check > rebind); assertTrue(ok > check)
    }

    @Test fun setup_writesReportDescInOneWriteFromTempFile() {
        // f_hid replaces the descriptor on every write(); printf may split at \012
        val lines = UsbGadgetScript.setup().lines()
        assertTrue(lines.none { it.contains("printf") && it.contains("report_desc") })
        for (f in listOf(UsbGadgetScript.FUNC_KBD, UsbGadgetScript.FUNC_PTR))
            assertTrue(f, lines.any { it.startsWith("cat \"${UsbGadgetScript.DESC_TMP}\" > \"\$G/functions/$f/report_desc\"") })
        assertTrue(lines.any { it.contains(UsbGadgetScript.printfBytes(UsbDescriptors.POINTER) + " > \"${UsbGadgetScript.DESC_TMP}\"") })
    }

    @Test fun teardown_quotesArguments() {
        val s = UsbGadgetScript.teardown("/g", "/g/configs/b.1", "it's")
        assertTrue(s.contains("G='/g'"))
        assertTrue(s.contains("C='/g/configs/b.1'"))
        assertTrue(s.contains("U='it'\\''s'"))
    }

    @Test fun resolveNode_matchesMajorMinor() =
        assertEquals("/dev/hidg1", UsbGadgetScript.resolveNode("236:1", mapOf("hidg0" to "236:0", "hidg1" to "236:1")))

    @Test fun resolveNode_trimsValues() =
        assertEquals("/dev/hidg0", UsbGadgetScript.resolveNode("236:0\n", mapOf("hidg0" to " 236:0\n")))

    @Test fun resolveNode_noMatch_null() = assertNull(UsbGadgetScript.resolveNode("236:5", mapOf("hidg0" to "236:0")))

    @Test fun resolveNode_blank_null() = assertNull(UsbGadgetScript.resolveNode("", mapOf("hidg0" to "")))

    @Test fun parseGadget_lastGadgetLine() = assertEquals(
        UsbGadgetScript.Gadget("/config/usb_gadget/g1", "/config/usb_gadget/g1/configs/b.1", "a600000.dwc3"),
        UsbGadgetScript.parseGadget("noise\nGADGET /old /old/c u0\nGADGET /config/usb_gadget/g1 /config/usb_gadget/g1/configs/b.1 a600000.dwc3\n"),
    )

    @Test fun parseGadget_missingOrMalformed_null() {
        assertNull(UsbGadgetScript.parseGadget(""))
        assertNull(UsbGadgetScript.parseGadget("TEARDOWN ok\n"))
        assertNull(UsbGadgetScript.parseGadget("GADGET /g /g/c\n"))
        assertNull(UsbGadgetScript.parseGadget("GADGET /g /g/c u extra\n"))
    }

    @Test fun parseRole_switched() = assertEquals(
        UsbGadgetScript.RoleResult.Switched("/sys/class/typec/port0", "host"),
        UsbGadgetScript.parseRole("ROLE /sys/class/typec/port0 host\n"),
    )

    @Test fun parseRole_alreadyDevice() =
        assertEquals(UsbGadgetScript.RoleResult.AlreadyDevice, UsbGadgetScript.parseRole("ROLE ok\n"))

    @Test fun parseRole_noneFailedOrGarbage_unavailable() {
        assertEquals(UsbGadgetScript.RoleResult.Unavailable, UsbGadgetScript.parseRole("ROLE none\n"))
        assertEquals(UsbGadgetScript.RoleResult.Unavailable, UsbGadgetScript.parseRole("ROLE failed /sys/class/typec/port0\n"))
        assertEquals(UsbGadgetScript.RoleResult.Unavailable, UsbGadgetScript.parseRole(""))
        assertEquals(UsbGadgetScript.RoleResult.Unavailable, UsbGadgetScript.parseRole("sh: oops\n"))
    }

    @Test fun isHostRole() {
        assertTrue(UsbGadgetScript.isHostRole("[host] device"))
        assertTrue(UsbGadgetScript.isHostRole("host\n"))
        assertFalse(UsbGadgetScript.isHostRole("host [device]"))
        assertFalse(UsbGadgetScript.isHostRole("device"))
        assertFalse(UsbGadgetScript.isHostRole(""))
    }

    @Test fun mergeRole_firstSwitchWins() {
        val first = UsbGadgetScript.RoleResult.Switched("/sys/class/typec/port0", "host")
        val later = UsbGadgetScript.RoleResult.Switched("/sys/class/typec/port1", "host")
        assertEquals(first, UsbGadgetScript.mergeRole(first, later))
        assertEquals(first, UsbGadgetScript.mergeRole(first, UsbGadgetScript.RoleResult.Unavailable))
        assertEquals(first, UsbGadgetScript.mergeRole(first, UsbGadgetScript.RoleResult.AlreadyDevice))
    }

    @Test fun mergeRole_laterSwitchRecordedWhenNothingToRestoreYet() {
        val later = UsbGadgetScript.RoleResult.Switched("/sys/class/typec/port0", "host")
        assertEquals(later, UsbGadgetScript.mergeRole(UsbGadgetScript.RoleResult.AlreadyDevice, later))
        assertEquals(later, UsbGadgetScript.mergeRole(UsbGadgetScript.RoleResult.Unavailable, later))
        assertEquals(UsbGadgetScript.RoleResult.AlreadyDevice,
            UsbGadgetScript.mergeRole(UsbGadgetScript.RoleResult.AlreadyDevice, UsbGadgetScript.RoleResult.Unavailable))
    }

    @Test fun exitToError() {
        assertEquals(UsbError.NO_HID_GADGET, UsbGadgetScript.exitToError(10))
        assertEquals(UsbError.NO_HID_GADGET, UsbGadgetScript.exitToError(11))
        assertEquals(UsbError.NO_HID_GADGET, UsbGadgetScript.exitToError(12))
        assertEquals(UsbError.SETUP_FAILED, UsbGadgetScript.exitToError(13))
        assertEquals(UsbError.SETUP_FAILED, UsbGadgetScript.exitToError(1))
    }

    @Test fun forceDeviceRole_reportsNoneOkOrSwitch() {
        val s = UsbGadgetScript.forceDeviceRole()
        assertTrue(s.contains("data_role")); assertTrue(s.contains("ROLE none")); assertTrue(s.contains("ROLE ok"))
    }

    @Test fun restoreRole_writesPreviousRoleToPort() {
        val s = UsbGadgetScript.restoreRole("/sys/class/typec/port0", "host")
        assertTrue(s.contains("P='/sys/class/typec/port0'"))
        assertTrue(s.contains("R='host'"))
        assertTrue(s.contains("echo \"\$R\" > \"\$P/data_role\""))
    }

    @Test fun usbIds_linuxFoundationCompositeGadget() {
        assertEquals("0x1d6b", UsbGadgetScript.HID_VENDOR_ID)
        assertEquals("0x0104", UsbGadgetScript.HID_PRODUCT_ID)
        assertEquals("/dev/bthid_usb_ids", UsbGadgetScript.IDS_FILE)
    }

    @Test fun setup_switchesUsbIdsWhileUnboundAndBeforeBind() {
        // an OEM ADB driver matching the phone's own VID/PID claims the whole device on Windows
        val lines = UsbGadgetScript.setup().lines()
        val unbind = lines.indexOfLast { it.contains("echo \"\" > \"\$G/UDC\"") }
        val save = lines.indexOfFirst { it.contains("> \"${UsbGadgetScript.IDS_FILE}\"") }
        val vid = lines.indexOfFirst { it.contains("echo ${UsbGadgetScript.HID_VENDOR_ID} > \"\$G/idVendor\"") }
        val pid = lines.indexOfFirst { it.contains("echo ${UsbGadgetScript.HID_PRODUCT_ID} > \"\$G/idProduct\"") }
        val bind = lines.indexOfLast { it.contains("echo \"\$U\" > \"\$G/UDC\"") }
        assertTrue("$unbind $save $vid $pid $bind", unbind in 0 until save && save < vid && vid < bind && pid in (vid + 1) until bind)
    }

    @Test fun setup_savesOriginalIdsOnlyWhenNotOurs() {
        // a leftover run must not record our own IDs as the phone's
        val saveLine = UsbGadgetScript.setup().lines().first { it.contains("> \"${UsbGadgetScript.IDS_FILE}\"") }
        val guard = UsbGadgetScript.setup().lines().let { l -> l[l.indexOf(saveLine) - 1] }
        assertTrue(guard, guard.contains(UsbGadgetScript.HID_VENDOR_ID) && guard.contains(UsbGadgetScript.HID_PRODUCT_ID))
    }

    @Test fun teardown_restoresIdsWhenStillOursThenBinds() {
        val lines = UsbGadgetScript.teardown("/g", "/g/c", "u").lines()
        val read = lines.indexOfFirst { it.contains("read V P < \"${UsbGadgetScript.IDS_FILE}\"") }
        val vid = lines.indexOfFirst { it.contains("echo \"\$V\" > \"\$G/idVendor\"") }
        val pid = lines.indexOfFirst { it.contains("echo \"\$P\" > \"\$G/idProduct\"") }
        val bind = lines.indexOfFirst { it.contains("echo \"\$U\" > \"\$G/UDC\"") }
        assertTrue("$read $vid $pid $bind", read >= 0 && read < vid && vid < pid && pid < bind)
        val guard = lines[read - 1]
        assertTrue(guard, guard.contains("[ -f \"${UsbGadgetScript.IDS_FILE}\" ]"))
        assertTrue(guard, guard.contains("UDC")) // only while unbound
        // each field only if it still carries ours: a HAL that rewrote idProduct alone keeps its value
        assertTrue(lines[vid], lines[vid].contains("\$G/idVendor\" 2>/dev/null)\" = \"${UsbGadgetScript.HID_VENDOR_ID}\""))
        assertTrue(lines[pid], lines[pid].contains("\$G/idProduct\" 2>/dev/null)\" = \"${UsbGadgetScript.HID_PRODUCT_ID}\""))
    }

    @Test fun teardown_unbindsToRestoreIdsEvenWithoutOurLinks() {
        // Android's USB HAL dropped our functions but left our IDs: still unbind, restore, rebind
        val lines = UsbGadgetScript.teardown("/g", "/g/c", "u").lines()
        val mark = lines.indexOfFirst { it.contains("[ -f \"${UsbGadgetScript.IDS_FILE}\" ]") && it.contains("L=1") }
        val unbind = lines.indexOfFirst { it.contains("echo \"\" > \"\$G/UDC\"") }
        assertTrue("$mark $unbind", mark >= 0 && mark < unbind)
        assertTrue(lines[mark], lines[mark].contains(UsbGadgetScript.HID_VENDOR_ID) && lines[mark].contains(UsbGadgetScript.HID_PRODUCT_ID))
    }

    @Test fun setup_rollbackRestoresIds() {
        val s = UsbGadgetScript.setup()
        val rollback = s.substring(s.indexOf("bthid_rollback() {"), s.indexOf("\n}\n", s.indexOf("bthid_rollback() {")))
        assertTrue(rollback, rollback.contains("echo \"\$V\" > \"\$G/idVendor\""))
    }

    @Test fun scripts_haveNoBashisms() {
        listOf(UsbGadgetScript.setup(), UsbGadgetScript.teardown("/g", "/g/c", "u"),
            UsbGadgetScript.forceDeviceRole(), UsbGadgetScript.restoreRole("/p", "host"))
            .forEach { s ->
                assertFalse(s, s.contains("[["))
                assertFalse(s, s.contains("function "))
                assertFalse(s, s.contains("local "))
            }
    }
}
