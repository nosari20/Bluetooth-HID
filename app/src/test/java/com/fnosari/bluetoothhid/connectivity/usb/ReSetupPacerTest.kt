package com.fnosari.bluetoothhid.connectivity.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReSetupPacerTest {

    private val pacer = ReSetupPacer(misses = 2, minGapMs = 5_000)

    @Test fun linksPresent_neverAttempts() {
        repeat(10) { assertFalse(pacer.onPoll(linksPresent = true, now = it * 500L)) }
    }

    @Test fun singleMiss_waits_secondConsecutiveMiss_attempts() {
        assertFalse(pacer.onPoll(false, 0))
        assertTrue(pacer.onPoll(false, 500))
    }

    @Test fun missInterruptedByPresent_resetsCount() {
        assertFalse(pacer.onPoll(false, 0))
        assertFalse(pacer.onPoll(true, 500))
        assertFalse(pacer.onPoll(false, 1_000))
        assertTrue(pacer.onPoll(false, 1_500))
    }

    @Test fun attemptsSpacedByMinGap() {
        assertFalse(pacer.onPoll(false, 0))
        assertTrue(pacer.onPoll(false, 500))
        assertFalse(pacer.onPoll(false, 1_000))
        assertFalse(pacer.onPoll(false, 5_499))
        assertTrue(pacer.onPoll(false, 5_500))
        assertFalse(pacer.onPoll(false, 6_000))
    }

    @Test fun gapAppliesAcrossRecovery() {
        assertFalse(pacer.onPoll(false, 0))
        assertTrue(pacer.onPoll(false, 500))
        assertFalse(pacer.onPoll(true, 1_000))
        assertFalse(pacer.onPoll(false, 1_500))
        assertFalse(pacer.onPoll(false, 2_000))   // 2 misses, but < 5 s since last attempt
        assertTrue(pacer.onPoll(false, 5_500))
    }
}
