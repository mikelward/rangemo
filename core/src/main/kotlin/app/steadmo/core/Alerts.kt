package app.steadmo.core

import java.util.Locale
import kotlin.math.abs

const val LOW_MMOL = 3.9
const val HIGH_MMOL = 10.0

/** Short snooze when dismissing an alarm without acting (0 = Off, re-alerts on next reading). */
const val DEFAULT_SWIPE_SNOOZE_MINUTES = 5
val SWIPE_SNOOZE_OPTIONS = listOf(0, 1, 2, 3, 4, 5)
const val QUICK_SNOOZE_MILLIS = DEFAULT_SWIPE_SNOOZE_MINUTES * 60_000L

fun normalizeSwipeSnoozeMinutes(minutes: Int): Int =
    if (minutes in SWIPE_SNOOZE_OPTIONS) minutes else DEFAULT_SWIPE_SNOOZE_MINUTES

enum class AlertKind { FALLING_FAST, RISING_FAST, LOW_SOON, HIGH_SOON }

/** A trend alert: what is happening, and when it will matter. */
data class TrendAlert(val kind: AlertKind, val arrow: TrendArrow, val title: String, val text: String)

/**
 * Decides when a trend is worth interrupting for (SPEC.md §4.2). A double
 * arrow alerts; so does a projected crossing of [LOW_MMOL] within 20 minutes
 * or of [HIGH_MMOL] within 15. Each kind repeats at most every [REPEAT_MILLIS].
 */
class AlertPolicy(private val lastAlerted: MutableMap<AlertKind, Long> = mutableMapOf()) {

    /**
     * [treatedAt]: the latest "Treated", which holds off the rise it explains and snoozes low alerts.
     * [easeOffAt]: the latest Ease-off action, which snoozes low trend alerts for [LowAlertConfig.snoozeMillis].
     * [boostAt]: the latest Boost action, which snoozes high trend alerts for [HighAlertConfig.snoozeMillis].
     */
    fun evaluate(
        latest: Reading,
        trend: Trend?,
        unit: GlucoseUnit = GlucoseUnit.MMOL,
        treatedAt: Long? = null,
        highConfig: HighAlertConfig = HighAlertConfig(),
        highSince: Long? = null,
        lowConfig: LowAlertConfig = LowAlertConfig(),
        easeOffAt: Long? = null,
        boostAt: Long? = null,
    ): TrendAlert? {
        val alert = applying(latest, trend, unit, highConfig, highSince, lowConfig) ?: return null
        if (Treatment.explains(alert.kind, treatedAt, latest.timeMillis)) return null
        if (alert.kind.isLow) {
            if (treatedAt != null && latest.timeMillis - treatedAt in 0 until lowConfig.snoozeMillis) return null
            if (easeOffAt != null && latest.timeMillis - easeOffAt in 0 until lowConfig.snoozeMillis) return null
        } else {
            if (boostAt != null && latest.timeMillis - boostAt in 0 until highConfig.snoozeMillis) return null
        }
        val last = lastAlerted[alert.kind]
        if (last != null && latest.timeMillis - last in 0 until REPEAT_MILLIS) return null
        lastAlerted[alert.kind] = latest.timeMillis
        return alert
    }

    /**
     * The alert [latest] and [trend] call for, ignoring repeat limits: what a
     * shown alert must still match to stay up.
     */
    fun applying(
        latest: Reading,
        trend: Trend?,
        unit: GlucoseUnit = GlucoseUnit.MMOL,
        highConfig: HighAlertConfig = HighAlertConfig(),
        highSince: Long? = null,
        lowConfig: LowAlertConfig = LowAlertConfig(),
    ): TrendAlert? {
        trend ?: return null
        if (latest.bound != null) return null
        if (UrgentLow.isUrgent(latest, trend, lowConfig)) return null
        if (VeryHigh.isVeryHigh(latest, highConfig) && !trend.arrow.isFalling) return null
        if (HighAlert.isStuckHigh(latest, trend, highSince, highConfig)) return null
        return candidate(latest, trend, unit, lowConfig)
    }

    private fun candidate(latest: Reading, trend: Trend, unit: GlucoseUnit, lowConfig: LowAlertConfig): TrendAlert? {
        val rate = trend.mmolPerMinute
        val value = unit.reading(latest)
        val rateText = "${unit.rate(rate)}/min"

        // From the line itself too (e.g. 3.9, or 70 mg/dL), heading below it now.
        if (rate < 0 && !latest.belowThreshold(lowConfig.lowMmol)) {
            TrendCalculator.minutesUntil(maxOf(latest.mmol, lowConfig.lowMmol), lowConfig.lowMmol, rate, horizonMinutes = 20)?.coerceAtLeast(1)?.let { minutes ->
                return TrendAlert(AlertKind.LOW_SOON, trend.arrow, "Low in about $minutes min",
                    "$value, $rateText. Heading below ${unit.value(lowConfig.lowMmol)}.")
            }
        }
        if (trend.arrow == TrendArrow.DOUBLE_DOWN) {
            return TrendAlert(AlertKind.FALLING_FAST, trend.arrow, "Falling fast: $value",
                "$rateText, ${unit.value(abs(rate) * 30)} ${unit.label} in 30 min at this rate.")
        }
        if (rate > 0 && !aboveHigh(latest.mmol)) {
            TrendCalculator.minutesUntil(minOf(latest.mmol, HIGH_MMOL), HIGH_MMOL, rate, horizonMinutes = 15)?.coerceAtLeast(1)?.let { minutes ->
                if (trend.arrow == TrendArrow.UP || trend.arrow == TrendArrow.DOUBLE_UP) {
                    return TrendAlert(AlertKind.HIGH_SOON, trend.arrow, "High in about $minutes min",
                        "$value, $rateText. Heading above ${unit.value(HIGH_MMOL)}.")
                }
            }
        }
        if (trend.arrow == TrendArrow.DOUBLE_UP) {
            return TrendAlert(AlertKind.RISING_FAST, trend.arrow, "Rising fast: $value",
                "$rateText, +${unit.value(rate * 30)} ${unit.label} in 30 min at this rate.")
        }
        return null
    }

    companion object {
        const val REPEAT_MILLIS = 30 * 60_000L

        fun fmt(mmol: Double): String = String.format(Locale.US, "%.1f", mmol)
        fun fmt2(mmol: Double): String = String.format(Locale.US, "%.2f", mmol)
    }
}
