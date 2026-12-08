package com.fnosari.bluetoothhid.connectivity.usb

import org.junit.Assert.assertEquals
import org.junit.Test

class RoleWatchTest {

    private val none = RoleWatch.Action()
    private val hint = RoleWatch.Action(hint = true)
    private val force = RoleWatch.Action(forceDevice = true)

    private fun watch() = RoleWatch(readyAt = 0, hintAfterMs = 10_000, forceGapMs = 5_000)

    @Test fun notConfigured10sAfterReady_hintsOnce_whateverTheRole() {
        val w = watch()
        assertEquals(none, w.onPoll(9_999, configured = false, hostRole = false))
        assertEquals(hint, w.onPoll(10_000, configured = false, hostRole = false))
        assertEquals(none, w.onPoll(10_500, configured = false, hostRole = false))
        assertEquals(none, w.onPoll(60_000, configured = false, hostRole = false))
    }

    @Test fun configuredBefore10s_noHint() {
        val w = watch()
        assertEquals(none, w.onPoll(5_000, configured = true, hostRole = false))
        assertEquals(none, w.onPoll(10_000, configured = true, hostRole = false))
    }

    @Test fun newNotConfiguredStretch_hintsAgainAfter10s() {
        val w = watch()
        assertEquals(hint, w.onPoll(10_000, configured = false, hostRole = false))
        assertEquals(none, w.onPoll(11_000, configured = true, hostRole = false))
        assertEquals(none, w.onPoll(12_000, configured = false, hostRole = false))   // stretch starts
        assertEquals(none, w.onPoll(21_999, configured = false, hostRole = false))
        assertEquals(hint, w.onPoll(22_000, configured = false, hostRole = false))
    }

    @Test fun hostRoleWhileNotConfigured_forcesDevice_spacedByGap() {
        val w = watch()
        assertEquals(force, w.onPoll(500, configured = false, hostRole = true))
        assertEquals(none, w.onPoll(1_000, configured = false, hostRole = true))
        assertEquals(none, w.onPoll(5_499, configured = false, hostRole = true))
        assertEquals(force, w.onPoll(5_500, configured = false, hostRole = true))
    }

    @Test fun hostRoleWhileConfigured_leftAlone() {
        val w = watch()
        assertEquals(none, w.onPoll(500, configured = true, hostRole = true))
    }

    @Test fun hintAndForceTogether() {
        val w = watch()
        assertEquals(RoleWatch.Action(hint = true, forceDevice = true),
            w.onPoll(10_000, configured = false, hostRole = true))
    }
}
