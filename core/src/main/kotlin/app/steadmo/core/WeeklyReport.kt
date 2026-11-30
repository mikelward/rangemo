package app.steadmo.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Scheduling for the weekly report (SPEC.md §4.16): by default Saturday at 11:00
 * local time, adjustable in Settings.
 */
object WeeklyReportSchedule {
    val DEFAULT_DAY: DayOfWeek = DayOfWeek.SATURDAY
    val DEFAULT_TIME: LocalTime = LocalTime.of(11, 0)

    /** A report that came due this long ago without firing is still posted (e.g. after a reboot). */
    const val LATE_MILLIS = 24 * 60 * 60_000L

    /**
     * When the weekly report should next fire: [pending], the one already set,
     * if it came due under [LATE_MILLIS] ago without firing; else the next
     * occurrence of [day] at [time] in [zone] strictly after [now].
     */
    fun nextAt(
        now: Long,
        day: DayOfWeek,
        time: LocalTime,
        zone: ZoneId,
        pending: Long? = null,
    ): Long {
        if (pending != null && pending <= now && now - pending < LATE_MILLIS) return pending
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val candidateDate = today.with(TemporalAdjusters.nextOrSame(day))
        val candidate = ZonedDateTime.of(candidateDate, time, zone).toInstant().toEpochMilli()
        return if (candidate > now) {
            candidate
        } else {
            ZonedDateTime.of(candidateDate.plusWeeks(1), time, zone).toInstant().toEpochMilli()
        }
    }
}

/**
 * Weekly glucose trends and recurring issues (SPEC.md §4.16), computed on the
 * device from the last 14 days of readings. Factual observations paired with
 * short habit pointers or questions for the user's diabetes team; never dosing
 * advice.
 */
object WeeklyReport {
    const val WINDOW_MILLIS = 7 * 24 * 60 * 60_000L
    const val SIGNAL_GAP_MILLIS = 60 * 60_000L
    const val LONG_HIGH_MILLIS = 3 * 60 * 60_000L

    /** At least about a day of 5-minute readings in the prior week before comparing. */
    const val MIN_COMPARISON_READINGS = 288

    /** Standard CGM consensus ceiling for coefficient of variation (percent). */
    const val HIGH_CV_PERCENT = 36

    internal const val URGENT_EPISODE_GAP_MILLIS = 30 * 60_000L
    internal const val REBOUND_EPISODE_GAP_MILLIS = 30 * 60_000L
    internal const val REBOUND_MIN_MILLIS = 15 * 60_000L
    internal const val REBOUND_MAX_MILLIS = 120 * 60_000L
    internal const val REBOUND_PRE_WINDOW_MILLIS = 15 * 60_000L
    private const val FIRST_READING_CREDIT_MILLIS = 5 * 60_000L
    private const val COMPRESSION_MAX_DURATION_MILLIS = 20 * 60_000L
    private const val COMPRESSION_NEIGHBOR_MILLIS = 20 * 60_000L
    private const val COMPRESSION_DELTA_MMOL = 1.5

    enum class IssueSeverity { HIGH, MODERATE, INFO }

    data class ReportIssue(
        val severity: IssueSeverity,
        val title: String,
        val detail: String,
        val suggestion: String? = null,
    )

    data class WeekComparison(
        val priorInRangePercent: Int,
        val inRangeDeltaPercent: Int,
        val averageDeltaMmol: Double,
        val lowDeltaPercent: Int,
        val highDeltaPercent: Int,
    )

    data class Summary(
        val periodStart: Long,
        val periodEnd: Long,
        val readingCount: Int,
        val coveragePercent: Int,
        val averageMmol: Double?,
        val lowPercent: Int,
        val veryLowPercent: Int,
        val inRangePercent: Int,
        val highPercent: Int,
        val cvPercent: Int?,
        val treatmentCount: Int,
        val comparison: WeekComparison?,
        val issues: List<ReportIssue>,
    )

    internal enum class DayPeriod(val adjective: String) {
        OVERNIGHT("overnight"),
        MORNING("morning"),
        AFTERNOON("afternoon"),
        EVENING("evening"),
    }

    private data class BucketStats(
        val lowPercent: Int,
        val veryLowPercent: Int,
        val inRangePercent: Int,
        val highPercent: Int,
        val averageMmol: Double,
    )

    internal data class LowEpisode(
        val startIdx: Int,
        val endIdx: Int,
        val readings: List<Reading>,
    )

