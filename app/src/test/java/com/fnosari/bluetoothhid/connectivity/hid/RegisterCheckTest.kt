package com.fnosari.bluetoothhid.connectivity.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegisterCheckTest {

    @Test fun registerAppTrue_neverAFailure() =
        assertFalse(RegisterCheck.failedAfterWait(returned = true, registeredSince = false, closed = false, sameAttempt = true))

    @Test fun falseButRegisteredCallbackCame_notAFailure() =
        // Android 13: registerApp() returns false, then onAppStatusChanged(registered = true)
        assertFalse(RegisterCheck.failedAfterWait(returned = false, registeredSince = true, closed = false, sameAttempt = true))

    @Test fun falseAndNoCallback_failure() =
        assertTrue(RegisterCheck.failedAfterWait(returned = false, registeredSince = false, closed = false, sameAttempt = true))

    @Test fun closedMeanwhile_notReported() =
        assertFalse(RegisterCheck.failedAfterWait(returned = false, registeredSince = false, closed = true, sameAttempt = true))

    @Test fun staleAttempt_notReported() =
        // close() + open() during the wait: the old attempt's timeout must not fail the new one
        assertFalse(RegisterCheck.failedAfterWait(returned = false, registeredSince = false, closed = false, sameAttempt = false))

    @Test fun waitIsAFewSeconds() = assertEquals(3_000L, RegisterCheck.WAIT_MS)
}
