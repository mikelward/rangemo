package app.steadmo.core

import kotlin.math.round

/**
 * User-configurable thresholds for low glucose alarms (SPEC.md §4.8).
 * Stored in mmol/L whatever unit the user displays.
 */
data class LowAlertConfig(
    val lowMmol: Double = LOW_MMOL,
    val urgentLowMmol: Double = URGENT_LOW_MMOL,
) {
    /** Clamps values to safe bounds and guarantees [lowMmol] stays at least [MIN_GAP_MMOL] above [urgentLowMmol]. */
    fun normalized(): LowAlertConfig {
        val urgent = snap(urgentLowMmol).coerceIn(MIN_URGENT_MMOL, MAX_URGENT_MMOL)
        val low = snap(lowMmol).coerceIn(maxOf(MIN_LOW_MMOL, snap(urgent + MIN_GAP_MMOL)), MAX_LOW_MMOL)
        return LowAlertConfig(lowMmol = low, urgentLowMmol = urgent)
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
        "Below ${unit.value(lowMmol)} · Urgent below ${unit.value(urgentLowMmol)}"

    companion object {
        const val STEP_MMOL = 0.1
        const val MIN_GAP_MMOL = 0.3
        const val MIN_LOW_MMOL = 3.3
        const val MAX_LOW_MMOL = 5.5
        const val MIN_URGENT_MMOL = 2.8
        const val MAX_URGENT_MMOL = 4.0
        private const val EPSILON = 1e-6

        private fun snap(mmol: Double): Double = round(mmol * 10.0) / 10.0
    }
}

/**
 * Steadmo's low alert below [LowAlertConfig.lowMmol] (default 3.9 mmol/L / 70 mg/dL)
 * when not urgently low (SPEC.md §4.8): sounds as a looping alarm on its own
 * alarm-stream channel until OK or Treated. OK snoozes Low for [SNOOZE_MILLIS]
 * without snoozing Urgent Low; Treated snoozes both for [SNOOZE_MILLIS] and
 * stays quiet afterwards while glucose is visibly rising.
 */
object LowAlert {
    const val SNOOZE_MILLIS = 15 * 60_000L

    enum class Decision { ALERT, KEEP, SNOOZED, RECOVERING, SUPERSEDED, CLEAR }

    fun decide(
        latest: Reading,
        trend: Trend?,
        acknowledgedAt: Long?,
        lastAlertedAt: Long?,
        treatedAt: Long?,
        now: Long = latest.timeMillis,
        config: LowAlertConfig = LowAlertConfig(),
    ): Decision {
        if (!latest.belowThreshold(config.lowMmol)) return Decision.CLEAR
        if (UrgentLow.isUrgent(latest, trend, config)) return Decision.SUPERSEDED
        if (acknowledgedAt != null && now - acknowledgedAt in 0 until SNOOZE_MILLIS) return Decision.SNOOZED
        if (treatedAt != null && now - treatedAt in 0 until SNOOZE_MILLIS) return Decision.SNOOZED
        if (Treatment.isRecovering(trend, treatedAt, now)) return Decision.RECOVERING
        if (lastAlertedAt != null && now - lastAlertedAt in 0 until SNOOZE_MILLIS) return Decision.KEEP
        return Decision.ALERT
    }
}
