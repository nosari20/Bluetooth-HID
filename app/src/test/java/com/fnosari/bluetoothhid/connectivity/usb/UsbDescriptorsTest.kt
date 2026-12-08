package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDDescriptor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDescriptorsTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        for (i in 0..haystack.size - needle.size) {
            if (needle.indices.all { haystack[i + it] == needle[it] }) return i
        }
        return -1
    }

    /** Prefix bytes of the short items in [d], parsed by their size field (long items: 0xFE, size in byte 1). */
    private fun itemPrefixes(d: ByteArray): List<Int> {
        val prefixes = mutableListOf<Int>()
        var i = 0
        while (i < d.size) {
            val prefix = d[i].toInt() and 0xFF
            prefixes += prefix
            i += if (prefix == 0xFE) 3 + (d[i + 1].toInt() and 0xFF)
            else 1 + when (prefix and 0x03) { 3 -> 4; else -> prefix and 0x03 }
        }
        assertEquals("descriptor ends mid-item", d.size, i)
        return prefixes
    }

    @Test
    fun keyboard_isBootKeyboardWithoutLedOutput() {
        val expected = bytes(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95, 0x08, 0x81, 0x02, 0x95, 0x01, 0x75, 0x08, 0x81, 0x03, 0x95, 0x06, 0x75, 0x08,
            0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00, 0xC0
        )
        // HID 1.11 Appendix B.1 minus the LED output report, no report ID
        assertArrayEquals(expected, UsbDescriptors.KEYBOARD)
    }

    @Test
    fun keyboard_hasNoOutputItem() {
        // Output main item: tag 1001, type 00 (prefix 0x90..0x93). No output report means the
        // host never writes to the node, so nothing needs to read /dev/hidgN.
        val outputs = itemPrefixes(UsbDescriptors.KEYBOARD).filter { it and 0xFC == 0x90 }
        assertTrue("output items: $outputs", outputs.isEmpty())
    }

    @Test
    fun pointer_equalsMouseAndConsumerPartOfBluetoothDescriptor() {
        val bt = HIDDescriptor.BYTES
        val start = indexOf(bt, bytes(0x05, 0x01, 0x09, 0x02, 0xA1, 0x01)) // Mouse collection
        assertTrue(start > 0)
        assertArrayEquals(bt.copyOfRange(start, bt.size), UsbDescriptors.POINTER)
    }

    @Test
    fun reportLengths() {
        assertEquals(8, UsbDescriptors.KEYBOARD_REPORT_LENGTH) // boot report, no ID
        assertEquals(6, UsbDescriptors.POINTER_REPORT_LENGTH)  // ID + 5-byte mouse
    }
}
