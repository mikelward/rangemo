package app.rangemo

import app.rangemo.core.Bound
import app.rangemo.core.CamapsStatus
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import app.rangemo.core.TrendCalculator

/** Fixed states for UI tests and screenshots, ending at [NOW]. */
object Samples {
    const val NOW = 1_764_250_000_000L

    val dump = NotificationDump(
        postTime = NOW,
        packageName = CAMAPS,
        channelId = "my_diabetes_info",
        viewTexts = listOf("CamAPS FX", "Auto mode", "On", "9.4", "mmol/L"),
        extrasTexts = emptyList(),
        images = listOf("arrow rotation=0.0 description=null pixels=1a2b3c"),
    )

    private val threeHours = listOf(
        6.1, 6.0, 5.9, 5.8, 5.8, 5.9, 6.2, 6.8, 7.6, 8.4, 9.0, 9.3, 9.2, 8.9, 8.5, 8.0, 7.5, 7.1,
        6.8, 6.6, 6.5, 6.6, 6.8, 7.0, 7.6, 8.2, 8.8, 9.4,
    )

    private fun state(values: List<Double>, mode: String = "On", lastBound: Bound? = null): GlucoseState {
        val readings = values.mapIndexed { i, v ->
            Reading(NOW - (values.size - 1 - i) * 5 * MINUTE, v, if (i == values.lastIndex) lastBound else null)
        }
        return GlucoseState(
            readings = readings,
            trend = TrendCalculator.trend(readings),
            status = CamapsStatus(values.last(), lastBound, GlucoseUnit.MMOL, mode),
            statusTime = NOW,
            camapsPackage = CAMAPS,
            lastDump = dump,
            listenerConnected = true,
        )
    }

    fun rising() = state(threeHours)
    fun fallingFast() = state(listOf(10.6, 9.6, 8.6, 7.6, 6.6, 5.6))
    fun low() = state(listOf(4.1, 3.8, 3.6, 3.5, 3.5, 3.5))
    fun single() = state(listOf(6.4))
    fun belowSensor() = state(listOf(3.4, 2.8, 2.2), lastBound = Bound.BELOW)

    /** The weekly report's week, ending Saturday 28 November 2026 at 11:00 UTC. */
    fun weeklySummary(): app.rangemo.core.WeeklyReport.Summary {
        val end = java.time.ZonedDateTime.of(2026, 11, 28, 11, 0, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        return app.rangemo.core.WeeklyReport.Summary(
            periodStart = end - app.rangemo.core.WeeklyReport.WINDOW_MILLIS,
            periodEnd = end,
            readingCount = 1940,
            coveragePercent = 96,
            averageMmol = 7.4,
            lowPercent = 6,
            veryLowPercent = 1,
            inRangePercent = 74,
            highPercent = 20,
            cvPercent = 33,
            treatmentCount = 2,
            comparison = app.rangemo.core.WeeklyReport.WeekComparison(
                priorInRangePercent = 69,
                inRangeDeltaPercent = 5,
                averageDeltaMmol = -0.3,
                lowDeltaPercent = 1,
                highDeltaPercent = -6,
            ),
            issues = listOf(
                app.rangemo.core.WeeklyReport.ReportIssue(
                    app.rangemo.core.WeeklyReport.IssueSeverity.HIGH,
                    "Overnight lows",
                    "You had overnight lows on Tue, Thu and Fri.",
                    "Discuss a higher overnight target with your diabetes care team.",
                ),
                app.rangemo.core.WeeklyReport.ReportIssue(
                    app.rangemo.core.WeeklyReport.IssueSeverity.MODERATE,
                    "Highs after treating lows",
                    "You had highs after treating lows on Tue and Fri.",
                    "Discuss smaller hypo treatments with your diabetes care team.",
                ),
                app.rangemo.core.WeeklyReport.ReportIssue(
                    app.rangemo.core.WeeklyReport.IssueSeverity.INFO,
                    "Time in range up 5%",
                    "Up from 69% last week.",
                ),
            ),
        )
    }

    /** The event history's "now": Sunday 29 November 2026, 15:00 UTC. */
    val HISTORY_NOW = java.time.ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    fun historyReadings() = listOf(
        Reading(HISTORY_NOW - 24 * 60 * MINUTE, 7.2),
        Reading(HISTORY_NOW - 120 * MINUTE, 3.1),
        Reading(HISTORY_NOW - 95 * MINUTE, 4.6),
        Reading(HISTORY_NOW - 45 * MINUTE, 6.8),
        Reading(HISTORY_NOW - 15 * MINUTE, 11.4),
    )

    fun historyEvents(): List<app.rangemo.core.HistoryEvent> {
        val primary = app.rangemo.core.EventSource.PRIMARY
        val camaps = app.rangemo.core.EventSource.CAMAPS
        return listOf(
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 24 * 60 * MINUTE, app.rangemo.core.EventType.AUTO_MODE_CHANGED, primary, detail = "On"),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 120 * MINUTE, app.rangemo.core.EventType.LOW, primary),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 118 * MINUTE, app.rangemo.core.EventType.TREATED, primary),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 95 * MINUTE, app.rangemo.core.EventType.BACK_IN_RANGE, primary),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 46 * MINUTE, app.rangemo.core.EventType.MEAL_TAPPED, primary, carbsGrams = 45.0),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 45 * MINUTE, app.rangemo.core.EventType.BOLUS_DELIVERED, camaps, carbsGrams = 45.0, bolusUnits = 3.6),
            app.rangemo.core.HistoryEvent(HISTORY_NOW - 15 * MINUTE, app.rangemo.core.EventType.BOOST_STARTED, camaps, detail = "1 h 30 min"),
        )
    }
}
