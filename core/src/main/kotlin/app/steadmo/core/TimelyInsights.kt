package app.steadmo.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Recurring low/high pattern that can trigger a timely insight before the weekly report (`SPEC.md` §4.16). */
enum class TimelyInsightKind {
    URGENT_LOWS,
    OVERNIGHT_LOWS,
    OVERNIGHT_COMPRESSION,
    MORNING_LOWS,
    AFTERNOON_LOWS,
    EVENING_LOWS,
    REBOUND_HIGHS,
    SUSTAINED_HIGHS,
    OVERNIGHT_HIGHS,
    MORNING_HIGHS,
    AFTERNOON_HIGHS,
    EVENING_HIGHS,
}

/**
 * A single recurring-pattern insight surfaced calmly after glucose returns to range
 * (never during an active low/high alarm or overnight) in addition to the weekly report.
 */
data class TimelyInsight(
    val kind: TimelyInsightKind,
    val severity: WeeklyReport.IssueSeverity,
    val title: String,
    val detail: String,
    val suggestion: String? = null,
    val detectedAt: Long,
)

/**
 * Detects recurring low and high patterns across 2–3+ days in the last 7 days so Steadmo
 * can surface a quiet notification and dismissible home-screen card shortly after recovery
 * instead of waiting for the weekly report (`SPEC.md` §4.16).
 *
 * Strictly factual observations paired with care-team discussion prompts or device checks;
 * never dosing advice.
 */
object TimelyInsights {
    /** Earliest local hour (inclusive) when a timely insight may appear. */
    const val QUIET_END_HOUR = 8

    /** Latest local hour (exclusive) when a timely insight may appear (22:00–07:59 is quiet). */
    const val QUIET_START_HOUR = 22

    /** Maximum age of the latest qualifying episode so insights react to recent events (including overnight lows at 08:00). */
    const val RECENT_EPISODE_WINDOW_MILLIS = 12 * 60 * 60_000L

    /** At most one timely insight across all kinds per 24 hours. */
    const val GLOBAL_COOLDOWN_MILLIS = 24 * 60 * 60_000L

    /** Cooldown before repeating the same pattern kind (3 days). */
    const val KIND_COOLDOWN_MILLIS = 3 * 24 * 60 * 60_000L

    /** How long an undismissed home-screen insight card stays visible before expiring. */
    const val CARD_TTL_MILLIS = 24 * 60 * 60_000L

    /** Latest reading must be at most 10 minutes old to confirm glucose is currently calm and in range. */
    const val FRESH_READING_MILLIS = 10 * 60_000L

    private data class Candidate(
        val kind: TimelyInsightKind,
        val severity: WeeklyReport.IssueSeverity,
        val title: String,
        val detail: String,
        val suggestion: String?,
        val latestEpisodeAt: Long,
    )

    private data class HighEpisode(
        val startMillis: Long,
        val endMillis: Long,
    )

    /**
     * Evaluates recent readings and hypo treatments and returns the highest-priority
     * eligible recurring insight, or null if none should be shown right now.
     */
    fun evaluate(
        readings: List<Reading>,
        now: Long,
        zone: ZoneId,
        unit: GlucoseUnit = GlucoseUnit.MMOL,
        treatments: List<Long> = emptyList(),
        lowConfig: LowAlertConfig = LowAlertConfig(),
        highConfig: HighAlertConfig = HighAlertConfig(),
        trend: Trend? = null,
        lastShownAt: Long? = null,
        lastShownByKind: Map<TimelyInsightKind, Long> = emptyMap(),
    ): TimelyInsight? {
        if (lastShownAt != null && now - lastShownAt in 0 until GLOBAL_COOLDOWN_MILLIS) return null

        val localHour = Instant.ofEpochMilli(now).atZone(zone).hour
        if (localHour < QUIET_END_HOUR || localHour >= QUIET_START_HOUR) return null

        val periodStart = now - WeeklyReport.WINDOW_MILLIS
        val week = readings.filter { it.timeMillis in periodStart..now }.sortedBy { it.timeMillis }
        val latest = week.lastOrNull() ?: return null
        if (now - latest.timeMillis > FRESH_READING_MILLIS) return null
        if (!isCalmInRange(latest, trend, lowConfig, highConfig)) return null

        val weekTreatments = treatments.filter { it in periodStart..now }.sorted()
        val candidates = collectCandidates(week, weekTreatments, zone, unit)
            .filter { isEligible(it, now, lastShownByKind) }
            .sortedWith(
                compareBy<Candidate>({ it.severity.ordinal })
                    .thenByDescending { it.latestEpisodeAt }
                    .thenBy { it.kind.ordinal },
            )

        val winner = candidates.firstOrNull() ?: return null
        return TimelyInsight(
            kind = winner.kind,
            severity = winner.severity,
            title = winner.title,
            detail = winner.detail,
            suggestion = winner.suggestion,
            detectedAt = now,
        )
    }

