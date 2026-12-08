package com.fnosari.bluetoothhid.connectivity.usb

enum class UsbNode { KEYBOARD, POINTER }

data class Routed(val node: UsbNode, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is Routed && node == other.node && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * node.hashCode() + bytes.contentHashCode()
}

/** Keyboard reports go to the boot keyboard node without ID; mouse/consumer go to the pointer node with ID. */
object UsbReportRouter {
    fun route(frame: ByteArray): Routed =
        if (frame[0].toInt() == 1) Routed(UsbNode.KEYBOARD, frame.copyOfRange(1, frame.size))
        else Routed(UsbNode.POINTER, frame)
}
