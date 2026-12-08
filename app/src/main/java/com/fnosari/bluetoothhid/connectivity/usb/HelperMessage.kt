package com.fnosari.bluetoothhid.connectivity.usb

/** Text lines the root helper writes on stdout. */
sealed class HelperMessage {
    data object Ok : HelperMessage()
    data class Err(val reason: String) : HelperMessage()
    data class State(val udcState: String) : HelperMessage()
    data class Ready(val keyboardNode: String, val pointerNode: String) : HelperMessage()
    data object RoleHint : HelperMessage()
    data class Fatal(val error: UsbError) : HelperMessage()

    fun format(): String = when (this) {
        Ok -> "OK"
        is Err -> "ERR $reason"
        is State -> "STATE $udcState"
        is Ready -> "READY $keyboardNode $pointerNode"
        RoleHint -> "HINT OTG"
        is Fatal -> "FATAL ${error.name}"
    }

    companion object {
        fun parse(line: String): HelperMessage? {
            if (line == "OK") return Ok
            if (line == "HINT OTG") return RoleHint
            if (line.startsWith("ERR ")) return Err(line.removePrefix("ERR "))
            if (line.startsWith("STATE ")) return State(line.removePrefix("STATE "))
            if (line.startsWith("READY ")) {
                val parts = line.removePrefix("READY ").split(" ")
                return if (parts.size == 2 && parts.all { it.isNotEmpty() }) Ready(parts[0], parts[1]) else null
            }
            if (line.startsWith("FATAL ")) {
                val e = UsbError.entries.firstOrNull { it.name == line.removePrefix("FATAL ") }
                return e?.let { Fatal(it) }
            }
            return null
        }
    }
}
