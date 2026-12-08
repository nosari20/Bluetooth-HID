package com.fnosari.bluetoothhid.connectivity.usb

/** Allows at most [max] acquisitions per sliding [windowMs] window. */
class RetryBudget(
    private val max: Int = 3,
    private val windowMs: Long = 60_000,
    private val clock: () -> Long,
) {
    private val stamps = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        while (stamps.isNotEmpty() && now - stamps.first() > windowMs) stamps.removeFirst()
        if (stamps.size >= max) return false
        stamps.addLast(now)
        return true
    }
}
