package com.fnosari.bluetoothhid.connectivity.usb

/**
 * Decides when the root helper re-runs gadget setup after our config links vanish:
 * only once they are missing on [misses] consecutive polls (the HAL may be mid-change),
 * and at least [minGapMs] after the previous attempt. The retry budget is applied on top.
 */
class ReSetupPacer(private val misses: Int = 2, private val minGapMs: Long = 5_000) {
    private var missCount = 0
    private var lastAttempt: Long? = null

    /** One watcher poll; true means "re-run setup now" (recorded as an attempt). */
    fun onPoll(linksPresent: Boolean, now: Long): Boolean {
        if (linksPresent) {
            missCount = 0
            return false
        }
        missCount++
        if (missCount < misses) return false
        val last = lastAttempt
        if (last != null && now - last < minGapMs) return false
        lastAttempt = now
        return true
    }
}