    /** True while [insight] should still be shown as a home-screen card at [now]. */
    fun isActiveCard(insight: TimelyInsight, now: Long): Boolean =
        now - insight.detectedAt in 0 until CARD_TTL_MILLIS

    fun notificationTitle(insight: TimelyInsight): String = "Insight · ${insight.title}"

    fun notificationBody(insight: TimelyInsight): String =
        listOfNotNull(insight.detail, insight.suggestion).joinToString(" ")

    private fun isCalmInRange(
        latest: Reading,
        trend: Trend?,
        lowConfig: LowAlertConfig,
        highConfig: HighAlertConfig,
    ): Boolean {
        if (latest.side() != RangeSide.IN_RANGE) return false
        if (latest.belowThreshold(lowConfig.lowMmol) || latest.aboveThreshold(highConfig.stuckHighMmol)) return false
        if (trend != null) {
            if (trend.arrow == TrendArrow.DOUBLE_DOWN || trend.arrow == TrendArrow.DOUBLE_UP) return false
            if (UrgentLow.minutesUntil(latest, trend, lowConfig) != null) return false
            val lowTarget = maxOf(LOW_MMOL, lowConfig.lowMmol)
            val highTarget = minOf(HIGH_MMOL, highConfig.stuckHighMmol)
            if (TrendCalculator.minutesUntil(latest.mmol, lowTarget, trend.mmolPerMinute, horizonMinutes = 20) != null) {
                return false
            }
            if (TrendCalculator.minutesUntil(latest.mmol, highTarget, trend.mmolPerMinute, horizonMinutes = 15) != null) {
                return false
            }
        }
        return true
    }

    private fun isEligible(
        candidate: Candidate,
        now: Long,
        lastShownByKind: Map<TimelyInsightKind, Long>,
    ): Boolean {
        if (now - candidate.latestEpisodeAt !in 0..RECENT_EPISODE_WINDOW_MILLIS) return false
        val previous = lastShownByKind[candidate.kind] ?: return true
        if (now - previous in 0 until KIND_COOLDOWN_MILLIS) return false
        return candidate.latestEpisodeAt > previous
    }

