package app.steadmo.core

import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelyInsightsTest {
    private val utc = ZoneOffset.UTC
    private val min = 60_000L

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, utc).toInstant().toEpochMilli()

    @Test fun `surfaces recurring morning lows after recovery and ignores single low`() {
        val tueLow = Reading(at(17, 9, 0), 3.4)
        val singleRecovered = listOf(tueLow, Reading(at(17, 9, 30), 5.6))
        assertNull(TimelyInsights.evaluate(singleRecovered, at(17, 9, 30), utc))

        val thuLow = Reading(at(19, 9, 0), 3.5)
        val thuRecovered = listOf(tueLow, thuLow, Reading(at(19, 9, 30), 5.8))
        val insight = TimelyInsights.evaluate(thuRecovered, at(19, 9, 30), utc)
        assertNotNull(insight)
        assertEquals(TimelyInsightKind.MORNING_LOWS, insight!!.kind)
        assertEquals("Morning lows", insight.title)
        assertEquals("Insight · Morning lows", TimelyInsights.notificationTitle(insight))
        assertTrue(insight.detail.contains("Tue and Thu"))
        assertTrue(TimelyInsights.notificationBody(insight).contains("diabetes care team"))
    }

    @Test fun `does not trigger during active low, high, fast trend, stale reading, or quiet hours`() {
        val readings = listOf(
            Reading(at(17, 9, 0), 3.4),
            Reading(at(19, 9, 0), 3.5),
            Reading(at(19, 9, 30), 5.8),
        )
        // Still low
        assertNull(TimelyInsights.evaluate(readings.dropLast(1), at(19, 9, 5), utc))
        // Stale
        assertNull(TimelyInsights.evaluate(readings, at(19, 10, 0), utc))
        // Fast falling trend even while currently in range
        val fallingFast = Trend(mmolPerMinute = -0.18, arrow = TrendArrow.DOUBLE_DOWN)
        assertNull(TimelyInsights.evaluate(readings, at(19, 9, 30), utc, trend = fallingFast))
        // Heading to low soon
        val headingLow = Trend(mmolPerMinute = -0.09, arrow = TrendArrow.DOWN)
        val nearLow = listOf(Reading(at(17, 9, 0), 3.4), Reading(at(19, 9, 0), 3.5), Reading(at(19, 9, 30), 4.0))
        assertNull(TimelyInsights.evaluate(nearLow, at(19, 9, 30), utc, trend = headingLow))
        // Heading to HIGH_MMOL (10.0) soon even when stuckHighMmol is raised to 12.0
        val headingHigh = Trend(mmolPerMinute = 0.12, arrow = TrendArrow.UP)
        val nearHigh = listOf(Reading(at(17, 9, 0), 3.4), Reading(at(19, 9, 0), 3.5), Reading(at(19, 9, 30), 9.0))
        assertNull(
            TimelyInsights.evaluate(
                nearHigh,
                at(19, 9, 30),
                utc,
                highConfig = HighAlertConfig(stuckHighMmol = 12.0),
                trend = headingHigh,
            ),
        )
        // Respects custom low/high config bounds
        assertNull(TimelyInsights.evaluate(readings, at(19, 9, 30), utc, lowConfig = LowAlertConfig(lowMmol = 6.0)))
        // Overnight quiet hours (22:00–07:59)
        val lateNight = listOf(
            Reading(at(17, 21, 30), 3.4),
            Reading(at(19, 21, 30), 3.5),
            Reading(at(19, 22, 15), 5.6),
        )
        assertNull(TimelyInsights.evaluate(lateNight, at(19, 22, 15), utc))
        val earlyMorning = listOf(
            Reading(at(17, 3, 0), 3.3),
            Reading(at(19, 3, 0), 3.2),
            Reading(at(19, 7, 30), 5.5),
        )
        assertNull(TimelyInsights.evaluate(earlyMorning, at(19, 7, 30), utc))
    }

    @Test fun `surfaces overnight lows calmly at 08_00 and distinguishes sensor compression dips`() {
        // Two nights of sustained overnight lows surface at 08:00.
        val overnightReadings = listOf(
            Reading(at(17, 2, 0), 3.3),
            Reading(at(17, 2, 30), 3.2),
            Reading(at(19, 2, 0), 3.4),
            Reading(at(19, 2, 30), 3.3),
            Reading(at(19, 8, 5), 6.0),
        )
        val insight = TimelyInsights.evaluate(overnightReadings, at(19, 8, 5), utc)
        assertEquals(TimelyInsightKind.OVERNIGHT_LOWS, insight?.kind)

        // Two nights of brief compression dips surface OVERNIGHT_COMPRESSION at 08:00.
        val compression = listOf(
            Reading(at(17, 2, 0), 6.2),
            Reading(at(17, 2, 10), 3.4),
            Reading(at(17, 2, 20), 6.1),
            Reading(at(19, 2, 0), 6.4),
            Reading(at(19, 2, 10), 3.5),
            Reading(at(19, 2, 20), 6.3),
            Reading(at(19, 8, 5), 6.0),
        )
        val compInsight = TimelyInsights.evaluate(compression, at(19, 8, 5), utc)
        assertEquals(TimelyInsightKind.OVERNIGHT_COMPRESSION, compInsight?.kind)
        assertEquals(WeeklyReport.IssueSeverity.INFO, compInsight?.severity)
    }

    @Test fun `detects recurring urgent lows, rebound highs, sustained highs, and 3-day period highs`() {
        // 1. Recurring urgent lows (2+ episodes, not 1)
        val oneUrgent = listOf(Reading(at(19, 10, 0), 2.7), Reading(at(19, 10, 30), 5.5))
        assertNull(TimelyInsights.evaluate(oneUrgent, at(19, 10, 30), utc))

        val twoUrgent = listOf(
            Reading(at(17, 13, 0), 2.6),
            Reading(at(19, 13, 0), 2.7),
            Reading(at(19, 13, 30), 5.8),
        )
        val urgentInsight = TimelyInsights.evaluate(twoUrgent, at(19, 13, 30), utc, unit = GlucoseUnit.MMOL)
        assertEquals(TimelyInsightKind.URGENT_LOWS, urgentInsight?.kind)
        assertEquals(WeeklyReport.IssueSeverity.HIGH, urgentInsight?.severity)
        assertTrue(urgentInsight!!.detail.contains("2.6 mmol/L"))

        // 2. Rebound highs after treating lows (2+ episodes)
        val t1 = at(17, 14, 0)
        val t2 = at(19, 14, 0)
        val reboundReadings = listOf(
            Reading(t1, 3.5),
            Reading(t1 + 45 * min, 11.2),
            Reading(t2, 3.4),
            Reading(t2 + 45 * min, 11.5),
            Reading(t2 + 120 * min, 7.2),
        )
        val reboundInsight = TimelyInsights.evaluate(
            reboundReadings,
            t2 + 120 * min,
            utc,
            treatments = listOf(t1, t2),
            // Suppress afternoon lows so rebound high wins cleanly.
            lastShownByKind = mapOf(TimelyInsightKind.AFTERNOON_LOWS to t2 + 120 * min),
        )
        assertEquals(TimelyInsightKind.REBOUND_HIGHS, reboundInsight?.kind)

        // 3. Sustained 3h highs (2+ episodes)
        fun highRun(day: Int, startHour: Int): List<Reading> =
            (0..36).map { i -> Reading(at(day, startHour, 0) + i * 5 * min, 11.8) }
        val sustainedReadings = highRun(17, 10) + highRun(19, 10) + Reading(at(19, 14, 0), 7.5)
        val sustainedInsight = TimelyInsights.evaluate(sustainedReadings, at(19, 14, 0), utc)
        assertEquals(TimelyInsightKind.SUSTAINED_HIGHS, sustainedInsight?.kind)

        // 4. Recurring 3-day evening highs (2 days is not enough, 3 days triggers)
        val twoEvenings = listOf(
            Reading(at(17, 19, 0), 11.5),
            Reading(at(18, 19, 0), 11.2),
            Reading(at(18, 20, 0), 7.5),
        )
        assertNull(TimelyInsights.evaluate(twoEvenings, at(18, 20, 0), utc))

        val threeEvenings = twoEvenings + listOf(
            Reading(at(19, 19, 0), 11.6),
            Reading(at(19, 20, 0), 7.5),
        )
        val eveningHighInsight = TimelyInsights.evaluate(threeEvenings, at(19, 20, 0), utc)
        assertEquals(TimelyInsightKind.EVENING_HIGHS, eveningHighInsight?.kind)
    }

    @Test fun `enforces 24h global cap, 72h per-kind cooldown, recent-episode window, and card TTL`() {
        val readings = listOf(
            Reading(at(17, 9, 0), 3.4),
            Reading(at(19, 9, 0), 3.5),
            Reading(at(19, 9, 30), 5.8),
        )
        val now = at(19, 9, 30)
        // Global 24h cap blocks even a different pattern
        assertNull(TimelyInsights.evaluate(readings, now, utc, lastShownAt = now - 6 * 60 * min))
        // Per-kind 72h cooldown blocks repeating the same pattern
        assertNull(
            TimelyInsights.evaluate(
                readings,
                now,
                utc,
                lastShownByKind = mapOf(TimelyInsightKind.MORNING_LOWS to now - 48 * 60 * min),
            ),
        )
        // Stale episode (> 12h ago) does not fire out of nowhere on a quiet later day
        val oldEpisodeNow = at(20, 10, 0)
        assertNull(TimelyInsights.evaluate(readings + Reading(oldEpisodeNow, 6.2), oldEpisodeNow, utc))

        // Card TTL expires after 24 hours
        val insight = TimelyInsights.evaluate(readings, now, utc)!!
        assertTrue(TimelyInsights.isActiveCard(insight, now + 23 * 60 * min))
        assertFalse(TimelyInsights.isActiveCard(insight, now + TimelyInsights.CARD_TTL_MILLIS))
    }
}
