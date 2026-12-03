package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TreatPolicyTest {
    private val now = 1_000_000L

    private fun reading(mmol: Double, ageMin: Int = 1, bound: Bound? = null) =
        Reading(now - ageMin * 60_000L, mmol, bound)

    private fun trend(mmolPerMin: Double, arrow: TrendArrow) =
        Trend(mmolPerMin, arrow)

    @Test fun `null or stale reading is neutral`() {
        assertEquals(TreatFocus.NEUTRAL, TreatPolicy.focus(null, null, now = now))
        assertEquals(TreatFocus.NEUTRAL, TreatPolicy.focus(reading(3.4, ageMin = 15), null, now = now))
    }

    @Test fun `low or falling toward low focuses low`() {
        assertEquals(TreatFocus.LOW, TreatPolicy.focus(reading(3.7), null, now = now))
        assertEquals(
            TreatFocus.LOW,
            TreatPolicy.focus(reading(5.0), trend(-0.18, TrendArrow.DOUBLE_DOWN), now = now),
        )
        assertEquals(
            TreatFocus.LOW,
            TreatPolicy.focus(reading(4.8), trend(-0.08, TrendArrow.DOWN_SLIGHT), now = now),
        )
    }

    @Test fun `high or rising toward high focuses high`() {
        assertEquals(TreatFocus.HIGH, TreatPolicy.focus(reading(12.0), null, now = now))
        assertEquals(TreatFocus.HIGH, TreatPolicy.focus(reading(15.5), null, now = now))
        assertEquals(
            TreatFocus.HIGH,
            TreatPolicy.focus(reading(8.5), trend(0.18, TrendArrow.DOUBLE_UP), now = now),
        )
        assertEquals(
            TreatFocus.HIGH,
            TreatPolicy.focus(reading(10.0), trend(0.12, TrendArrow.UP), now = now),
        )
    }

    @Test fun `in range and steady is neutral`() {
        assertEquals(
            TreatFocus.NEUTRAL,
            TreatPolicy.focus(reading(6.2), trend(0.01, TrendArrow.FLAT), now = now),
        )
    }

    @Test fun `waitTarget maps urgent low, low, very high, high, and returns null when stale or in range`() {
        assertEquals(null, TreatPolicy.waitTarget(null, null, now = now))
        assertEquals(null, TreatPolicy.waitTarget(reading(3.4, ageMin = 15), null, now = now))
        assertEquals(null, TreatPolicy.waitTarget(reading(6.2), trend(0.0, TrendArrow.FLAT), now = now))
        assertEquals(WaitTarget.URGENT_LOW, TreatPolicy.waitTarget(reading(2.9), null, now = now))
        assertEquals(WaitTarget.LOW, TreatPolicy.waitTarget(reading(3.6), null, now = now))
        assertEquals(WaitTarget.VERY_HIGH, TreatPolicy.waitTarget(reading(15.5), null, now = now))
        assertEquals(WaitTarget.HIGH, TreatPolicy.waitTarget(reading(11.5), null, now = now))
    }
}