    private fun collectCandidates(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
        unit: GlucoseUnit,
    ): List<Candidate> {
        val out = mutableListOf<Candidate>()

        // 1. Recurring urgent lows (2+ distinct episodes in 7 days).
        detectUrgentLows(week, zone, unit)?.let { out += it }

        // 2. Overnight lows vs. likely sensor compression dips (2+ nights).
        detectOvernightLows(week, weekTreatments, zone, out)

        // 3. Daytime recurring lows (2+ days) and highs across all periods (3+ days).
        val daytimeLowDates = listOf(
            WeeklyReport.DayPeriod.MORNING,
            WeeklyReport.DayPeriod.AFTERNOON,
            WeeklyReport.DayPeriod.EVENING,
        ).associateWith { mutableSetOf<LocalDate>() }
        val daytimeLowLatest = mutableMapOf<WeeklyReport.DayPeriod, Long>()
        val highDates = WeeklyReport.DayPeriod.entries.associateWith { mutableSetOf<LocalDate>() }
        val highLatest = mutableMapOf<WeeklyReport.DayPeriod, Long>()

        for (r in week) {
            val side = r.side()
            if (side == RangeSide.IN_RANGE) continue
            val zdt = Instant.ofEpochMilli(r.timeMillis).atZone(zone)
            val period = WeeklyReport.periodOf(zdt.hour)
            val keyDate = WeeklyReport.periodDate(zdt, period)
            if (side == RangeSide.LOW && period != WeeklyReport.DayPeriod.OVERNIGHT) {
                daytimeLowDates.getValue(period) += keyDate
                daytimeLowLatest[period] = maxOf(daytimeLowLatest[period] ?: Long.MIN_VALUE, r.timeMillis)
            } else if (side == RangeSide.HIGH) {
                highDates.getValue(period) += keyDate
                highLatest[period] = maxOf(highLatest[period] ?: Long.MIN_VALUE, r.timeMillis)
            }
        }

        for ((period, dateSet) in daytimeLowDates) {
            if (dateSet.size >= 2) {
                val dates = dateSet.sorted()
                val severity = if (dates.size >= 4) WeeklyReport.IssueSeverity.HIGH else WeeklyReport.IssueSeverity.MODERATE
                out += Candidate(
                    kind = lowKindFor(period),
                    severity = severity,
                    title = "${period.adjective.replaceFirstChar { it.uppercase() }} lows",
                    detail = "You had ${period.adjective} lows on ${WeeklyReport.formatDays(dates)}.",
                    suggestion = "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
                    latestEpisodeAt = daytimeLowLatest.getValue(period),
                )
            }
        }

        // 4. Rebound highs after treating lows (2+ episodes).
        detectReboundHighs(week, weekTreatments, zone)?.let { out += it }

        // 5. Sustained highs (> 10.0 mmol/L continuously for 3+ hours, 2+ episodes).
        detectSustainedHighs(week, zone)?.let { out += it }

        // 6. Recurring highs by time of day (3+ days in a period).
        for (period in WeeklyReport.DayPeriod.entries) {
            val dateSet = highDates.getValue(period)
            if (dateSet.size >= 3) {
                val dates = dateSet.sorted()
                val suggestion = if (period == WeeklyReport.DayPeriod.OVERNIGHT) {
                    "Discuss late meals or a lower overnight target with your diabetes care team."
                } else {
                    "Discuss bolusing earlier before meals or adjusting carb ratios with your diabetes care team."
                }
                out += Candidate(
                    kind = highKindFor(period),
                    severity = WeeklyReport.IssueSeverity.MODERATE,
                    title = "${period.adjective.replaceFirstChar { it.uppercase() }} highs",
                    detail = "You had ${period.adjective} highs on ${WeeklyReport.formatDays(dates)}.",
                    suggestion = suggestion,
                    latestEpisodeAt = highLatest.getValue(period),
                )
            }
        }

        return out
    }

    private fun detectUrgentLows(
        week: List<Reading>,
        zone: ZoneId,
        unit: GlucoseUnit,
    ): Candidate? {
        val urgentReadings = week.filter { it.urgentLow() }
        if (urgentReadings.isEmpty()) return null
        var episodes = 1
        for (i in 1 until urgentReadings.size) {
            if (urgentReadings[i].timeMillis - urgentReadings[i - 1].timeMillis > WeeklyReport.URGENT_EPISODE_GAP_MILLIS) {
                episodes++
            }
        }
        if (episodes < 2) return null
        val days = urgentReadings.map { Instant.ofEpochMilli(it.timeMillis).atZone(zone).toLocalDate() }.distinct().sorted()
        val lowest = urgentReadings.minBy { it.mmol }
        val lowestText = "${unit.reading(lowest)} ${unit.label}"
        val detail = if (episodes == 2) {
            "Urgent lows twice on ${WeeklyReport.formatDays(days)} (lowest $lowestText)."
        } else {
            "Urgent lows $episodes times on ${WeeklyReport.formatDays(days)} (lowest $lowestText)."
        }
        return Candidate(
            kind = TimelyInsightKind.URGENT_LOWS,
            severity = WeeklyReport.IssueSeverity.HIGH,
            title = "Urgent lows",
            detail = detail,
            suggestion = "Discuss these with your diabetes care team.",
            latestEpisodeAt = urgentReadings.last().timeMillis,
        )
    }