    fun generate(
        readings: List<Reading>,
        now: Long,
        zone: ZoneId,
        unit: GlucoseUnit = GlucoseUnit.MMOL,
        treatments: List<Long> = emptyList(),
    ): Summary {
        val periodStart = now - WINDOW_MILLIS
        val priorStart = periodStart - WINDOW_MILLIS
        val week = readings.filter { it.timeMillis in periodStart..now }.sortedBy { it.timeMillis }
        val prior = readings.filter { it.timeMillis in priorStart until periodStart }
        val weekTreatments = treatments.filter { it in periodStart..now }.sorted()

        if (week.isEmpty()) {
            return Summary(
                periodStart = periodStart,
                periodEnd = now,
                readingCount = 0,
                coveragePercent = 0,
                averageMmol = null,
                lowPercent = 0,
                veryLowPercent = 0,
                inRangePercent = 0,
                highPercent = 0,
                cvPercent = null,
                treatmentCount = weekTreatments.size,
                comparison = null,
                issues = emptyList(),
            )
        }

        val stats = computeStats(week)
        val coverage = computeCoverage(week)
        val cv = computeCv(week, stats.averageMmol)
        val comparison = if (prior.size >= MIN_COMPARISON_READINGS) {
            val prev = computeStats(prior)
            WeekComparison(
                priorInRangePercent = prev.inRangePercent,
                inRangeDeltaPercent = stats.inRangePercent - prev.inRangePercent,
                averageDeltaMmol = stats.averageMmol - prev.averageMmol,
                lowDeltaPercent = stats.lowPercent - prev.lowPercent,
                highDeltaPercent = stats.highPercent - prev.highPercent,
            )
        } else {
            null
        }

        val issues = detectIssues(week, weekTreatments, zone, unit, coverage, cv, comparison)

        return Summary(
            periodStart = periodStart,
            periodEnd = now,
            readingCount = week.size,
            coveragePercent = coverage,
            averageMmol = stats.averageMmol,
            lowPercent = stats.lowPercent,
            veryLowPercent = stats.veryLowPercent,
            inRangePercent = stats.inRangePercent,
            highPercent = stats.highPercent,
            cvPercent = cv,
            treatmentCount = weekTreatments.size,
            comparison = comparison,
            issues = issues,
        )
    }

    fun notificationTitle(summary: Summary): String =
        if (summary.readingCount == 0) "Weekly report" else "Weekly report · ${summary.inRangePercent}% in range"

    fun notificationBody(summary: Summary, unit: GlucoseUnit): String {
        if (summary.readingCount == 0) return "No readings in the last 7 days."
        if (summary.issues.isNotEmpty()) {
            return summary.issues.take(2).joinToString(" · ") { it.title }
        }
        val avg = summary.averageMmol?.let { "Avg ${unit.value(it)} ${unit.label}" }
        return listOfNotNull(avg, "No recurring issues this week").joinToString(" · ")
    }

