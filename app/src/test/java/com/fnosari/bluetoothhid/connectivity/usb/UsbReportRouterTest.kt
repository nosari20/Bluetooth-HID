package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbReportRouterTest {
    @Test fun keyboard_goesToKeyboardNode_withoutId() =
        assertEquals(Routed(UsbNode.KEYBOARD, byteArrayOf(2, 0, 4, 0, 0, 0, 0, 0)),
            UsbReportRouter.route(UsbFrame.encode(HIDReport.Keyboard(2, listOf(4)))))

    @Test fun mouse_goesToPointerNode_withId() =
        assertEquals(Routed(UsbNode.POINTER, byteArrayOf(2, 1, -3, 5, 0, 0)),
            UsbReportRouter.route(UsbFrame.encode(HIDReport.Mouse(1, -3, 5))))

    @Test fun consumer_goesToPointerNode_withId() =
        assertEquals(Routed(UsbNode.POINTER, byteArrayOf(3, 0xE9.toByte(), 0)),
            UsbReportRouter.route(UsbFrame.encode(HIDReport.Consumer(0xE9))))

    @Test fun release_keyboard_allZero() =
        assertEquals(Routed(UsbNode.KEYBOARD, ByteArray(8)),
            UsbReportRouter.release(Routed(UsbNode.KEYBOARD, byteArrayOf(2, 0, 4, 0, 0, 0, 0, 0))))

    @Test fun release_pointer_keepsReportId() {
        assertEquals(Routed(UsbNode.POINTER, byteArrayOf(2, 0, 0, 0, 0, 0)),
            UsbReportRouter.release(Routed(UsbNode.POINTER, byteArrayOf(2, 1, -3, 5, 0, 0))))
        assertEquals(Routed(UsbNode.POINTER, byteArrayOf(3, 0, 0)),
            UsbReportRouter.release(Routed(UsbNode.POINTER, byteArrayOf(3, 0xE9.toByte(), 0))))
    }
}