    private fun detectOvernightLows(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
        out: MutableList<Candidate>,
    ) {
        val episodes = WeeklyReport.lowEpisodes(week)
        val sustainedNights = mutableSetOf<LocalDate>()
        var latestSustainedAt = Long.MIN_VALUE
        val compressionNightLatest = linkedMapOf<LocalDate, Long>()

        for (ep in episodes) {
            val overnightReadings = ep.readings.filter {
                WeeklyReport.periodOf(Instant.ofEpochMilli(it.timeMillis).atZone(zone).hour) == WeeklyReport.DayPeriod.OVERNIGHT
            }
            if (overnightReadings.isEmpty()) continue
            val isCompression = overnightReadings.size == ep.readings.size &&
                WeeklyReport.isLikelyCompressionDip(week, ep, weekTreatments)
            if (isCompression) {
                val zdt = Instant.ofEpochMilli(ep.readings.first().timeMillis).atZone(zone)
                val night = WeeklyReport.periodDate(zdt, WeeklyReport.DayPeriod.OVERNIGHT)
                val epEnd = ep.readings.last().timeMillis
                compressionNightLatest[night] = maxOf(compressionNightLatest[night] ?: Long.MIN_VALUE, epEnd)
            } else {
                for (r in overnightReadings) {
                    val zdt = Instant.ofEpochMilli(r.timeMillis).atZone(zone)
                    sustainedNights += WeeklyReport.periodDate(zdt, WeeklyReport.DayPeriod.OVERNIGHT)
                    latestSustainedAt = maxOf(latestSustainedAt, r.timeMillis)
                }
            }
        }

        if (sustainedNights.size >= 2) {
            val dates = sustainedNights.sorted()
            val severity = if (dates.size >= 3) WeeklyReport.IssueSeverity.HIGH else WeeklyReport.IssueSeverity.MODERATE
            out += Candidate(
                kind = TimelyInsightKind.OVERNIGHT_LOWS,
                severity = severity,
                title = "Overnight lows",
                detail = "You had overnight lows on ${WeeklyReport.formatDays(dates)}.",
                suggestion = "Discuss a higher overnight target with your diabetes care team.",
                latestEpisodeAt = latestSustainedAt,
            )
        }

        val compressionOnly = compressionNightLatest.filterKeys { it !in sustainedNights }
        if (compressionOnly.size >= 2) {
            val dates = compressionOnly.keys.sorted()
            out += Candidate(
                kind = TimelyInsightKind.OVERNIGHT_COMPRESSION,
                severity = WeeklyReport.IssueSeverity.INFO,
                title = "Brief overnight dips",
                detail = "You had short overnight dips that bounced right back on ${WeeklyReport.formatDays(dates)}.",
                suggestion = "Check if you were lying on your sensor.",
                latestEpisodeAt = compressionOnly.values.max(),
            )
        }
    }

