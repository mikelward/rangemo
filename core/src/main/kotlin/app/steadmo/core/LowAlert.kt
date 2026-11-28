package app.steadmo.core

import kotlin.math.round

/**
 * User-configurable thresholds for low glucose alarms (SPEC.md §4.8).
 * Stored in mmol/L whatever unit the user displays.
 */
data class LowAlertConfig(
    val lowMmol: Double = LOW_MMOL,
    val urgentLowMmol: Double = URGENT_LOW_MMOL,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
) {
    val snoozeMillis: Long get() = snoozeMinutes * 60_000L

    /** Clamps values to safe bounds and guarantees [lowMmol] stays at least [MIN_GAP_MMOL] above [urgentLowMmol]. */
    fun normalized(): LowAlertConfig {
        val urgent = snap(urgentLowMmol).coerceIn(MIN_URGENT_MMOL, MAX_URGENT_MMOL)
        val low = snap(lowMmol).coerceIn(maxOf(MIN_LOW_MMOL, snap(urgent + MIN_GAP_MMOL)), MAX_LOW_MMOL)
        val snooze = if (snoozeMinutes in SNOOZE_OPTIONS) snoozeMinutes else DEFAULT_SNOOZE_MINUTES
        return LowAlertConfig(lowMmol = low, urgentLowMmol = urgent, snoozeMinutes = snooze)
    }

    /** Steps [lowMmol]; lowering stops at [urgentLowMmol] + [MIN_GAP_MMOL] and never silently lowers urgent low. */
    fun stepLow(deltaSteps: Int): LowAlertConfig {
        val min = maxOf(MIN_LOW_MMOL, snap(urgentLowMmol + MIN_GAP_MMOL))
        val next = snap(lowMmol + deltaSteps * STEP_MMOL).coerceIn(min, MAX_LOW_MMOL)
        return copy(lowMmol = next).normalized()
    }

    /** Steps [urgentLowMmol]; raising pushes [lowMmol] up if needed to keep [MIN_GAP_MMOL] separation. */
    fun stepUrgent(deltaSteps: Int): LowAlertConfig {
        val next = snap(urgentLowMmol + deltaSteps * STEP_MMOL).coerceIn(MIN_URGENT_MMOL, MAX_URGENT_MMOL)
        val adjustedLow = maxOf(lowMmol, snap(next + MIN_GAP_MMOL))
        return copy(lowMmol = adjustedLow, urgentLowMmol = next).normalized()
    }

    fun canDecreaseLow(): Boolean = lowMmol > maxOf(MIN_LOW_MMOL, snap(urgentLowMmol + MIN_GAP_MMOL)) + EPSILON
    fun canIncreaseLow(): Boolean = lowMmol < MAX_LOW_MMOL - EPSILON
    fun canDecreaseUrgent(): Boolean = urgentLowMmol > MIN_URGENT_MMOL + EPSILON
    fun canIncreaseUrgent(): Boolean = urgentLowMmol < MAX_URGENT_MMOL - EPSILON

    /** Compact summary for Settings, in the user's chosen [unit]. */
    fun summary(unit: GlucoseUnit): String =
        "Below ${unit.value(lowMmol)} · Urgent below ${unit.value(urgentLowMmol)}" +
            if (snoozeMinutes != DEFAULT_SNOOZE_MINUTES) " · $snoozeMinutes min snooze" else ""

    companion object {
        const val STEP_MMOL = 0.1
        const val MIN_GAP_MMOL = 0.3
        const val MIN_LOW_MMOL = 3.3
        const val MAX_LOW_MMOL = 5.5
        const val MIN_URGENT_MMOL = 2.8
        const val MAX_URGENT_MMOL = 4.0
        const val DEFAULT_SNOOZE_MINUTES = 15
        val SNOOZE_OPTIONS = listOf(10, 15, 20, 30)
        private const val EPSILON = 1e-6

        private fun snap(mmol: Double): Double = round(mmol * 10.0) / 10.0
    }
}

/**
 * Steadmo's low alert below [LowAlertConfig.lowMmol] (default 3.9 mmol/L / 70 mg/dL)
 * when not urgently low (SPEC.md §4.8): sounds as a looping alarm on its own
 * alarm-stream channel until Treated, Ease-off or Snooze 5 min. Snooze 5 min
 * (or swipe) quiets Low for [QUICK_SNOOZE_MILLIS]; Ease-off quiets Low for
 * [LowAlertConfig.snoozeMillis] without snoozing Urgent Low; Treated snoozes
 * both for [LowAlertConfig.snoozeMillis] and stays quiet afterwards while
 * glucose is visibly rising.
 */
object LowAlert {
    const val SNOOZE_MILLIS = LowAlertConfig.DEFAULT_SNOOZE_MINUTES * 60_000L

    enum class Decision { ALERT, KEEP, SNOOZED, RECOVERING, SUPERSEDED, CLEAR }

    fun decide(
        latest: Reading,
        trend: Trend?,
        acknowledgedAt: Long?,
        lastAlertedAt: Long?,
        treatedAt: Long?,
        now: Long = latest.timeMillis,
        config: LowAlertConfig = LowAlertConfig(),
        snoozedAt: Long? = null,
        quickSnoozeMillis: Long = QUICK_SNOOZE_MILLIS,
    ): Decision {
        if (!latest.belowThreshold(config.lowMmol)) return Decision.CLEAR
        if (UrgentLow.isUrgent(latest, trend, config)) return Decision.SUPERSEDED
        if (snoozedAt != null && now - snoozedAt in 0 until quickSnoozeMillis) return Decision.SNOOZED
        if (acknowledgedAt != null && now - acknowledgedAt in 0 until config.snoozeMillis) return Decision.SNOOZED
        if (treatedAt != null && now - treatedAt in 0 until config.snoozeMillis) return Decision.SNOOZED
        if (Treatment.isRecovering(trend, treatedAt, now)) return Decision.RECOVERING
        if (lastAlertedAt != null && now - lastAlertedAt in 0 until config.snoozeMillis) return Decision.KEEP
        return Decision.ALERT
    }

    /**
     * Whether tapping Ease-off from Steadmo, the widget, or the status notification
     * should snooze the Low alarm (never blocking Urgent low; SPEC.md §4.8).
     */
    fun snoozeOnEaseOff(
        latest: Reading?,
        lowShowing: Boolean,
        now: Long,
        staleMillis: Long,
        config: LowAlertConfig = LowAlertConfig(),
    ): Boolean {
        val freshLatest = latest?.takeIf { now - it.timeMillis in 0 until staleMillis }
        return lowShowing || (freshLatest != null && freshLatest.belowThreshold(config.lowMmol))
    }
}
