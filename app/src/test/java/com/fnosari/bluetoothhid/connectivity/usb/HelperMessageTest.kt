package com.fnosari.bluetoothhid.connectivity.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HelperMessageTest {
    @Test fun formatParse_roundTripsEveryMessage() {
        val all = listOf(
            HelperMessage.Ok,
            HelperMessage.Err("write timeout"),
            HelperMessage.State("configured"),
            HelperMessage.Ready("/dev/hidg0", "/dev/hidg1"),
            HelperMessage.RoleHint,
            HelperMessage.Fatal(UsbError.NO_ROOT)
        ) + UsbError.entries.map { HelperMessage.Fatal(it) }
        all.forEach { assertEquals(it, HelperMessage.parse(it.format())) }
    }

    @Test fun format_usesWireFormat() {
        assertEquals("OK", HelperMessage.Ok.format())
        assertEquals("HINT OTG", HelperMessage.RoleHint.format())
        assertEquals("READY /a /b", HelperMessage.Ready("/a", "/b").format())
        assertEquals("FATAL HELPER_DIED", HelperMessage.Fatal(UsbError.HELPER_DIED).format())
    }

    @Test fun parse_unknownLine_returnsNull() {
        assertNull(HelperMessage.parse("Permission denied"))
        assertNull(HelperMessage.parse(""))
        assertNull(HelperMessage.parse("FATAL BOGUS"))
    }

    @Test fun parse_errKeepsWholeReason() =
        assertEquals(HelperMessage.Err("write timeout"), HelperMessage.parse("ERR write timeout"))
}
