package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighAlertTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val t0 = 1_000_000_000L

    @Test fun `HighAlertConfig normalizes bounds, snaps steps, and keeps very high above stuck high`() {
        val default = HighAlertConfig()
        assertEquals(11.1, default.stuckHighMmol, 1e-6)
        assertEquals(60, default.stuckHighMinutes)
        assertEquals(15.0, default.veryHighMmol, 1e-6)
        assertEquals(120, default.helpAfterMinutes)
        assertEquals("Above 11.1 for 60 min · Very high 15.0+", default.summary(GlucoseUnit.MMOL))
        assertEquals("Above 200 for 60 min · Very high 270+", default.summary(GlucoseUnit.MGDL))

        val clamped = HighAlertConfig(stuckHighMmol = 4.0, stuckHighMinutes = 75, veryHighMmol = 9.0, helpAfterMinutes = 999).normalized()
        assertEquals(8.0, clamped.stuckHighMmol, 1e-6)
        assertEquals(60, clamped.stuckHighMinutes)
        assertEquals(12.0, clamped.veryHighMmol, 1e-6)
        assertEquals(120, clamped.helpAfterMinutes)

        val pushedUp = HighAlertConfig(stuckHighMmol = 15.0, stuckHighMinutes = 90, veryHighMmol = 15.0, helpAfterMinutes = 60).normalized()
        assertEquals(15.0, pushedUp.stuckHighMmol, 1e-6)
        assertEquals(90, pushedUp.stuckHighMinutes)
        assertEquals(15.5, pushedUp.veryHighMmol, 1e-6)
        assertEquals(90, pushedUp.helpAfterMinutes)
        assertTrue(pushedUp.summary(GlucoseUnit.MMOL).contains("Help after 90 min"))

        val upper = HighAlertConfig(stuckHighMmol = 30.0, stuckHighMinutes = 120, veryHighMmol = 30.0).normalized()
        assertEquals(15.0, upper.stuckHighMmol, 1e-6)
        assertEquals(22.0, upper.veryHighMmol, 1e-6)
        assertFalse(upper.canIncreaseStuck())
        assertTrue(upper.canDecreaseStuck())
        assertFalse(upper.canIncreaseVeryHigh())
        assertTrue(upper.canDecreaseVeryHigh())
    }

    @Test fun `stepping stuck high pushes very high up when needed, and stepping very high respects minimum gap`() {
        var config = HighAlertConfig(stuckHighMmol = 11.5, stuckHighMinutes = 45, veryHighMmol = 12.0)
        assertFalse(config.canDecreaseVeryHigh())
        assertTrue(config.canIncreaseVeryHigh())

        config = config.stepStuck(1)
        assertEquals(12.0, config.stuckHighMmol, 1e-6)
        assertEquals(12.5, config.veryHighMmol, 1e-6)
        assertFalse(config.canDecreaseVeryHigh())

        config = config.stepVeryHigh(2)
        assertEquals(13.5, config.veryHighMmol, 1e-6)
        assertTrue(config.canDecreaseVeryHigh())

        val atMin = HighAlertConfig(stuckHighMmol = 8.0, veryHighMmol = 12.0)
        assertFalse(atMin.canDecreaseStuck())
        assertTrue(atMin.canIncreaseStuck())
        assertEquals(8.0, atMin.stepStuck(-1).stuckHighMmol, 1e-6)
        assertEquals(12.0, atMin.stepVeryHigh(-1).veryHighMmol, 1e-6)
    }

    @Test fun `aboveThresholdSince tracks continuous runs and stops at dips or signal gaps`() {
        assertNull(aboveThresholdSince(emptyList(), 10.0))
        assertNull(aboveThresholdSince(listOf(Reading(t0, 10.0)), 10.0))
        // 180 mg/dL is 9.990 mmol/L (within LINE_SLACK of 10.0) -> not above 10.0
        assertNull(aboveThresholdSince(listOf(Reading(t0, 180.0 / MGDL_PER_MMOL)), 10.0))

        val readings = listOf(
            Reading(t0, 12.0),
            Reading(t0 + 20 * min, 11.5), // > 15 min gap ends earlier run
            Reading(t0 + 30 * min, 12.2),
            Reading(t0 + 40 * min, 22.2, Bound.ABOVE),
        )
        assertEquals(t0 + 20 * min, aboveThresholdSince(readings, 10.0))

        val dipped = listOf(
            Reading(t0, 12.0),
            Reading(t0 + 5 * min, 10.0),
            Reading(t0 + 10 * min, 11.0),
        )
        assertEquals(t0 + 10 * min, aboveThresholdSince(dipped, 10.0))
    }

    @Test fun `TrendArrow isFalling matches downward arrows only`() {
        assertTrue(TrendArrow.DOWN_SLIGHT.isFalling)
        assertTrue(TrendArrow.DOWN.isFalling)
        assertTrue(TrendArrow.DOUBLE_DOWN.isFalling)
        assertFalse(TrendArrow.FLAT.isFalling)
        assertFalse(TrendArrow.UP_SLIGHT.isFalling)
        assertFalse(TrendArrow.UP.isFalling)
        assertFalse(TrendArrow.DOUBLE_UP.isFalling)
    }

    @Test fun `VeryHigh fires at threshold or sensor bound when not falling, and preserves snooze on jitter`() {
        val flat = Trend(0.0, TrendArrow.FLAT)
        val falling = Trend(-0.08, TrendArrow.DOWN_SLIGHT)

        // 270 mg/dL converts to 14.985 mmol/L, which counts as >= 15.0 within LINE_SLACK.
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0, 270.0 / MGDL_PER_MMOL), flat, acknowledgedAt = null),
        )
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0, 22.2, Bound.ABOVE), null, acknowledgedAt = null),
        )
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0, 22.3, Bound.AT_LEAST), null, acknowledgedAt = null),
        )
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0, 5.0, Bound.AT_LEAST), null, acknowledgedAt = null),
        )
        assertEquals(
            VeryHigh.Decision.FALLING,
            VeryHigh.decide(Reading(t0, 16.0), falling, acknowledgedAt = null),
        )
        assertEquals(
            VeryHigh.Decision.KEEP,
            VeryHigh.decide(Reading(t0 + 5 * min, 16.0), flat, acknowledgedAt = null, lastAlertedAt = t0),
        )
        // Ignored, it repeats every 15 minutes.
        assertEquals(
            VeryHigh.Decision.KEEP,
            VeryHigh.decide(Reading(t0 + 14 * min, 16.0), flat, acknowledgedAt = null, lastAlertedAt = t0),
        )
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0 + 15 * min, 16.0), flat, acknowledgedAt = null, lastAlertedAt = t0),
        )
        assertEquals(
            VeryHigh.Decision.SNOOZED,
            VeryHigh.decide(Reading(t0 + 59 * min, 16.0), flat, acknowledgedAt = t0),
        )
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0 + hour, 16.0), flat, acknowledgedAt = t0),
        )
        // Jitter below 15.0 but still above stuckHighMmol returns BELOW (preserves ack).
        assertEquals(
            VeryHigh.Decision.BELOW,
            VeryHigh.decide(Reading(t0 + 5 * min, 14.8), flat, acknowledgedAt = t0),
        )
        // Recovery to <= stuckHighMmol returns CLEAR.
        assertEquals(
            VeryHigh.Decision.CLEAR,
            VeryHigh.decide(Reading(t0 + 10 * min, 10.0), flat, acknowledgedAt = t0),
        )
        // Custom threshold.
        val custom = HighAlertConfig(stuckHighMmol = 11.0, veryHighMmol = 13.0)
        assertEquals(
            VeryHigh.Decision.ALERT,
            VeryHigh.decide(Reading(t0, 13.0), flat, acknowledgedAt = null, config = custom),
        )
        assertEquals(
            VeryHigh.Decision.CLEAR,
            VeryHigh.decide(Reading(t0, 11.0), flat, acknowledgedAt = t0, config = custom),
        )
    }

    @Test fun `HighAlert waits for duration, repeats every 15 minutes when ignored, keeps quiet in between, and defers to VeryHigh or falling`() {
        val flat = Trend(0.0, TrendArrow.FLAT)
        val falling = Trend(-0.08, TrendArrow.DOWN_SLIGHT)
        val highSince = t0

        // Still under 60 min -> WAITING
        assertEquals(
            HighAlert.Decision.WAITING,
            HighAlert.decide(Reading(t0 + 55 * min, 12.5), flat, highSince, null, null),
        )
        // Missing highSince -> WAITING
        assertEquals(
            HighAlert.Decision.WAITING,
            HighAlert.decide(Reading(t0 + hour, 12.5), flat, null, null, null),
        )
        // At 60 min -> ALERT
        assertEquals(
            HighAlert.Decision.ALERT,
            HighAlert.decide(Reading(t0 + hour, 12.5), flat, highSince, null, null),
        )
        assertTrue(HighAlert.isStuckHigh(Reading(t0 + hour, 12.5), flat, highSince))

        // Intermediate reading within 15 min of last alert -> KEEP
        assertEquals(
            HighAlert.Decision.KEEP,
            HighAlert.decide(Reading(t0 + hour + 10 * min, 12.8), flat, highSince, null, lastAlertedAt = t0 + hour),
        )
        // Ignored for 60 min -> ALERT again
        assertEquals(
            HighAlert.Decision.ALERT,
            HighAlert.decide(Reading(t0 + 2 * hour, 12.8), flat, highSince, null, lastAlertedAt = t0 + hour),
        )
        // Acknowledged within 60 min -> SNOOZED
        assertEquals(
            HighAlert.Decision.SNOOZED,
            HighAlert.decide(Reading(t0 + hour + 30 * min, 12.8), flat, highSince, acknowledgedAt = t0 + hour, lastAlertedAt = t0 + hour),
        )
        // Falling -> FALLING
        assertEquals(
            HighAlert.Decision.FALLING,
            HighAlert.decide(Reading(t0 + hour, 12.5), falling, highSince, null, null),
        )
        assertFalse(HighAlert.isStuckHigh(Reading(t0 + hour, 12.5), falling, highSince))

        // Reaches VeryHigh -> SUPERSEDED (preserves ack)
        assertEquals(
            HighAlert.Decision.SUPERSEDED,
            HighAlert.decide(Reading(t0 + hour, 15.0), flat, highSince, acknowledgedAt = t0 + 30 * min, lastAlertedAt = null),
        )
        assertFalse(HighAlert.isStuckHigh(Reading(t0 + hour, 15.0), flat, highSince))

        // Recovers to <= stuckHighMmol -> CLEAR
        assertEquals(
            HighAlert.Decision.CLEAR,
            HighAlert.decide(Reading(t0 + hour, 10.0), flat, highSince, acknowledgedAt = t0 + 30 * min, lastAlertedAt = null),
        )

        // Custom 30 min duration and 12.0 threshold
        val custom = HighAlertConfig(stuckHighMmol = 12.0, stuckHighMinutes = 30, veryHighMmol = 16.0)
        assertEquals(
            HighAlert.Decision.ALERT,
            HighAlert.decide(Reading(t0 + 30 * min, 12.5), flat, highSince, null, null, config = custom),
        )
    }

    @Test fun `AlertPolicy defers RISING_FAST during VeryHigh or StuckHigh, but still allows FALLING_FAST when VeryHigh is falling`() {
        val policy = AlertPolicy()
        val risingFast = Trend(0.20, TrendArrow.DOUBLE_UP)
        val fallingFast = Trend(-0.20, TrendArrow.DOUBLE_DOWN)

        // Very high and rising fast -> deferred to VeryHigh alarm
        assertNull(policy.applying(Reading(t0, 15.5), risingFast))

        // Stuck high and rising fast -> deferred to Stuck high alert
        assertNull(policy.applying(Reading(t0 + hour, 12.5), risingFast, highSince = t0))

        // High but not yet stuck high -> RISING_FAST still fires
        assertEquals(
            AlertKind.RISING_FAST,
            policy.applying(Reading(t0 + 20 * min, 12.5), risingFast, highSince = t0)?.kind,
        )

        // Very high and falling fast -> VeryHigh stays quiet, so FALLING_FAST still alerts
        assertEquals(
            AlertKind.FALLING_FAST,
            policy.applying(Reading(t0, 16.0), fallingFast)?.kind,
        )
    }

    @Test fun `snoozeOnBoost picks Very high, Stuck high, or None from showing alarms and fresh readings`() {
        val stale = 15 * min
        val config = HighAlertConfig(stuckHighMmol = 10.0, veryHighMmol = 15.0)

        // No reading and no showing alarm -> NONE
        assertEquals(
            HighAlert.BoostSnooze.NONE,
            HighAlert.snoozeOnBoost(null, veryHighShowing = false, highShowing = false, now = t0, staleMillis = stale, config = config),
        )
        // Fresh in-range reading -> NONE
        assertEquals(
            HighAlert.BoostSnooze.NONE,
            HighAlert.snoozeOnBoost(Reading(t0, 7.5), false, false, now = t0 + 5 * min, staleMillis = stale, config = config),
        )
        // Fresh Stuck high reading -> HIGH
        assertEquals(
            HighAlert.BoostSnooze.HIGH,
            HighAlert.snoozeOnBoost(Reading(t0, 12.0), false, false, now = t0 + 5 * min, staleMillis = stale, config = config),
        )
        // Fresh Very high reading -> VERY_HIGH
        assertEquals(
            HighAlert.BoostSnooze.VERY_HIGH,
            HighAlert.snoozeOnBoost(Reading(t0, 15.5), false, false, now = t0 + 5 * min, staleMillis = stale, config = config),
        )
        // Stale high reading with no showing notification -> NONE
        assertEquals(
            HighAlert.BoostSnooze.NONE,
            HighAlert.snoozeOnBoost(Reading(t0, 16.0), false, false, now = t0 + stale, staleMillis = stale, config = config),
        )
        // Showing alarm still snoozes even if reading is stale
        assertEquals(
            HighAlert.BoostSnooze.VERY_HIGH,
            HighAlert.snoozeOnBoost(Reading(t0, 16.0), veryHighShowing = true, highShowing = false, now = t0 + stale, staleMillis = stale, config = config),
        )
        assertEquals(
            HighAlert.BoostSnooze.HIGH,
            HighAlert.snoozeOnBoost(Reading(t0, 12.0), veryHighShowing = false, highShowing = true, now = t0 + stale, staleMillis = stale, config = config),
        )
    }

    @Test fun `snoozeMinutes normalizes, summarizes, and controls Boost snooze while quick snooze stays 5 min`() {
        assertEquals(60, HighAlertConfig(snoozeMinutes = 7).normalized().snoozeMinutes)
        val custom = HighAlertConfig(snoozeMinutes = 30).normalized()
        assertEquals("Above 11.1 for 60 min · Very high 15.0+ · 30 min snooze", custom.summary(GlucoseUnit.MMOL))
        assertEquals("Above 11.1 for 60 min · Very high 15.0+", HighAlertConfig().summary(GlucoseUnit.MMOL))

        val flat = Trend(0.0, TrendArrow.FLAT)
        // Quick snooze lasts 5 min on VeryHigh and HighAlert.
        assertEquals(VeryHigh.Decision.SNOOZED, VeryHigh.decide(Reading(t0 + 4 * min, 16.0), flat, null, config = custom, snoozedAt = t0))
        assertEquals(VeryHigh.Decision.ALERT, VeryHigh.decide(Reading(t0 + 5 * min, 16.0), flat, null, config = custom, snoozedAt = t0))
        assertEquals(HighAlert.Decision.SNOOZED, HighAlert.decide(Reading(t0 + hour + 4 * min, 12.0), flat, t0, null, null, config = custom, snoozedAt = t0 + hour))
        assertEquals(HighAlert.Decision.ALERT, HighAlert.decide(Reading(t0 + hour + 5 * min, 12.0), flat, t0, null, null, config = custom, snoozedAt = t0 + hour))

        // Boost snooze lasts configured 30 min.
        assertEquals(VeryHigh.Decision.SNOOZED, VeryHigh.decide(Reading(t0 + 29 * min, 16.0), flat, acknowledgedAt = t0, config = custom))
        assertEquals(VeryHigh.Decision.ALERT, VeryHigh.decide(Reading(t0 + 30 * min, 16.0), flat, acknowledgedAt = t0, config = custom))
        assertEquals(HighAlert.Decision.SNOOZED, HighAlert.decide(Reading(t0 + hour + 29 * min, 12.0), flat, t0, acknowledgedAt = t0 + hour, lastAlertedAt = null, config = custom))
        assertEquals(HighAlert.Decision.ALERT, HighAlert.decide(Reading(t0 + hour + 30 * min, 12.0), flat, t0, acknowledgedAt = t0 + hour, lastAlertedAt = null, config = custom))

        // High trend alerts defer during Boost snooze window.
        val policy = AlertPolicy()
        val risingFast = Trend(0.20, TrendArrow.DOUBLE_UP)
        assertNull(policy.evaluate(Reading(t0 + 20 * min, 6.5), risingFast, highConfig = custom, boostAt = t0))
        assertEquals(AlertKind.RISING_FAST, policy.evaluate(Reading(t0 + 30 * min, 6.5), risingFast, highConfig = custom, boostAt = t0)?.kind)
    }

    @Test fun `nextAlertStep and checkHint progress from site to tubing, insulin and ketones without advancing on swipe rebounds`() {
        assertEquals(1, HighAlert.nextAlertStep(currentStep = 0, keepStep = false))
        assertEquals(1, HighAlert.nextAlertStep(currentStep = 0, keepStep = true))
        assertEquals(1, HighAlert.nextAlertStep(currentStep = 1, keepStep = true))
        assertEquals(2, HighAlert.nextAlertStep(currentStep = 1, keepStep = false))
        assertEquals(2, HighAlert.nextAlertStep(currentStep = 2, keepStep = false))
        assertEquals(2, HighAlert.nextAlertStep(currentStep = 2, keepStep = true))

        assertEquals("Check your site.", HighAlert.checkHint(1, veryHigh = false))
        assertEquals("Check your site and ketones.", HighAlert.checkHint(1, veryHigh = true))
        assertEquals("Check your tubing, insulin and ketones.", HighAlert.checkHint(2, veryHigh = false))
        assertEquals("Check your tubing, insulin and ketones.", HighAlert.checkHint(2, veryHigh = true))
    }

    @Test fun `isHelpOnly is false up to helpAfterMinutes and true past it`() {
        assertFalse(HighAlert.isHelpOnly(0L))
        assertFalse(HighAlert.isHelpOnly(60L))
        assertFalse(HighAlert.isHelpOnly(120L))
        assertTrue(HighAlert.isHelpOnly(121L))
        assertTrue(HighAlert.isHelpOnly(180L))

        val custom = HighAlertConfig(helpAfterMinutes = 180)
        assertFalse(HighAlert.isHelpOnly(180L, custom))
        assertTrue(HighAlert.isHelpOnly(181L, custom))
    }

    @Test fun `Wait quiets Stuck high for the configured high snooze regardless of swipe snooze`() {
        val highSince = t0
        val config = HighAlertConfig(snoozeMinutes = 30)
        assertEquals(
            HighAlert.Decision.SNOOZED,
            HighAlert.decide(
                Reading(t0 + 89 * min, 12.0),
                Trend(0.0, TrendArrow.FLAT),
                highSince = highSince,
                acknowledgedAt = null,
                lastAlertedAt = null,
                config = config,
                buttonSnoozedAt = t0 + 60 * min,
                quickSnoozeMillis = 0L,
            ),
        )
        assertEquals(
            HighAlert.Decision.ALERT,
            HighAlert.decide(
                Reading(t0 + 90 * min, 12.0),
                Trend(0.0, TrendArrow.FLAT),
                highSince = highSince,
                acknowledgedAt = null,
                lastAlertedAt = null,
                config = config,
                buttonSnoozedAt = t0 + 60 * min,
                quickSnoozeMillis = 0L,
            ),
        )
    }

    @Test fun `shouldLoop is false before 3 hours and true at 3 hours and beyond`() {
        assertFalse(HighAlert.shouldLoop(60))
        assertFalse(HighAlert.shouldLoop(179))
        assertTrue(HighAlert.shouldLoop(180))
        assertTrue(HighAlert.shouldLoop(240))
    }

    @Test fun `acting quiets highs for the high snooze until the high is 3 hours old, then 15 minutes`() {
        val since = 1_000_000_000_000L
        val config = HighAlertConfig()
        val hour = 60 * 60_000L
        // Acting 2 h 59 min into a high: the full hour, even past the 3-hour mark.
        val early = since + 179 * 60_000L
        assertEquals(60, HighTiming.actedSnoozeMinutes(since, early, config))
        assertTrue(HighTiming.actedQuiets(early, since, early + hour - 1, config))
        assertFalse(HighTiming.actedQuiets(early, since, early + hour, config))
        // Acting at 3 h or later: 15 minutes.
        val late = since + 180 * 60_000L
        assertEquals(15, HighTiming.actedSnoozeMinutes(since, late, config))
        assertTrue(HighTiming.actedQuiets(late, since, late + 15 * 60_000L - 1, config))
        assertFalse(HighTiming.actedQuiets(late, since, late + 15 * 60_000L, config))
        // A shorter configured high snooze isn't lengthened; no high start means the high snooze.
        assertEquals(15, HighTiming.actedSnoozeMinutes(since, late, config.copy(snoozeMinutes = 15)))
        assertEquals(60, HighTiming.actedSnoozeMinutes(null, late, config))
        assertFalse(HighTiming.actedQuiets(null, since, late, config))
    }

    @Test fun `ignored very high and stuck high alarms repeat every 15 minutes`() {
        val start = 1_000_000_000_000L
        val config = HighAlertConfig()
        val alerted = start + 60 * 60_000L
        val veryHigh = Reading(alerted, 16.0)
        assertEquals(VeryHigh.Decision.KEEP, VeryHigh.decide(veryHigh, null, null, alerted, config, now = alerted + 14 * 60_000L, highSince = start))
        assertEquals(VeryHigh.Decision.ALERT, VeryHigh.decide(veryHigh, null, null, alerted, config, now = alerted + 15 * 60_000L, highSince = start))
        val stuck = Reading(alerted, 12.0)
        assertEquals(HighAlert.Decision.KEEP, HighAlert.decide(stuck, null, start, null, alerted, config, now = alerted + 14 * 60_000L))
        assertEquals(HighAlert.Decision.ALERT, HighAlert.decide(stuck, null, start, null, alerted, config, now = alerted + 15 * 60_000L))
        // Wait after 3 h of high quiets Very high for 15 minutes only.
        val acted = start + 200 * 60_000L
        assertEquals(VeryHigh.Decision.SNOOZED, VeryHigh.decide(veryHigh, null, acted, null, config, now = acted + 14 * 60_000L, highSince = start))
        assertEquals(VeryHigh.Decision.ALERT, VeryHigh.decide(veryHigh, null, acted, null, config, now = acted + 15 * 60_000L, highSince = start))
    }

    @Test fun `minutesText says hours when whole`() {
        assertEquals("15 min", minutesText(15))
        assertEquals("1 h", minutesText(60))
        assertEquals("90 min", minutesText(90))
        assertEquals("2 h", minutesText(120))
    }

    @Test fun `the quiet length chosen when the user acted stands even if the high run restarts`() {
        val start = 1_000_000_000_000L
        val config = HighAlertConfig()
        val acted = start + 200 * 60_000L // 3 h 20 min into a high: 15 min
        val reading = Reading(acted + 20 * 60_000L, 16.0)
        // After a gap the run restarts, so working it out again would say an hour; the 15 chosen stands.
        val restarted = acted + 10 * 60_000L
        assertEquals(VeryHigh.Decision.ALERT, VeryHigh.decide(reading, null, acted, null, config, now = reading.timeMillis, highSince = restarted, acknowledgedMinutes = 15))
        assertEquals(VeryHigh.Decision.SNOOZED, VeryHigh.decide(reading, null, acted, null, config, now = acted + 14 * 60_000L, highSince = restarted, acknowledgedMinutes = 15))
        val stuck = Reading(acted + 20 * 60_000L, 12.0)
        assertEquals(
            HighAlert.Decision.ALERT,
            HighAlert.decide(stuck, null, start, null, null, config, now = stuck.timeMillis, buttonSnoozedAt = acted, buttonSnoozedMinutes = 15),
        )
        assertEquals(
            HighAlert.Decision.SNOOZED,
            HighAlert.decide(stuck, null, start, acted, null, config, now = acted + 59 * 60_000L, acknowledgedMinutes = 60),
        )
    }
}
