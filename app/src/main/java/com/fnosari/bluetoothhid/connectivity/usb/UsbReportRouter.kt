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

    /** All-up report for the same node (and report ID) as [routed]: keys, buttons or consumer key released. */
    fun release(routed: Routed): Routed = when (routed.node) {
        UsbNode.KEYBOARD -> Routed(UsbNode.KEYBOARD, ByteArray(routed.bytes.size))
        UsbNode.POINTER -> Routed(UsbNode.POINTER, ByteArray(routed.bytes.size).also { it[0] = routed.bytes[0] })
    }
}
