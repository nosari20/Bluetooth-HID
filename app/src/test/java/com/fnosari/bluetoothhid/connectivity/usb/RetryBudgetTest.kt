package com.fnosari.bluetoothhid.connectivity.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryBudgetTest {
    @Test fun retryBudget_allowsThreePerWindow() {
        var now = 0L; val b = RetryBudget(clock = { now })
        assertTrue(b.tryAcquire()); assertTrue(b.tryAcquire()); assertTrue(b.tryAcquire())
        assertFalse(b.tryAcquire())
        now = 60_001; assertTrue(b.tryAcquire())
    }
}
