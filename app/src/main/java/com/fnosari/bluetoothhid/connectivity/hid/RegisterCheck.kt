package com.fnosari.bluetoothhid.connectivity.hid

/**
 * `BluetoothHidDevice.registerApp()`'s return value is not reliable: on Android 13
 * (seen on LineageOS 20) it returns false although the app then registers and
 * `onAppStatusChanged(registered = true)` follows. The callback is the real answer,
 * so a false return only becomes an error if no registration arrives within [WAIT_MS].
 */
object RegisterCheck {

    const val WAIT_MS = 3_000L

    /**
     * After waiting [WAIT_MS]: is registration a failure to report?
     * [returned] = registerApp()'s value, [registeredSince] = a registered=true callback
     * arrived meanwhile, [closed] = the device was closed meanwhile, [sameAttempt] = no
     * newer registration attempt started meanwhile.
     */
    fun failedAfterWait(returned: Boolean, registeredSince: Boolean, closed: Boolean, sameAttempt: Boolean): Boolean =
        !returned && !registeredSince && !closed && sameAttempt
}
