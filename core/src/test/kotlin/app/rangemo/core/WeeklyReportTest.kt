package app.rangemo.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyReportTest {
    private val utc = ZoneId.of("UTC")
    private val min = 60_000L
    private val hour = 60 * min

    // Saturday 2026-11-28 11:00 UTC.
    private val sat11 = ZonedDateTime.of(2026, 11, 28, 11, 0, 0, 0, utc).toInstant().toEpochMilli()

    private fun at(year: Int, month: Int, day: Int, h: Int, m: Int = 0, zone: ZoneId = utc): Long =
        ZonedDateTime.of(year, month, day, h, m, 0, 0, zone).toInstant().toEpochMilli()

    private fun steadyWeek(
        endMillis: Long = sat11,
        mmol: Double = 6.5,
        stepMinutes: Long = 5,
        days: Int = 7,
    ): MutableList<Reading> {
        val start = endMillis - days * 24 * hour
        val out = mutableListOf<Reading>()
        var t = start + stepMinutes * min
        while (t <= endMillis) {
            out += Reading(t, mmol)
            t += stepMinutes * min
        }
        return out
    }

    // --- WeeklyReportSchedule ---

    @Test fun `defaults are Saturday at 11_00`() {
        assertEquals(DayOfWeek.SATURDAY, WeeklyReportSchedule.DEFAULT_DAY)
        assertEquals(LocalTime.of(11, 0), WeeklyReportSchedule.DEFAULT_TIME)
    }

    @Test fun `before the target time on the target day fires today`() {
        val sat10 = at(2026, 11, 28, 10, 0)
        assertEquals(sat11, WeeklyReportSchedule.nextAt(sat10, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc))
    }

    @Test fun `at or after the target time on the target day fires next week`() {
        val nextSat11 = at(2026, 12, 5, 11, 0)
        assertEquals(nextSat11, WeeklyReportSchedule.nextAt(sat11, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc))
        assertEquals(nextSat11, WeeklyReportSchedule.nextAt(sat11 + min, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc))
    }

    @Test fun `on another day fires on the upcoming target day`() {
        val wed = at(2026, 11, 25, 15, 0)
        assertEquals(sat11, WeeklyReportSchedule.nextAt(wed, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc))
    }

    @Test fun `overdue pending within late window is kept, older one moves to next week`() {
        val twoHoursLate = sat11 + 2 * hour
        assertEquals(
            sat11,
            WeeklyReportSchedule.nextAt(twoHoursLate, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc, pending = sat11),
        )
        val twoDaysLate = sat11 + 48 * hour
        assertEquals(
            at(2026, 12, 5, 11, 0),
            WeeklyReportSchedule.nextAt(twoDaysLate, DayOfWeek.SATURDAY, LocalTime.of(11, 0), utc, pending = sat11),
        )
    }

    // --- WeeklyReport.generate ---

    @Test fun `empty readings produce an empty summary`() {
        val s = WeeklyReport.generate(emptyList(), sat11, utc)
        assertEquals(0, s.readingCount)
        assertEquals(0, s.coveragePercent)
        assertNull(s.averageMmol)
        assertNull(s.cvPercent)
        assertNull(s.comparison)
        assertTrue(s.issues.isEmpty())
        assertEquals("Weekly report", WeeklyReport.notificationTitle(s))
        assertEquals("No readings in the last 7 days.", WeeklyReport.notificationBody(s, GlucoseUnit.MMOL))
        assertTrue(WeeklyReport.formatText(s, GlucoseUnit.MMOL, utc).contains("No readings in the last 7 days."))
    }

    @Test fun `single reading has valid stats and null cv`() {
        val s = WeeklyReport.generate(listOf(Reading(sat11 - 5 * min, 6.0)), sat11, utc)
        assertEquals(1, s.readingCount)
        assertEquals(100, s.inRangePercent)
        assertEquals(0, s.lowPercent)
        assertEquals(0, s.highPercent)
        assertEquals(6.0, s.averageMmol!!, 1e-6)
        assertNull(s.cvPercent)
    }

    @Test fun `steady in-range week has 100 percent in range and no issues`() {
        val readings = steadyWeek()
        val s = WeeklyReport.generate(readings, sat11, utc)
        assertEquals(100, s.inRangePercent)
        assertEquals(0, s.lowPercent)
        assertEquals(0, s.veryLowPercent)
        assertEquals(0, s.highPercent)
        assertEquals(100, s.coveragePercent)
        assertEquals(0, s.cvPercent)
        assertTrue(s.issues.isEmpty())
        assertEquals("Weekly report · 100% in range", WeeklyReport.notificationTitle(s))
        assertEquals("Avg 6.5 mmol/L · No recurring issues this week", WeeklyReport.notificationBody(s, GlucoseUnit.MMOL))
        val text = WeeklyReport.formatText(s, GlucoseUnit.MMOL, utc)
        assertTrue(text.contains("No recurring issues this week."))
        assertTrue(text.contains("Average: 6.5 mmol/L"))
    }

    @Test fun `overnight lows on 3 nights are flagged as high severity and same night is not double counted`() {
        val readings = steadyWeek()
        // Night 1 (Mon->Tue): sustained 30-min lows at 23:30 Mon and 01:30 Tue count as ONE night (Mon).
        readings.replaceRun(at(2026, 11, 23, 23, 30), minutes = 30, mmol = 3.4)
        readings.replaceRun(at(2026, 11, 24, 1, 30), minutes = 30, mmol = 3.2)
        // Night 2 (Wed->Thu): 02:00 Thu counts as Wed night.
        readings.replaceRun(at(2026, 11, 26, 2, 0), minutes = 30, mmol = 3.5)
        // Night 3 (Thu->Fri): 04:00 Fri counts as Thu night.
        readings.replaceRun(at(2026, 11, 27, 4, 0), minutes = 30, mmol = 3.3)

        val s = WeeklyReport.generate(readings, sat11, utc)
        val overnight = s.issues.firstOrNull { it.title == "Overnight lows" }
        assertNotNull("Expected overnight lows issue in ${s.issues}", overnight)
        assertEquals(WeeklyReport.IssueSeverity.HIGH, overnight!!.severity)
        assertEquals("You had overnight lows on Mon, Wed and Thu.", overnight.detail)
        assertEquals("Discuss a higher overnight target with your diabetes care team.", overnight.suggestion)
        assertTrue(WeeklyReport.notificationBody(s, GlucoseUnit.MMOL).contains("Overnight lows"))
    }

    @Test fun `overnight lows on 2 nights are moderate severity`() {
        val readings = steadyWeek()
        // Gradual mild lows (4.4 -> 3.5 -> 4.3) are real lows, not compression dips.
        readings.replaceAt(at(2026, 11, 24, 1, 55), 4.4)
        readings.replaceAt(at(2026, 11, 24, 2, 0), 3.5)
        readings.replaceAt(at(2026, 11, 24, 2, 5), 4.3)
        readings.replaceAt(at(2026, 11, 26, 2, 55), 4.4)
        readings.replaceAt(at(2026, 11, 26, 3, 0), 3.6)
        readings.replaceAt(at(2026, 11, 26, 3, 5), 4.3)

        val s = WeeklyReport.generate(readings, sat11, utc)
        val issue = s.issues.first { it.title == "Overnight lows" }
        assertEquals(WeeklyReport.IssueSeverity.MODERATE, issue.severity)
        assertEquals("You had overnight lows on Mon and Wed.", issue.detail)
    }

    @Test fun `brief sharp overnight dips without Treated are flagged as likely compression`() {
        val readings = steadyWeek(mmol = 6.5)
        // Brief 10-min sharp drops from 6.5 -> 3.4 -> 6.5 on Tue night (Wed 02:00) and Thu night (Fri 03:00).
        readings.replaceRun(at(2026, 11, 25, 2, 0), minutes = 10, mmol = 3.4)
        readings.replaceRun(at(2026, 11, 27, 3, 0), minutes = 10, mmol = 3.5)

        val s = WeeklyReport.generate(readings, sat11, utc)
        assertTrue("Expected no sustained overnight lows, got ${s.issues}", s.issues.none { it.title == "Overnight lows" })
        val dip = s.issues.firstOrNull { it.title == "Brief overnight dips" }
        assertNotNull("Expected brief overnight dips issue in ${s.issues}", dip)
        assertEquals(WeeklyReport.IssueSeverity.INFO, dip!!.severity)
        assertEquals("You had short overnight dips that bounced right back on Tue and Thu.", dip.detail)
        assertEquals("Check if you were lying on your sensor.", dip.suggestion)
    }

    @Test fun `brief overnight dips with nearby Treated count as real overnight lows instead of compression`() {
        val readings = steadyWeek(mmol = 6.5)
        val dip1 = at(2026, 11, 25, 2, 0)
        val dip2 = at(2026, 11, 27, 3, 0)
        readings.replaceAt(dip1, 3.4)
        readings.replaceAt(dip2, 3.5)

        val s = WeeklyReport.generate(readings, sat11, utc, treatments = listOf(dip1 + 2 * min, dip2 + 2 * min))
        assertNotNull(s.issues.firstOrNull { it.title == "Overnight lows" })
        assertTrue(s.issues.none { it.title == "Brief overnight dips" })
    }

    @Test fun `compression dip on a night that also had a sustained low does not emit both`() {
        val readings = steadyWeek(mmol = 6.5)
        // Tue night: both a compression dip at 01:00 and a sustained low at 04:00.
        readings.replaceAt(at(2026, 11, 25, 1, 0), 3.4)
        readings.replaceRun(at(2026, 11, 25, 4, 0), minutes = 30, mmol = 3.4)
        // Thu night: compression dip only.
        readings.replaceAt(at(2026, 11, 27, 2, 0), 3.4)
        // Fri night: sustained low only.
        readings.replaceRun(at(2026, 11, 28, 3, 0), minutes = 30, mmol = 3.5)

        val s = WeeklyReport.generate(readings, sat11, utc)
        assertNotNull(s.issues.firstOrNull { it.title == "Overnight lows" })
        assertTrue(s.issues.none { it.title == "Brief overnight dips" })
    }

    @Test fun `overnight dip with a gap before or after is not classified as compression`() {
        val readings = steadyWeek(mmol = 6.5).filterNot { r ->
            r.timeMillis in at(2026, 11, 25, 1, 30)..at(2026, 11, 25, 1, 55) ||
                r.timeMillis in at(2026, 11, 27, 2, 5)..at(2026, 11, 27, 2, 35)
        }.toMutableList()
        readings.replaceAt(at(2026, 11, 25, 2, 0), 3.4)
        readings.replaceAt(at(2026, 11, 27, 2, 0), 3.5)

        val s = WeeklyReport.generate(readings, sat11, utc)
        assertNotNull(s.issues.firstOrNull { it.title == "Overnight lows" })
        assertTrue(s.issues.none { it.title == "Brief overnight dips" })
    }

    @Test fun `daytime lows and highs are detected by period with tailored suggestions`() {
        val readings = steadyWeek()
        // 4 mornings with lows -> HIGH severity.
        listOf(23, 24, 25, 26).forEach { day -> readings.replaceAt(at(2026, 11, day, 9, 0), 3.5) }
        // 2 afternoons with lows -> MODERATE.
        listOf(24, 26).forEach { day -> readings.replaceAt(at(2026, 11, day, 14, 0), 3.6) }
        // 3 evenings with highs -> MODERATE.
        listOf(23, 25, 27).forEach { day -> readings.replaceAt(at(2026, 11, day, 20, 0), 12.4) }
        // 3 nights with highs -> MODERATE with overnight suggestion.
        listOf(24, 25, 26).forEach { day -> readings.replaceAt(at(2026, 11, day, 1, 0), 11.8) }

        val s = WeeklyReport.generate(readings, sat11, utc)
        val morningLows = s.issues.first { it.title == "Morning lows" }
        assertEquals(WeeklyReport.IssueSeverity.HIGH, morningLows.severity)
        assertEquals("You had morning lows on Mon, Tue, Wed and Thu.", morningLows.detail)
        assertEquals(
            "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
            morningLows.suggestion,
        )
        assertNotNull(s.issues.firstOrNull { it.title == "Afternoon lows" })
        val eveningHighs = s.issues.first { it.title == "Evening highs" }
        assertEquals(WeeklyReport.IssueSeverity.MODERATE, eveningHighs.severity)
        assertEquals("You had evening highs on Mon, Wed and Fri.", eveningHighs.detail)
        assertEquals(
            "Discuss bolusing earlier before meals or adjusting carb ratios with your diabetes care team.",
            eveningHighs.suggestion,
        )
        val nightHighs = s.issues.first { it.title == "Overnight highs" }
        assertEquals("You had overnight highs on Mon, Tue and Wed.", nightHighs.detail)
        assertEquals(
            "Discuss late meals or a lower overnight target with your diabetes care team.",
            nightHighs.suggestion,
        )
    }

    @Test fun `highs after treating lows are flagged by day and deduplicate repeat taps`() {
        val readings = steadyWeek()
        // Tue 14:00: low, tapped Treated twice 10 min apart, then rose to 11.5 an hour later -> 1 episode (Tue).
        val tueTreat = at(2026, 11, 24, 14, 0)
        readings.replaceAt(tueTreat, 3.5)
        readings.replaceAt(tueTreat + 60 * min, 11.5)
        // Thu 16:00: tapped Treated while already high -> ignored.
        val thuBadTreat = at(2026, 11, 26, 16, 0)
        readings.replaceAt(thuBadTreat, 11.2)
        readings.replaceAt(thuBadTreat + 45 * min, 11.4)
        // Fri 11:00: low, tapped Treated, rose to 10.8 after 45 min -> 2nd episode (Fri).
        val friTreat = at(2026, 11, 27, 11, 0)
        readings.replaceAt(friTreat, 3.4)
        readings.replaceAt(friTreat + 45 * min, 10.8)

        val s = WeeklyReport.generate(
            readings,
            sat11,
            utc,
            treatments = listOf(tueTreat, tueTreat + 10 * min, thuBadTreat, friTreat),
        )
        val rebound = s.issues.firstOrNull { it.title == "Highs after treating lows" }
        assertNotNull("Expected rebound highs issue in ${s.issues}", rebound)
        assertEquals(WeeklyReport.IssueSeverity.MODERATE, rebound!!.severity)
        assertEquals("You had highs after treating lows on Tue and Fri.", rebound.detail)
        assertEquals("Discuss smaller hypo treatments with your diabetes care team.", rebound.suggestion)
        val text = WeeklyReport.formatText(s, GlucoseUnit.MMOL, utc)
        assertTrue(text.contains("You had highs after treating lows on Tue and Fri. Discuss smaller hypo treatments"))
    }

    @Test fun `single rebound high or treatments without rebound are not flagged`() {
        val readings = steadyWeek()
        val tueTreat = at(2026, 11, 24, 14, 0)
        val friTreat = at(2026, 11, 27, 14, 0)
        readings.replaceAt(tueTreat, 3.5)
        readings.replaceAt(tueTreat + 60 * min, 11.5) // 1 rebound
        readings.replaceAt(friTreat, 3.5) // stays 6.5 (no rebound)

        val s = WeeklyReport.generate(readings, sat11, utc, treatments = listOf(tueTreat, friTreat))
        assertTrue(s.issues.none { it.title == "Highs after treating lows" })
    }

    @Test fun `prolonged low with two Treated taps 40 minutes apart counts one rebound high`() {
        val readings = steadyWeek()
        val tap1 = at(2026, 11, 24, 14, 0)
        val tap2 = tap1 + 40 * min
        readings.replaceRun(tap1, minutes = 45, mmol = 3.5)
        readings.replaceRun(tap1 + 60 * min, minutes = 30, mmol = 11.4)

        val s = WeeklyReport.generate(readings, sat11, utc, treatments = listOf(tap1, tap2))
        assertTrue("Expected single rebound not to trigger, got ${s.issues}", s.issues.none { it.title == "Highs after treating lows" })
    }

    @Test fun `sustained highs lasting 3 or more hours twice in a week are flagged`() {
        val readings = steadyWeek()
        // Tue 13:00–16:30 (3 h 30 min continuously high).
        readings.replaceRun(at(2026, 11, 24, 13, 0), minutes = 210, mmol = 12.2)
        // Thu 18:00–19:30 (1 h 30 min -> too short).
        readings.replaceRun(at(2026, 11, 26, 18, 0), minutes = 90, mmol = 11.5)
        // Fri 10:00–14:00 (4 h continuously high).
        readings.replaceRun(at(2026, 11, 27, 10, 0), minutes = 240, mmol = 13.0)

        val s = WeeklyReport.generate(readings, sat11, utc)
        val longHigh = s.issues.firstOrNull { it.title == "Sustained highs" }
        assertNotNull("Expected sustained highs issue in ${s.issues}", longHigh)
        assertEquals(WeeklyReport.IssueSeverity.MODERATE, longHigh!!.severity)
        assertEquals("Sustained highs for over 3 hours on Tue and Fri.", longHigh.detail)
        assertEquals(
            "Check your infusion set as soon as you notice you're high, and discuss using Boost sooner with your diabetes care team.",
            longHigh.suggestion,
        )
    }

    @Test fun `highs broken by a gap over 15 minutes do not count as one sustained high`() {
        val readings = steadyWeek().filterNot { r ->
            r.timeMillis in at(2026, 11, 24, 14, 30)..at(2026, 11, 24, 14, 55)
        }.toMutableList()
        readings.replaceRun(at(2026, 11, 24, 13, 0), minutes = 85, mmol = 12.0)
        readings.replaceRun(at(2026, 11, 24, 15, 0), minutes = 90, mmol = 12.0)
        readings.replaceRun(at(2026, 11, 27, 10, 0), minutes = 200, mmol = 12.0)

        val s = WeeklyReport.generate(readings, sat11, utc)
        assertTrue(s.issues.none { it.title == "Sustained highs" })
    }

    @Test fun `urgent lows report episodes, days, lowest reading, and mgdl formatting`() {
        val readings = steadyWeek()
        // Two episodes on Tue and one below-sensor reading on Thu -> 3 times.
        readings.replaceAt(at(2026, 11, 24, 10, 0), 2.8)
        readings.replaceAt(at(2026, 11, 24, 10, 5), 2.7)
        readings.replaceAt(at(2026, 11, 24, 12, 0), 2.9)
        readings.replaceAt(at(2026, 11, 26, 15, 0), 2.2, Bound.BELOW)

        val s = WeeklyReport.generate(readings, sat11, utc, unit = GlucoseUnit.MGDL)
        val urgent = s.issues.first { it.title == "Urgent lows" }
        assertEquals(WeeklyReport.IssueSeverity.HIGH, urgent.severity)
        assertEquals("Urgent lows 3 times on Tue and Thu (lowest <40 mg/dL).", urgent.detail)
        assertEquals("Discuss these with your diabetes care team.", urgent.suggestion)
    }

    @Test fun `two urgent lows use twice wording`() {
        val readings = steadyWeek()
        readings.replaceAt(at(2026, 11, 23, 10, 0), 2.9)
        readings.replaceAt(at(2026, 11, 26, 15, 0), 2.7)

        val s = WeeklyReport.generate(readings, sat11, utc)
        val urgent = s.issues.first { it.title == "Urgent lows" }
        assertEquals("Urgent lows twice on Mon and Thu (lowest 2.7 mmol/L).", urgent.detail)
        assertEquals("Discuss these with your diabetes care team.", urgent.suggestion)
    }

    @Test fun `single urgent low uses singular wording`() {
        val readings = steadyWeek()
        readings.replaceAt(at(2026, 11, 25, 14, 0), 2.8)

        val s = WeeklyReport.generate(readings, sat11, utc)
        val urgent = s.issues.first { it.title == "Urgent low" }
        assertEquals("Urgent low on Wed (lowest 2.8 mmol/L).", urgent.detail)
        assertEquals("Discuss this with your diabetes care team.", urgent.suggestion)
    }

    @Test fun `wide glucose swings flag CV above 36 percent`() {
        val readings = steadyWeek()
        // Alternate 4.0 and 12.0 to produce high CV (~50%).
        readings.forEachIndexed { idx, r ->
            readings[idx] = r.copy(mmol = if (idx % 2 == 0) 4.0 else 12.0)
        }
        val s = WeeklyReport.generate(readings, sat11, utc)
        assertTrue(s.cvPercent!! > WeeklyReport.HIGH_CV_PERCENT)
        val swings = s.issues.firstOrNull { it.title == "Wide glucose swings" }
        assertNotNull(swings)
        assertEquals("Your glucose swung widely this week.", swings!!.detail)
        assertEquals("Discuss meal timing and hypo treatments with your diabetes care team.", swings.suggestion)
    }

    @Test fun `week over week comparison flags 5 percent shift up or down`() {
        // Prior week: 60% in range (40% high); this week: 100% in range -> +40%.
        val priorStart = sat11 - 14 * 24 * hour
        val readings = mutableListOf<Reading>()
        var t = priorStart + 5 * min
        var i = 0
        while (t < sat11 - 7 * 24 * hour) {
            readings += Reading(t, if (i % 5 < 3) 6.5 else 12.0)
            t += 5 * min
            i++
        }
        readings += steadyWeek(sat11, mmol = 6.5)

        val up = WeeklyReport.generate(readings, sat11, utc)
        assertNotNull(up.comparison)
        assertEquals(40, up.comparison!!.inRangeDeltaPercent)
        val upIssue = up.issues.firstOrNull { it.title == "Time in range up 40%" }
        assertNotNull(upIssue)
        assertEquals("Up from 60% last week.", upIssue!!.detail)
        assertNull(upIssue.suggestion)
        assertTrue(WeeklyReport.formatText(up, GlucoseUnit.MMOL, utc).contains("+40% vs last week"))

        // Now reverse: prior week 100%, this week 60% -> -40%.
        val downReadings = mutableListOf<Reading>()
        downReadings += steadyWeek(sat11 - 7 * 24 * hour - 5 * min, mmol = 6.5)
        var t2 = sat11 - 7 * 24 * hour + 5 * min
        var j = 0
        while (t2 <= sat11) {
            downReadings += Reading(t2, if (j % 5 < 3) 6.5 else 12.0)
            t2 += 5 * min
            j++
        }
        val down = WeeklyReport.generate(downReadings, sat11, utc)
        assertEquals(-40, down.comparison!!.inRangeDeltaPercent)
        val downIssue = down.issues.firstOrNull { it.title == "Time in range down 40%" }
        assertNotNull(downIssue)
        assertEquals("Down from 100% last week.", downIssue!!.detail)
        assertTrue(WeeklyReport.formatText(down, GlucoseUnit.MMOL, utc).contains("−40% vs last week"))
    }

    @Test fun `signal gaps and low coverage are flagged`() {
        // 3 gaps of 90 minutes in an otherwise full week (> 70% coverage).
        val readings = steadyWeek().filterNot { r ->
            r.timeMillis in (sat11 - 6 * 24 * hour)..(sat11 - 6 * 24 * hour + 90 * min) ||
                r.timeMillis in (sat11 - 4 * 24 * hour)..(sat11 - 4 * 24 * hour + 90 * min) ||
                r.timeMillis in (sat11 - 2 * 24 * hour)..(sat11 - 2 * 24 * hour + 90 * min)
        }
        val s = WeeklyReport.generate(readings, sat11, utc)
        val gapIssue = s.issues.first { it.title == "Missing readings" }
        assertEquals("Your sensor dropped out several times this week.", gapIssue.detail)
        assertEquals("Make sure to keep your phone with you with Bluetooth on.", gapIssue.suggestion)

        // Low coverage (< 70%) with no internal gaps (only 2 days of readings).
        val shortWeek = steadyWeek(sat11, days = 2)
        val lowCov = WeeklyReport.generate(shortWeek, sat11, utc)
        assertTrue(lowCov.coveragePercent < 70)
        val lowCovIssue = lowCov.issues.first { it.title == "Missing readings" }
        assertEquals("Readings were missing for much of this week.", lowCovIssue.detail)
    }

    @Test fun `percentages always sum to 100 and treatments are counted`() {
        // 1 low, 1 in range, 1 high -> 33.33% each -> must sum to 100.
        val readings = listOf(
            Reading(sat11 - 15 * min, 3.5),
            Reading(sat11 - 10 * min, 6.5),
            Reading(sat11 - 5 * min, 11.5),
        )
        val treatments = listOf(sat11 - 14 * min, sat11 - 10 * 24 * hour) // only 1 in this week
        val s = WeeklyReport.generate(readings, sat11, utc, treatments = treatments)
        assertEquals(100, s.lowPercent + s.inRangePercent + s.highPercent)
        assertEquals(1, s.treatmentCount)
        assertTrue(WeeklyReport.formatText(s, GlucoseUnit.MMOL, utc).contains("1 treated low"))

        val s2 = WeeklyReport.generate(readings, sat11, utc, treatments = listOf(sat11 - 14 * min, sat11 - 12 * min))
        assertEquals(2, s2.treatmentCount)
        assertTrue(WeeklyReport.formatText(s2, GlucoseUnit.MMOL, utc).contains("2 treated lows"))
    }

    @Test fun `two occurrences of the same weekday use calendar dates instead of repeating the day name`() {
        val readings = steadyWeek()
        // Both last Saturday (Nov 21 11:30) and this Saturday (Nov 28 10:30) fall in morning of the 7-day window.
        readings.replaceAt(at(2026, 11, 21, 11, 30), 3.5)
        readings.replaceAt(at(2026, 11, 28, 10, 30), 3.4)
        val s = WeeklyReport.generate(readings, sat11, utc)
        val issue = s.issues.first { it.title == "Morning lows" }
        assertEquals("You had morning lows on Nov 21 and Nov 28.", issue.detail)
    }

    @Test fun `overnight lows across a DST fall-back night count as one night`() {
        val london = ZoneId.of("Europe/London")
        val end = at(2026, 10, 31, 11, 0, london)
        val readings = steadyWeek(endMillis = end)
        // Europe/London falls back on 2026-10-25 at 02:00 BST -> 01:00 GMT (a 25-hour day).
        // Lows at 00:30 BST and 06:30 GMT are the same night (Sat->Sun) and must not count as 2 nights.
        readings.replaceRun(at(2026, 10, 25, 0, 30, london), minutes = 30, mmol = 3.4)
        readings.replaceRun(at(2026, 10, 25, 6, 30, london), minutes = 30, mmol = 3.3)
        val s = WeeklyReport.generate(readings, end, london)
        assertTrue("Expected no recurring overnight lows issue, got ${s.issues}", s.issues.none { it.title == "Overnight lows" })
    }

    private fun MutableList<Reading>.replaceAt(time: Long, mmol: Double, bound: Bound? = null) {
        val idx = indexOfFirst { it.timeMillis == time }
        if (idx >= 0) this[idx] = Reading(time, mmol, bound) else add(Reading(time, mmol, bound))
    }

    private fun MutableList<Reading>.replaceRun(start: Long, minutes: Int, mmol: Double) {
        var t = start
        while (t <= start + minutes * min) {
            replaceAt(t, mmol)
            t += 5 * min
        }
    }
}
