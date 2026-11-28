package app.steadmo.core

import app.steadmo.core.LowAlert.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowAlertTest {
    private val min = 60_000L

    private fun trend(rate: Double) = Trend(rate, TrendArrow.forRate(rate))

    @Test fun `alerts below 3_9 when not urgent, and clears at or above 3_9`() {
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(0, 3.4), trend(0.0), null, null, null))
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(0, 3.4), null, null, null, null))
        assertEquals(Decision.CLEAR, LowAlert.decide(Reading(0, 3.9), trend(0.0), null, null, null))
        assertEquals(Decision.CLEAR, LowAlert.decide(Reading(0, 5.0), trend(0.0), null, null, null))
    }

    @Test fun `is superseded when UrgentLow applies`() {
        assertEquals(Decision.SUPERSEDED, LowAlert.decide(Reading(0, 2.8), trend(0.0), null, null, null))
        assertEquals(Decision.SUPERSEDED, LowAlert.decide(Reading(0, 2.2, Bound.BELOW), null, null, null, null))
        assertEquals(Decision.SUPERSEDED, LowAlert.decide(Reading(0, 3.5), trend(-0.06), null, null, null))
    }

    @Test fun `keeps quiet for 15 minutes after alerting, then alerts again if ignored`() {
        assertEquals(Decision.KEEP, LowAlert.decide(Reading(5 * min, 3.4), trend(0.0), null, lastAlertedAt = 0, treatedAt = null))
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(15 * min, 3.4), trend(0.0), null, lastAlertedAt = 0, treatedAt = null))
    }

    @Test fun `OK or Treated snoozes Low for 15 minutes`() {
        assertEquals(Decision.SNOOZED, LowAlert.decide(Reading(10 * min, 3.4), trend(0.0), acknowledgedAt = 0, lastAlertedAt = null, treatedAt = null))
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(15 * min, 3.4), trend(0.0), acknowledgedAt = 0, lastAlertedAt = null, treatedAt = null))
        assertEquals(Decision.SNOOZED, LowAlert.decide(Reading(10 * min, 3.4), trend(0.0), acknowledgedAt = null, lastAlertedAt = null, treatedAt = 0))
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(15 * min, 3.4), trend(0.0), acknowledgedAt = null, lastAlertedAt = null, treatedAt = 0))
    }

    @Test fun `stays quiet after Treated while visibly rising, but alerts if untreated or stalled`() {
        assertEquals(Decision.RECOVERING, LowAlert.decide(Reading(15 * min, 3.5), trend(0.07), null, null, treatedAt = 0))
        assertEquals(Decision.RECOVERING, LowAlert.decide(Reading(30 * min, 3.6), trend(0.12), null, null, treatedAt = 0))
        // Untreated rising low still alerts.
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(15 * min, 3.5), trend(0.07), null, null, treatedAt = null))
        // Stalled flat after 15 min alerts again.
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(20 * min, 3.5), trend(0.0), null, null, treatedAt = 0))
        // After the 45-minute hold window, even a rising low alerts again.
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(45 * min, 3.5), trend(0.07), null, null, treatedAt = 0))
    }

    @Test fun `LowAlertConfig enforces safe bounds, 0_3 gap, and never silently lowers urgent low`() {
        val defaults = LowAlertConfig()
        assertEquals(3.9, defaults.lowMmol, 1e-6)
        assertEquals(3.0, defaults.urgentLowMmol, 1e-6)
        assertEquals("Below 3.9 · Urgent below 3.0", defaults.summary(GlucoseUnit.MMOL))
        assertEquals("Below 70 · Urgent below 54", defaults.summary(GlucoseUnit.MGDL))

        // Clamp below minimums (urgent min 2.8, low min 3.3).
        val belowMin = LowAlertConfig(lowMmol = 2.0, urgentLowMmol = 2.0).normalized()
        assertEquals(2.8, belowMin.urgentLowMmol, 1e-6)
        assertEquals(3.3, belowMin.lowMmol, 1e-6)
        assertFalse(belowMin.canDecreaseUrgent())
        assertTrue(belowMin.canIncreaseUrgent())
        assertFalse(belowMin.canDecreaseLow())
        assertTrue(belowMin.canIncreaseLow())
        assertEquals(2.8, belowMin.stepUrgent(-1).urgentLowMmol, 1e-6)
        assertEquals(3.3, belowMin.stepLow(-1).lowMmol, 1e-6)

        // Clamp above maximums (urgent max 4.0, low max 5.5).
        val aboveMax = LowAlertConfig(lowMmol = 9.0, urgentLowMmol = 6.0).normalized()
        assertEquals(4.0, aboveMax.urgentLowMmol, 1e-6)
        assertEquals(5.5, aboveMax.lowMmol, 1e-6)
        assertFalse(aboveMax.canIncreaseUrgent())
        assertTrue(aboveMax.canDecreaseUrgent())
        assertFalse(aboveMax.canIncreaseLow())
        assertTrue(aboveMax.canDecreaseLow())

        // Raising urgent pushes low up to keep >= 0.3 separation; lowering low stops at the gap.
        val tight = LowAlertConfig(lowMmol = 3.9, urgentLowMmol = 3.6)
        assertFalse(tight.canDecreaseLow())
        assertEquals(3.9, tight.stepLow(-1).lowMmol, 1e-6)
        assertEquals(3.6, tight.stepLow(-1).urgentLowMmol, 1e-6)

        val raised = tight.stepUrgent(1)
        assertEquals(3.7, raised.urgentLowMmol, 1e-6)
        assertEquals(4.0, raised.lowMmol, 1e-6)
    }

    @Test fun `custom LowAlertConfig drives LowAlert, UrgentLow, AlertPolicy, and Treatment recheck`() {
        val custom = LowAlertConfig(lowMmol = 4.5, urgentLowMmol = 3.4)

        // Low triggers below 4.5, clears at 4.5.
        assertEquals(Decision.ALERT, LowAlert.decide(Reading(0, 4.2), trend(0.0), null, null, null, config = custom))
        assertEquals(Decision.CLEAR, LowAlert.decide(Reading(0, 4.5), trend(0.0), null, null, null, config = custom))

        // Urgent low triggers below 3.4 or at/below 4.5 heading below 3.4 within 20 min.
        assertEquals(UrgentLow.Decision.ALERT, UrgentLow.decide(Reading(0, 3.3), null, trend(0.0), config = custom))
        assertEquals(Decision.SUPERSEDED, LowAlert.decide(Reading(0, 3.3), trend(0.0), null, null, null, config = custom))
        assertEquals(10, UrgentLow.minutesUntil(Reading(0, 4.4), trend(-0.10), custom))
        assertTrue(UrgentLow.isUrgent(Reading(0, 4.4), trend(-0.10), custom))

        // AlertPolicy projects LOW_SOON against custom lowMmol (4.5) and defers when custom UrgentLow applies.
        val policy = AlertPolicy()
        val lowSoon = policy.applying(Reading(0, 5.2), trend(-0.10), lowConfig = custom)
        assertEquals(AlertKind.LOW_SOON, lowSoon?.kind)
        assertTrue(lowSoon!!.text.contains("Heading below 4.5"))
        assertNull(policy.applying(Reading(0, 4.4), trend(-0.10), lowConfig = custom))

        // Treatment.recheck uses custom thresholds.
        assertEquals(
            Treatment.RecheckOutcome.URGENT_LOW,
            Treatment.recheck(Reading(0, 3.3), trend(0.0), 15 * min, 0, 20 * min, custom),
        )
        assertEquals(
            Treatment.RecheckOutcome.LOW,
            Treatment.recheck(Reading(0, 4.2), trend(0.0), 15 * min, 0, 20 * min, custom),
        )
        assertEquals(
            Treatment.RecheckOutcome.RECOVERED,
            Treatment.recheck(Reading(0, 4.5), trend(0.0), 15 * min, 0, 20 * min, custom),
        )
    }

    @Test fun `snoozeMinutes normalizes, summarizes, and controls acted snooze while quick snooze stays 5 min`() {
        assertEquals(15, LowAlertConfig(snoozeMinutes = 99).normalized().snoozeMinutes)
        val custom = LowAlertConfig(snoozeMinutes = 20).normalized()
        assertEquals("Below 3.9 · Urgent below 3.0 · 20 min snooze", custom.summary(GlucoseUnit.MMOL))
        assertEquals("Below 3.9 · Urgent below 3.0", LowAlertConfig().summary(GlucoseUnit.MMOL))

        // Quick snooze lasts 5 min regardless of configured acted snooze.
        assertEquals(
            LowAlert.Decision.SNOOZED,
            LowAlert.decide(Reading(4 * min, 3.5), null, null, null, null, config = custom, snoozedAt = 0),
        )
        assertEquals(
            LowAlert.Decision.ALERT,
            LowAlert.decide(Reading(5 * min, 3.5), null, null, null, null, config = custom, snoozedAt = 0),
        )
        // Acted snooze (Ease-off or Treated) lasts configured 20 min.
        assertEquals(
            LowAlert.Decision.SNOOZED,
            LowAlert.decide(Reading(19 * min, 3.5), null, acknowledgedAt = 0, lastAlertedAt = null, treatedAt = null, config = custom),
        )
        assertEquals(
            LowAlert.Decision.ALERT,
            LowAlert.decide(Reading(20 * min, 3.5), null, acknowledgedAt = 0, lastAlertedAt = null, treatedAt = null, config = custom),
        )
        // Trend alerts defer during Ease-off or Treated snooze window.
        val policy = AlertPolicy()
        assertNull(policy.evaluate(Reading(10 * min, 4.6), trend(-0.10), lowConfig = custom, easeOffAt = 0))
        assertNull(policy.evaluate(Reading(10 * min, 4.6), trend(-0.10), lowConfig = custom, treatedAt = 0))
        assertEquals(AlertKind.LOW_SOON, policy.evaluate(Reading(20 * min, 4.6), trend(-0.10), lowConfig = custom, easeOffAt = 0)?.kind)
    }

    @Test fun `snoozeOnEaseOff detects showing Low alarm or fresh low reading`() {
        assertTrue(LowAlert.snoozeOnEaseOff(null, lowShowing = true, now = 10 * min, staleMillis = 15 * min))
        assertTrue(LowAlert.snoozeOnEaseOff(Reading(5 * min, 3.5), lowShowing = false, now = 10 * min, staleMillis = 15 * min))
        assertFalse(LowAlert.snoozeOnEaseOff(Reading(5 * min, 5.5), lowShowing = false, now = 10 * min, staleMillis = 15 * min))
        assertFalse(LowAlert.snoozeOnEaseOff(Reading(0, 3.5), lowShowing = false, now = 20 * min, staleMillis = 15 * min))
    }
}
