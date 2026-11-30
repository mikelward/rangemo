package app.rangemo.core

/** Below this, a low is urgent (the usual "urgent low" line, 54 mg/dL). */
const val URGENT_LOW_MMOL = 3.0

/** Below [thresholdMmol] (default 3.0 mmol/L / 54 mg/dL), or under the sensor's lowest reading. */
fun Reading.urgentLow(thresholdMmol: Double = URGENT_LOW_MMOL): Boolean =
    bound?.isLow == true || mmol < thresholdMmol - LINE_SLACK_MMOL

/**
 * Rangemo's urgent low alert (SPEC.md §4.8): sounds as a looping alarm on every
 * new reading while glucose is below [LowAlertConfig.urgentLowMmol], under the
 * sensor's range, or at or below [LowAlertConfig.lowMmol] and projected below
 * [LowAlertConfig.urgentLowMmol] within [SOON_HORIZON_MINUTES]. OK or Treated
 * quiets it for [SNOOZE_MILLIS]. It adds to CamAPS FX's alarms; it doesn't
 * replace them.
 */
object UrgentLow {
    const val SNOOZE_MILLIS = 15 * 60_000L

    /** Horizon for escalating a low reading that is falling toward [LowAlertConfig.urgentLowMmol]. */
    const val SOON_HORIZON_MINUTES = 20

    /** Ignored this long (no OK or Treated), the alarm takes over the screen. */
    const val ESCALATE_MILLIS = 5 * 60_000L

    /**
     * Minutes until a reading at or below [LowAlertConfig.lowMmol] reaches
     * [LowAlertConfig.urgentLowMmol] within [SOON_HORIZON_MINUTES], or null if
     * it isn't heading there soon (or is already below [LowAlertConfig.urgentLowMmol]).
     */
    fun minutesUntil(
        latest: Reading,
        trend: Trend?,
        config: LowAlertConfig = LowAlertConfig(),
    ): Int? {
        if (latest.bound != null || latest.urgentLow(config.urgentLowMmol)) return null
        if (latest.mmol > config.lowMmol + LINE_SLACK_MMOL) return null
        val rate = trend?.mmolPerMinute ?: return null
        if (rate >= 0) return null
        return TrendCalculator.minutesUntil(latest.mmol, config.urgentLowMmol, rate, horizonMinutes = SOON_HORIZON_MINUTES)
            ?.coerceAtLeast(1)
    }

    /** Whether [latest] and [trend] call for the urgent low alarm. */
    fun isUrgent(
        latest: Reading,
        trend: Trend? = null,
        config: LowAlertConfig = LowAlertConfig(),
    ): Boolean = latest.urgentLow(config.urgentLowMmol) || minutesUntil(latest, trend, config) != null

    /** Whether an alarm sounding since [alertingSince] has been ignored long enough by [now]. */
    fun escalates(alertingSince: Long?, now: Long): Boolean =
        alertingSince != null && now - alertingSince >= ESCALATE_MILLIS

    enum class Decision { ALERT, SNOOZED, CLEAR }

    fun decide(
        latest: Reading,
        acknowledgedAt: Long?,
        trend: Trend? = null,
        treatedAt: Long? = null,
        now: Long = latest.timeMillis,
        config: LowAlertConfig = LowAlertConfig(),
        snoozedAt: Long? = null,
        quickSnoozeMillis: Long = QUICK_SNOOZE_MILLIS,
    ): Decision = when {
        !isUrgent(latest, trend, config) -> Decision.CLEAR
        snoozedAt != null && now - snoozedAt in 0 until quickSnoozeMillis -> Decision.SNOOZED
        acknowledgedAt != null && now - acknowledgedAt in 0 until config.snoozeMillis -> Decision.SNOOZED
        treatedAt != null && now - treatedAt in 0 until config.snoozeMillis -> Decision.SNOOZED
        else -> Decision.ALERT
    }
}