    private fun detectReboundHighs(
        week: List<Reading>,
        weekTreatments: List<Long>,
        zone: ZoneId,
    ): Candidate? {
        if (weekTreatments.size < 2) return null
        val episodes = highEpisodes(week, WeeklyReport.REBOUND_EPISODE_GAP_MILLIS)
        val matched = linkedMapOf<HighEpisode, LocalDate>()
        for (t in weekTreatments) {
            val alreadyHigh = week.any {
                it.timeMillis in (t - WeeklyReport.REBOUND_PRE_WINDOW_MILLIS)..(t + WeeklyReport.REBOUND_MIN_MILLIS - 1) &&
                    it.side() == RangeSide.HIGH
            }
            if (alreadyHigh) continue
            val rebound = episodes.firstOrNull {
                it.startMillis in (t + WeeklyReport.REBOUND_MIN_MILLIS)..(t + WeeklyReport.REBOUND_MAX_MILLIS)
            } ?: continue
            matched.putIfAbsent(rebound, Instant.ofEpochMilli(t).atZone(zone).toLocalDate())
        }
        if (matched.size < 2) return null
        val days = matched.values.distinct().sorted()
        return Candidate(
            kind = TimelyInsightKind.REBOUND_HIGHS,
            severity = WeeklyReport.IssueSeverity.MODERATE,
            title = "Highs after treating lows",
            detail = "You had highs after treating lows on ${WeeklyReport.formatDays(days)}.",
            suggestion = "Discuss smaller hypo treatments with your diabetes care team.",
            latestEpisodeAt = matched.keys.maxOf { it.endMillis },
        )
    }

    private fun detectSustainedHighs(
        week: List<Reading>,
        zone: ZoneId,
    ): Candidate? {
        val runs = mutableListOf<Pair<LocalDate, Long>>()
        var runStart: Long? = null
        var runEnd: Long? = null
        fun flush() {
            val s = runStart ?: return
            val e = runEnd ?: return
            if (e - s >= WeeklyReport.LONG_HIGH_MILLIS) {
                runs += Instant.ofEpochMilli(s).atZone(zone).toLocalDate() to e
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
        if (runs.size < 2) return null
        val days = runs.map { it.first }.distinct().sorted()
        return Candidate(
            kind = TimelyInsightKind.SUSTAINED_HIGHS,
            severity = WeeklyReport.IssueSeverity.MODERATE,
            title = "Sustained highs",
            detail = "Sustained highs for over 3 hours on ${WeeklyReport.formatDays(days)}.",
            suggestion = "Check your infusion set as soon as you notice you're high, and discuss using Boost sooner with your diabetes care team.",
            latestEpisodeAt = runs.maxOf { it.second },
        )
    }

    private fun highEpisodes(week: List<Reading>, maxGapMillis: Long): List<HighEpisode> {
        val out = mutableListOf<HighEpisode>()
        var start: Long? = null
        var last: Long? = null
        for (r in week) {
            if (r.side() == RangeSide.HIGH) {
                if (start == null || r.timeMillis - last!! > maxGapMillis) {
                    if (start != null) out += HighEpisode(start, last!!)
                    start = r.timeMillis
                }
                last = r.timeMillis
            }
        }
        if (start != null) out += HighEpisode(start, last!!)
        return out
    }

    private fun lowKindFor(period: WeeklyReport.DayPeriod): TimelyInsightKind = when (period) {
        WeeklyReport.DayPeriod.MORNING -> TimelyInsightKind.MORNING_LOWS
        WeeklyReport.DayPeriod.AFTERNOON -> TimelyInsightKind.AFTERNOON_LOWS
        WeeklyReport.DayPeriod.EVENING -> TimelyInsightKind.EVENING_LOWS
        WeeklyReport.DayPeriod.OVERNIGHT -> TimelyInsightKind.OVERNIGHT_LOWS
    }

    private fun highKindFor(period: WeeklyReport.DayPeriod): TimelyInsightKind = when (period) {
        WeeklyReport.DayPeriod.OVERNIGHT -> TimelyInsightKind.OVERNIGHT_HIGHS
        WeeklyReport.DayPeriod.MORNING -> TimelyInsightKind.MORNING_HIGHS
        WeeklyReport.DayPeriod.AFTERNOON -> TimelyInsightKind.AFTERNOON_HIGHS
        WeeklyReport.DayPeriod.EVENING -> TimelyInsightKind.EVENING_HIGHS
    }
}
