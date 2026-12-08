package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class UsbFrameTest {
    @Test fun encode_keyboard() = assertArrayEquals(
        byteArrayOf(1, 2, 0, 4, 0, 0, 0, 0, 0), UsbFrame.encode(HIDReport.Keyboard(2, listOf(4))))

    @Test fun encode_consumer() =
        assertArrayEquals(byteArrayOf(3, 0xE9.toByte(), 0), UsbFrame.encode(HIDReport.Consumer(0xE9)))

    @Test fun read_roundTripsSeveralFrames() {
        val frames = listOf(
            UsbFrame.encode(HIDReport.Keyboard(2, listOf(4))),
            UsbFrame.encode(HIDReport.Mouse(1, -3, 5)),
            UsbFrame.encode(HIDReport.Consumer(0xE9))
        )
        val input = ByteArrayInputStream(frames.fold(ByteArray(0)) { a, b -> a + b })
        frames.forEach { assertArrayEquals(it, UsbFrame.read(input)) }
        assertNull(UsbFrame.read(input))
    }

    @Test(expected = IOException::class) fun read_unknownId_throws() {
        UsbFrame.read(ByteArrayInputStream(byteArrayOf(9, 0)))
    }

    @Test(expected = IOException::class) fun read_truncatedFrame_throws() {
        UsbFrame.read(ByteArrayInputStream(byteArrayOf(1, 0, 0)))
    }
}
