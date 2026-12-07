package com.creole.translator.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AdRetryBackoffTest {
    @Test fun firstRetryWaitsFiveSeconds() = assertEquals(5_000L, AdRetryBackoff.delayForAttempt(1))
    @Test fun backoffDoubles() {
        assertEquals(10_000L, AdRetryBackoff.delayForAttempt(2))
        assertEquals(20_000L, AdRetryBackoff.delayForAttempt(3))
        assertEquals(40_000L, AdRetryBackoff.delayForAttempt(4))
    }
    @Test fun backoffCapsAtSixtySeconds() {
        assertEquals(60_000L, AdRetryBackoff.delayForAttempt(5))
        assertEquals(60_000L, AdRetryBackoff.delayForAttempt(6))
        assertEquals(60_000L, AdRetryBackoff.delayForAttempt(100))
    }
    @Test fun attemptBelowOneGetsBaseDelay() {
        assertEquals(5_000L, AdRetryBackoff.delayForAttempt(0))
        assertEquals(5_000L, AdRetryBackoff.delayForAttempt(-3))
    }
}