    fun formatText(summary: Summary, unit: GlucoseUnit, zone: ZoneId): String {
        val fmt = DateTimeFormatter.ofPattern("MMM d", Locale.US)
        val startStr = Instant.ofEpochMilli(summary.periodStart).atZone(zone).format(fmt)
        val endStr = Instant.ofEpochMilli(summary.periodEnd).atZone(zone).format(fmt)
        val sb = StringBuilder()
        sb.appendLine("Steadmo weekly report ($startStr – $endStr)")
        if (summary.readingCount == 0) {
            sb.appendLine("No readings in the last 7 days.")
            return sb.toString().trimEnd()
        }
        val delta = summary.comparison?.let { c ->
            val sign = if (c.inRangeDeltaPercent >= 0) "+" else "−"
            " ($sign${abs(c.inRangeDeltaPercent)}% vs last week)"
        } ?: ""
        sb.appendLine(
            "In range (${unit.value(LOW_MMOL)}–${unit.value(HIGH_MMOL)} ${unit.label}): " +
                "${summary.inRangePercent}%$delta",
        )
        sb.appendLine(
            "Low (<${unit.value(LOW_MMOL)}): ${summary.lowPercent}% · " +
                "Very low (<${unit.value(URGENT_LOW_MMOL)}): ${summary.veryLowPercent}% · " +
                "High (>${unit.value(HIGH_MMOL)}): ${summary.highPercent}%",
        )
        val avgPart = summary.averageMmol?.let { "Average: ${unit.value(it)} ${unit.label}" }
        val cvPart = summary.cvPercent?.let { "Variability (CV): $it%" }
        val covPart = "Coverage: ${summary.coveragePercent}%"
        sb.appendLine(listOfNotNull(avgPart, cvPart, covPart).joinToString(" · "))
        if (summary.treatmentCount > 0) {
            val word = if (summary.treatmentCount == 1) "treated low" else "treated lows"
            sb.appendLine("Recorded: ${summary.treatmentCount} $word")
        }
        sb.appendLine()
        if (summary.issues.isEmpty()) {
            sb.appendLine("No recurring issues this week.")
        } else {
            sb.appendLine("Trends and issues:")
            summary.issues.forEach { issue ->
                val tail = issue.suggestion?.let { " $it" } ?: ""
                sb.appendLine("- ${issue.title}: ${issue.detail}$tail")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun computeStats(readings: List<Reading>): BucketStats {
        val total = readings.size
        var low = 0
        var veryLow = 0
        var inRange = 0
        var high = 0
        var sum = 0.0
        for (r in readings) {
            sum += r.mmol
            if (r.urgentLow()) veryLow++
            when (r.side()) {
                RangeSide.LOW -> low++
                RangeSide.IN_RANGE -> inRange++
                RangeSide.HIGH -> high++
            }
        }
        val (lowPct, inRangePct, highPct) = roundedPercents(low, inRange, high, total)
        val veryLowPct = (veryLow * 100.0 / total).roundToInt().coerceAtMost(lowPct)
        return BucketStats(
            lowPercent = lowPct,
            veryLowPercent = veryLowPct,
            inRangePercent = inRangePct,
            highPercent = highPct,
            averageMmol = sum / total,
        )
    }

    /** Largest-remainder rounding so low + inRange + high always equals 100. */
    private fun roundedPercents(a: Int, b: Int, c: Int, total: Int): Triple<Int, Int, Int> {
        val exact = doubleArrayOf(a * 100.0 / total, b * 100.0 / total, c * 100.0 / total)
        val floors = IntArray(3) { exact[it].toInt() }
        val remainder = 100 - floors.sum()
        val order = (0..2).sortedByDescending { exact[it] - floors[it] }
        for (i in 0 until remainder) {
            floors[order[i]]++
        }
        return Triple(floors[0], floors[1], floors[2])
    }

    private fun computeCoverage(sorted: List<Reading>): Int {
        var covered = FIRST_READING_CREDIT_MILLIS
        for (i in 1 until sorted.size) {
            val dt = sorted[i].timeMillis - sorted[i - 1].timeMillis
            covered += dt.coerceIn(0L, MAX_READING_GAP_MILLIS)
        }
        return ((covered.toDouble() / WINDOW_MILLIS) * 100).roundToInt().coerceIn(0, 100)
    }

    private fun computeCv(readings: List<Reading>, mean: Double): Int? {
        if (readings.size < 2 || mean <= 0.0) return null
        val variance = readings.sumOf { val d = it.mmol - mean; d * d } / readings.size
        return (sqrt(variance) / mean * 100.0).roundToInt()
    }

    private fun detectIssues(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
        unit: GlucoseUnit,
        coverage: Int,
        cv: Int?,
        comparison: WeekComparison?,
    ): List<ReportIssue> {
        val issues = mutableListOf<ReportIssue>()

        // 1. Urgent lows (< 3.0 mmol/L or below sensor range).
        val urgentReadings = week.filter { it.urgentLow() }
        if (urgentReadings.isNotEmpty()) {
            val days = urgentReadings.map { Instant.ofEpochMilli(it.timeMillis).atZone(zone).toLocalDate() }.distinct().sorted()
            var episodes = 1
            for (i in 1 until urgentReadings.size) {
                if (urgentReadings[i].timeMillis - urgentReadings[i - 1].timeMillis > URGENT_EPISODE_GAP_MILLIS) {
                    episodes++
                }
            }
            val lowest = urgentReadings.minBy { it.mmol }
            val lowestText = "${unit.reading(lowest)} ${unit.label}"
            val detail = when (episodes) {
                1 -> "Urgent low on ${formatDays(days)} (lowest $lowestText)."
                2 -> "Urgent lows twice on ${formatDays(days)} (lowest $lowestText)."
                else -> "Urgent lows $episodes times on ${formatDays(days)} (lowest $lowestText)."
            }
            issues += ReportIssue(
                severity = IssueSeverity.HIGH,
                title = if (episodes == 1) "Urgent low" else "Urgent lows",
                detail = detail,
                suggestion = if (episodes == 1) {
                    "Discuss this with your diabetes care team."
                } else {
                    "Discuss these with your diabetes care team."
                },
            )
        }

        // 2. Overnight lows vs. likely sensor compression dips.
        detectOvernightLows(week, weekTreatments, zone, issues)

        // 3. Recurring daytime lows (2+ days) and highs across all periods (3+ days).
        val daytimeLows = listOf(DayPeriod.MORNING, DayPeriod.AFTERNOON, DayPeriod.EVENING)
            .associateWith { mutableSetOf<LocalDate>() }
        val highsByPeriod = DayPeriod.entries.associateWith { mutableSetOf<LocalDate>() }
        for (r in week) {
            val side = r.side()
            if (side == RangeSide.IN_RANGE) continue
            val zdt = Instant.ofEpochMilli(r.timeMillis).atZone(zone)
            val period = periodOf(zdt.hour)
            // Overnight (23:00–06:59) belongs to the evening's date so 23:30 and 01:30 count as one night,
            // including across DST transitions where subtracting elapsed hours would split a 25-hour night.
            val keyDate = periodDate(zdt, period)
            if (side == RangeSide.LOW && period != DayPeriod.OVERNIGHT) {
                daytimeLows.getValue(period) += keyDate
            } else if (side == RangeSide.HIGH) {
                highsByPeriod.getValue(period) += keyDate
            }
        }

        for ((period, dateSet) in daytimeLows) {
            if (dateSet.size >= 2) {
                val dates = dateSet.sorted()
                val severity = if (dates.size >= 4) IssueSeverity.HIGH else IssueSeverity.MODERATE
                issues += ReportIssue(
                    severity = severity,
                    title = "${period.adjective.replaceFirstChar { it.uppercase() }} lows",
                    detail = "You had ${period.adjective} lows on ${formatDays(dates)}.",
                    suggestion = "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
                )
            }
        }

        // 4. Rebound highs after treating lows (2+ episodes).
        detectReboundHighs(week, weekTreatments, zone)?.let { issues += it }

        // 5. Sustained highs (> 10.0 mmol/L continuously for 3+ hours, 2+ times).
        detectLongHighs(week, zone)?.let { issues += it }

        // 6. Recurring highs by time of day (3+ days in a period).
        for (period in DayPeriod.entries) {
            val dateSet = highsByPeriod.getValue(period)
            if (dateSet.size >= 3) {
                val dates = dateSet.sorted()
                val suggestion = if (period == DayPeriod.OVERNIGHT) {
                    "Discuss late meals or a lower overnight target with your diabetes care team."
                } else {
                    "Discuss bolusing earlier before meals or adjusting carb ratios with your diabetes care team."
                }
                issues += ReportIssue(
                    severity = IssueSeverity.MODERATE,
                    title = "${period.adjective.replaceFirstChar { it.uppercase() }} highs",
                    detail = "You had ${period.adjective} highs on ${formatDays(dates)}.",
                    suggestion = suggestion,
                )
            }
        }

        // 7. High variability (CV > 36%).
        if (cv != null && cv > HIGH_CV_PERCENT) {
            issues += ReportIssue(
                severity = IssueSeverity.MODERATE,
                title = "Wide glucose swings",
                detail = "Your glucose swung widely this week.",
                suggestion = "Discuss meal timing and hypo treatments with your diabetes care team.",
            )
        }

        // 8. Week-over-week time in range shift (>= 5 percentage points).
        if (comparison != null && abs(comparison.inRangeDeltaPercent) >= 5) {
            val up = comparison.inRangeDeltaPercent > 0
            val delta = abs(comparison.inRangeDeltaPercent)
            issues += ReportIssue(
                severity = IssueSeverity.INFO,
                title = if (up) "Time in range up $delta%" else "Time in range down $delta%",
                detail = if (up) {
                    "Up from ${comparison.priorInRangePercent}% last week."
                } else {
                    "Down from ${comparison.priorInRangePercent}% last week."
                },
            )
        }

        // 9. Signal gaps (3+ gaps over an hour, or coverage under 70%).
        var longGaps = 0
        for (i in 1 until week.size) {
            if (week[i].timeMillis - week[i - 1].timeMillis > SIGNAL_GAP_MILLIS) {
                longGaps++
            }
        }
        if (longGaps >= 3 || coverage < 70) {
            val detail = if (longGaps >= 3) {
                "Your sensor dropped out several times this week."
            } else {
                "Readings were missing for much of this week."
            }
            issues += ReportIssue(
                severity = IssueSeverity.INFO,
                title = "Missing readings",
                detail = detail,
                suggestion = "Make sure to keep your phone with you with Bluetooth on.",
            )
        }

        return issues.sortedBy { it.severity.ordinal }
    }

    private fun detectOvernightLows(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
        issues: MutableList<ReportIssue>,
    ) {
        val episodes = lowEpisodes(week)
        val sustainedNights = mutableSetOf<LocalDate>()
        val compressionNights = mutableSetOf<LocalDate>()

        for (ep in episodes) {
            val overnightReadings = ep.readings.filter {
                periodOf(Instant.ofEpochMilli(it.timeMillis).atZone(zone).hour) == DayPeriod.OVERNIGHT
            }
            if (overnightReadings.isEmpty()) continue
            val isCompression = overnightReadings.size == ep.readings.size &&
                isLikelyCompressionDip(week, ep, weekTreatments)
            if (isCompression) {
                val zdt = Instant.ofEpochMilli(ep.readings.first().timeMillis).atZone(zone)
                compressionNights += periodDate(zdt, DayPeriod.OVERNIGHT)
            } else {
                for (r in overnightReadings) {
                    val zdt = Instant.ofEpochMilli(r.timeMillis).atZone(zone)
                    sustainedNights += periodDate(zdt, DayPeriod.OVERNIGHT)
                }
            }
        }

        if (sustainedNights.size >= 2) {
            val dates = sustainedNights.sorted()
            val severity = if (dates.size >= 3) IssueSeverity.HIGH else IssueSeverity.MODERATE
            issues += ReportIssue(
                severity = severity,
                title = "Overnight lows",
                detail = "You had overnight lows on ${formatDays(dates)}.",
                suggestion = "Discuss a higher overnight target with your diabetes care team.",
            )
        }

        // Only count nights whose overnight lows were exclusively brief compression dips.
        val compressionOnly = compressionNights.filterNot { it in sustainedNights }.sorted()
        if (compressionOnly.size >= 2) {
            issues += ReportIssue(
                severity = IssueSeverity.INFO,
                title = "Brief overnight dips",
                detail = "You had short overnight dips that bounced right back on ${formatDays(compressionOnly)}.",
                suggestion = "Check if you were lying on your sensor.",
            )
        }
    }

    internal fun lowEpisodes(week: List<Reading>): List<LowEpisode> {
        val episodes = mutableListOf<LowEpisode>()
        var start = -1
        var list = mutableListOf<Reading>()
        for (i in week.indices) {
            val r = week[i]
            if (r.side() == RangeSide.LOW) {
                if (start >= 0 && r.timeMillis - list.last().timeMillis <= MAX_READING_GAP_MILLIS) {
                    list += r
                } else {
                    if (start >= 0) episodes += LowEpisode(start, start + list.size - 1, list)
                    start = i
                    list = mutableListOf(r)
                }
            } else if (start >= 0) {
                episodes += LowEpisode(start, start + list.size - 1, list)
                start = -1
                list = mutableListOf()
            }
        }
        if (start >= 0) episodes += LowEpisode(start, start + list.size - 1, list)
        return episodes
    }

    /**
     * A brief overnight dip (≤ 20 min) that drops sharply from in-range (≥ 1.5 mmol/L),
     * rebounds sharply within 20 min, and has no nearby Treated mark is typical of lying
     * on the sensor.
     */
    internal fun isLikelyCompressionDip(
        week: List<Reading>,
        ep: LowEpisode,
        weekTreatments: List<Long>,
    ): Boolean {
        val first = ep.readings.first()
        val last = ep.readings.last()
        if (last.timeMillis - first.timeMillis > COMPRESSION_MAX_DURATION_MILLIS) return false
        val before = week.getOrNull(ep.startIdx - 1) ?: return false
        val after = week.getOrNull(ep.endIdx + 1) ?: return false
        if (first.timeMillis - before.timeMillis > COMPRESSION_NEIGHBOR_MILLIS) return false
        if (after.timeMillis - last.timeMillis > COMPRESSION_NEIGHBOR_MILLIS) return false
        if (before.side() == RangeSide.LOW || after.side() == RangeSide.LOW) return false
        val lowest = ep.readings.minOf { it.mmol }
        if (before.mmol - lowest < COMPRESSION_DELTA_MMOL) return false
        if (after.mmol - lowest < COMPRESSION_DELTA_MMOL) return false
        val treatedNearby = weekTreatments.any {
            it in (first.timeMillis - REBOUND_PRE_WINDOW_MILLIS)..(last.timeMillis + COMPRESSION_NEIGHBOR_MILLIS)
        }
        return !treatedNearby
    }

    private fun detectReboundHighs(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
    ): ReportIssue? {
        if (weekTreatments.size < 2) return null
        val highStarts = highEpisodeStarts(week, REBOUND_EPISODE_GAP_MILLIS)
        val matchedRebounds = linkedMapOf<Long, LocalDate>()
        for (t in weekTreatments) {
            val alreadyHigh = week.any {
                it.timeMillis in (t - REBOUND_PRE_WINDOW_MILLIS)..(t + REBOUND_MIN_MILLIS - 1) &&
                    it.side() == RangeSide.HIGH
            }
            if (alreadyHigh) continue
            val reboundStart = highStarts.firstOrNull {
                it in (t + REBOUND_MIN_MILLIS)..(t + REBOUND_MAX_MILLIS)
            } ?: continue
            matchedRebounds.putIfAbsent(reboundStart, Instant.ofEpochMilli(t).atZone(zone).toLocalDate())
        }
        if (matchedRebounds.size < 2) return null
        val days = matchedRebounds.values.distinct().sorted()
        return ReportIssue(
            severity = IssueSeverity.MODERATE,
            title = "Highs after treating lows",
            detail = "You had highs after treating lows on ${formatDays(days)}.",
            suggestion = "Discuss smaller hypo treatments with your diabetes care team.",
        )
    }

    /** Start timestamps of high episodes (adjacent highs separated by at most [maxGapMillis]). */
    private fun highEpisodeStarts(week: List<Reading>, maxGapMillis: Long): List<Long> {
        val starts = mutableListOf<Long>()
        var lastHigh: Long? = null
        for (r in week) {
            if (r.side() == RangeSide.HIGH) {
                if (lastHigh == null || r.timeMillis - lastHigh > maxGapMillis) {
                    starts += r.timeMillis
                }
                lastHigh = r.timeMillis
            }
        }
        return starts
    }

    private fun detectLongHighs(
        week: List<Reading>,
        zone: ZoneId,
    ): ReportIssue? {
        val runDates = mutableListOf<LocalDate>()
        var runStart: Long? = null
        var runEnd: Long? = null
        fun flush() {
            val s = runStart ?: return
            val e = runEnd ?: return
            if (e - s >= LONG_HIGH_MILLIS) {
                runDates += Instant.ofEpochMilli(s).atZone(zone).toLocalDate()
            }
            runStart = null
            runEnd = null
        }
        for (r in week) {
            if (r.side() == RangeSide.HIGH) {
                val prev = runEnd
                if (prev != null && r.timeMillis - prev <= MAX_READING_GAP_MILLIS) {
                    runEnd = r.timeMillis
                } else {
                    flush()
                    runStart = r.timeMillis
                    runEnd = r.timeMillis
                }
            } else {
                flush()
            }
        }
        flush()
        if (runDates.size < 2) return null
        val days = runDates.distinct().sorted()
        return ReportIssue(
            severity = IssueSeverity.MODERATE,
            title = "Sustained highs",
            detail = "Sustained highs for over 3 hours on ${formatDays(days)}.",
            suggestion = "Check your infusion set as soon as you notice you're high, and discuss using Boost sooner with your diabetes care team.",
        )
    }

    internal fun periodDate(zdt: ZonedDateTime, period: DayPeriod): LocalDate =
        if (period == DayPeriod.OVERNIGHT && zdt.hour < 7) zdt.toLocalDate().minusDays(1) else zdt.toLocalDate()

    internal fun periodOf(hour: Int): DayPeriod = when (hour) {
        in 7..11 -> DayPeriod.MORNING
        in 12..16 -> DayPeriod.AFTERNOON
        in 17..22 -> DayPeriod.EVENING
        else -> DayPeriod.OVERNIGHT
    }

    internal fun formatDays(dates: List<LocalDate>): String {
        val duplicateWeekday = dates.map { it.dayOfWeek }.distinct().size < dates.size
        val fmt = DateTimeFormatter.ofPattern("MMM d", Locale.US)
        val names = if (duplicateWeekday) {
            dates.map { it.format(fmt) }
        } else {
            dates.map { it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US) }
        }
        return when (names.size) {
            1 -> names[0]
            2 -> "${names[0]} and ${names[1]}"
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
    }
}
