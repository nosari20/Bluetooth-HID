package com.fnosari.bluetoothhid.connectivity.usb

/**
 * Root helper's data-role watch, one [onPoll] per watcher poll.
 *
 * - Hint: once per not-configured stretch, when the gadget has not been configured
 *   for [hintAfterMs] (from READY, or from the poll it stopped being configured),
 *   whatever the role result: the other end may be a phone that has not turned host.
 * - Force device: while not configured and the Type-C port reads `[host]` (e.g. it
 *   negotiated host with another phone after we started), run [UsbGadgetScript.forceDeviceRole]
 *   again, at most every [forceGapMs].
 */
class RoleWatch(readyAt: Long, private val hintAfterMs: Long = 10_000, private val forceGapMs: Long = 5_000) {

    data class Action(val hint: Boolean = false, val forceDevice: Boolean = false)

    private var stretchStart: Long? = readyAt
    private var hinted = false
    private var lastForce: Long? = null

    fun onPoll(now: Long, configured: Boolean, hostRole: Boolean): Action {
        if (configured) {
            stretchStart = null
            hinted = false
            return Action()
        }
        val start = stretchStart ?: now.also { stretchStart = it }
        val hint = !hinted && now - start >= hintAfterMs
        if (hint) hinted = true
        val last = lastForce
        val force = hostRole && (last == null || now - last >= forceGapMs)
        if (force) lastForce = now
        return Action(hint, force)
    }
}
