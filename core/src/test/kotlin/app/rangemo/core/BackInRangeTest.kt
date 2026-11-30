package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BackInRangeTest {
    private val min = 60_000L
    private fun trend(rate: Double) = Trend(rate, TrendArrow.forRate(rate))
    private val low = LOW_MMOL

    @Test fun `back at Low and steady after a low says so`() {
        assertEquals(BackInRange.Decision.NOTIFY, BackInRange.decide(Reading(10 * min, 4.2), trend(0.0), 5 * min, low))
        assertEquals(BackInRange.Decision.NOTIFY, BackInRange.decide(Reading(10 * min, low), trend(0.1), 5 * min, low))
    }

    @Test fun `still low, or in range but falling, waits`() {
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 3.6), trend(0.1), 5 * min, low))
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 4.2), trend(-0.07), 5 * min, low))
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 4.2), null, 5 * min, low))
    }

    @Test fun `no low alarmed or treated, nothing to say`() {
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 5.0), trend(0.0), null, low))
    }

    @Test fun `a low over an hour before is forgotten, not announced`() {
        assertEquals(BackInRange.Decision.NOTIFY, BackInRange.decide(Reading(65 * min, 5.0), trend(0.0), 5 * min, low))
        assertEquals(BackInRange.Decision.FORGET, BackInRange.decide(Reading(66 * min, 5.0), trend(0.0), 5 * min, low))
    }

    @Test fun `the reading that sounded the alarm is no recovery`() {
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 3.9), trend(-0.05), 10 * min, low))
        assertEquals(BackInRange.Decision.NOTIFY, BackInRange.decide(Reading(15 * min, 4.1), trend(0.0), 10 * min, low))
    }

    @Test fun `the configured Low threshold counts`() {
        assertEquals(BackInRange.Decision.NONE, BackInRange.decide(Reading(10 * min, 4.2), trend(0.0), 5 * min, 4.5))
    }
}
