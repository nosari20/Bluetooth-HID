package com.fnosari.bluetoothhid.connectivity.usb

import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Binary frame sent to the root helper: `[report id] + payload`. */
object UsbFrame {
    fun encode(report: HIDReport): ByteArray = byteArrayOf(report.id.toByte()) + report.toBytes()

    /** Payload length (without ID) for a report ID, or -1 if unknown. */
    fun payloadLength(id: Int): Int = when (id) {
        1 -> 8
        2 -> 5
        3 -> 2
        else -> -1
    }

    /** Reads one full frame (ID included). Null on clean EOF; IOException on unknown ID or truncation. */
    fun read(input: InputStream): ByteArray? {
        val id = input.read()
        if (id < 0) return null
        val len = payloadLength(id)
        if (len < 0) throw IOException("Unknown report id $id")
        val frame = ByteArray(len + 1)
        frame[0] = id.toByte()
        try {
            DataInputStream(input).readFully(frame, 1, len)
        } catch (e: EOFException) {
            throw IOException("Truncated frame for report id $id", e)
        }
        return frame
    }
}
