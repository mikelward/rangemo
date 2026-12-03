package app.rangemo.core

import kotlin.math.round

/** Default threshold for a very high (site-failure / ketone risk) alarm (270 mg/dL). */
const val VERY_HIGH_MMOL = 15.0

/**
 * User-configurable thresholds for high glucose alerts (SPEC.md §4.18).
 * Stored in mmol/L whatever unit the user displays.
 */
data class HighAlertConfig(
    val stuckHighMmol: Double = DEFAULT_STUCK_MMOL,
    val stuckHighMinutes: Int = DEFAULT_STUCK_MINUTES,
    val veryHighMmol: Double = VERY_HIGH_MMOL,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    val helpAfterMinutes: Int = DEFAULT_HELP_AFTER_MINUTES,
) {
    val snoozeMillis: Long get() = snoozeMinutes * 60_000L

    /** Clamps values to safe bounds and guarantees [veryHighMmol] stays above [stuckHighMmol]. */
    fun normalized(): HighAlertConfig {
        val stuck = roundTenth(stuckHighMmol).coerceIn(MIN_STUCK_MMOL, MAX_STUCK_MMOL)
        val veryHigh = roundTenth(veryHighMmol).coerceIn(maxOf(MIN_VERY_HIGH_MMOL, roundTenth(stuck + STEP_MMOL)), MAX_VERY_HIGH_MMOL)
        val minutes = if (stuckHighMinutes in DURATION_OPTIONS) stuckHighMinutes else DEFAULT_STUCK_MINUTES
        val snooze = if (snoozeMinutes in SNOOZE_OPTIONS) snoozeMinutes else DEFAULT_SNOOZE_MINUTES
        val helpAfter = (if (helpAfterMinutes in HELP_AFTER_OPTIONS) helpAfterMinutes else DEFAULT_HELP_AFTER_MINUTES)
            .coerceAtLeast(minutes)
        return HighAlertConfig(stuck, minutes, veryHigh, snooze, helpAfter)
    }

    fun stepStuck(deltaSteps: Int): HighAlertConfig {
        val next = roundTenth(stuckHighMmol + deltaSteps * STEP_MMOL).coerceIn(MIN_STUCK_MMOL, MAX_STUCK_MMOL)
        val adjustedVeryHigh = maxOf(veryHighMmol, roundTenth(next + STEP_MMOL))
        return copy(stuckHighMmol = next, veryHighMmol = adjustedVeryHigh).normalized()
    }

    fun stepVeryHigh(deltaSteps: Int): HighAlertConfig {
        val min = maxOf(MIN_VERY_HIGH_MMOL, roundTenth(stuckHighMmol + STEP_MMOL))
        val next = roundTenth(veryHighMmol + deltaSteps * STEP_MMOL).coerceIn(min, MAX_VERY_HIGH_MMOL)
        return copy(veryHighMmol = next).normalized()
    }

    fun canDecreaseStuck(): Boolean = stuckHighMmol > MIN_STUCK_MMOL + EPSILON
    fun canIncreaseStuck(): Boolean = stuckHighMmol < MAX_STUCK_MMOL - EPSILON
    fun canDecreaseVeryHigh(): Boolean = veryHighMmol > maxOf(MIN_VERY_HIGH_MMOL, roundTenth(stuckHighMmol + STEP_MMOL)) + EPSILON
    fun canIncreaseVeryHigh(): Boolean = veryHighMmol < MAX_VERY_HIGH_MMOL - EPSILON

    /** Compact summary for Settings, in the user's chosen [unit]. */
    fun summary(unit: GlucoseUnit): String = buildString {
        append("Above ${unit.value(stuckHighMmol)} for $stuckHighMinutes min · Very high ${unit.value(veryHighMmol)}+")
        if (helpAfterMinutes != DEFAULT_HELP_AFTER_MINUTES) append(" · Help after $helpAfterMinutes min")
        if (snoozeMinutes != DEFAULT_SNOOZE_MINUTES) append(" · $snoozeMinutes min snooze")
    }

    companion object {
        const val STEP_MMOL = 0.5
        /** Default stuck-high threshold (200 mg/dL). */
        const val DEFAULT_STUCK_MMOL = 11.1
        const val MIN_STUCK_MMOL = 8.0
        const val MAX_STUCK_MMOL = 15.0
        const val MIN_VERY_HIGH_MMOL = 12.0
        const val MAX_VERY_HIGH_MMOL = 22.0
        const val DEFAULT_STUCK_MINUTES = 60
        const val DEFAULT_SNOOZE_MINUTES = 60
        const val DEFAULT_HELP_AFTER_MINUTES = 120
        val DURATION_OPTIONS = listOf(30, 45, 60, 90, 120)
        val HELP_AFTER_OPTIONS = listOf(60, 90, 120, 150, 180, 240)
        val SNOOZE_OPTIONS = listOf(15, 30, 45, 60, 90, 120)
        private const val EPSILON = 1e-6

        private fun roundTenth(mmol: Double): Double = round(mmol * 10.0) / 10.0
    }
}

/**
 * Rangemo's very high alarm (SPEC.md §4.18): sounds as a looping alarm on its
 * own alarm-stream channel when glucose reaches [HighAlertConfig.veryHighMmol]
 * (or above sensor range) and is not visibly falling. Boost snoozes both Very
 * high and Stuck high for [HighAlertConfig.snoozeMillis]; Snooze 5 min (or
 * swipe) quiets them for [QUICK_SNOOZE_MILLIS]; ignored, it repeats every
 * [HighAlertConfig.snoozeMillis] and quietly updates on intermediate readings.
 */
object VeryHigh {
    const val SNOOZE_MILLIS = HighAlertConfig.DEFAULT_SNOOZE_MINUTES * 60_000L

    /** At or above [HighAlertConfig.veryHighMmol], or above the sensor's range. */
    fun isVeryHigh(latest: Reading, config: HighAlertConfig = HighAlertConfig()): Boolean =
        latest.bound?.isHigh == true || latest.mmol >= config.veryHighMmol - LINE_SLACK_MMOL

    enum class Decision { ALERT, KEEP, SNOOZED, FALLING, BELOW, CLEAR }

    fun decide(
        latest: Reading,
        trend: Trend?,
        acknowledgedAt: Long?,
        lastAlertedAt: Long? = null,
        config: HighAlertConfig = HighAlertConfig(),
        now: Long = latest.timeMillis,
        snoozedAt: Long? = null,
        quickSnoozeMillis: Long = QUICK_SNOOZE_MILLIS,
    ): Decision {
        if (!latest.aboveThreshold(config.stuckHighMmol) && !isVeryHigh(latest, config)) return Decision.CLEAR
        if (!isVeryHigh(latest, config)) return Decision.BELOW
        if (trend?.arrow?.isFalling == true) return Decision.FALLING
        if (snoozedAt != null && now - snoozedAt in 0 until quickSnoozeMillis) return Decision.SNOOZED
        if (acknowledgedAt != null && now - acknowledgedAt in 0 until config.snoozeMillis) return Decision.SNOOZED
        if (lastAlertedAt != null && now - lastAlertedAt in 0 until config.snoozeMillis) return Decision.KEEP
        return Decision.ALERT
    }
}

/**
 * Rangemo's stuck-high alert (SPEC.md §4.18): fires once (obeying DND) when
 * glucose stays continuously above [HighAlertConfig.stuckHighMmol] for
 * [HighAlertConfig.stuckHighMinutes] without visibly falling. Boost snoozes
 * Stuck high for [HighAlertConfig.snoozeMillis] without blocking Very high;
 * swiping it away quiets it for the configured swipe snooze.
 */
object HighAlert {
    const val SNOOZE_MILLIS = HighAlertConfig.DEFAULT_SNOOZE_MINUTES * 60_000L
    const val BUTTON_SNOOZE_MINUTES = 60
    const val BUTTON_SNOOZE_MILLIS = BUTTON_SNOOZE_MINUTES * 60_000L
    /** Stuck high chimes once and stays dismissible until it has persisted this long (3 hours), then loops. */
    const val LOOP_AFTER_MINUTES = 180

    /** True once a stuck-high episode has lasted long enough to become a persistent/looping alarm. */
    fun shouldLoop(highMinutes: Long): Boolean = highMinutes >= LOOP_AFTER_MINUTES

    /** True once a stuck-high episode has lasted longer than [HighAlertConfig.helpAfterMinutes] (SPEC.md §4.18). */
    fun isHelpOnly(highMinutes: Long, config: HighAlertConfig = HighAlertConfig()): Boolean =
        highMinutes > config.helpAfterMinutes

    fun isStuckHigh(
        latest: Reading,
        trend: Trend?,
        highSince: Long?,
        config: HighAlertConfig = HighAlertConfig(),
        now: Long = latest.timeMillis,
    ): Boolean = latest.aboveThreshold(config.stuckHighMmol) &&
        !VeryHigh.isVeryHigh(latest, config) &&
        trend?.arrow?.isFalling != true &&
        highSince != null &&
        now - highSince >= config.stuckHighMinutes * 60_000L

    enum class Decision { ALERT, KEEP, SNOOZED, FALLING, SUPERSEDED, WAITING, CLEAR }

    fun decide(
        latest: Reading,
        trend: Trend?,
        highSince: Long?,
        acknowledgedAt: Long?,
        lastAlertedAt: Long?,
        config: HighAlertConfig = HighAlertConfig(),
        now: Long = latest.timeMillis,
        snoozedAt: Long? = null,
        quickSnoozeMillis: Long = QUICK_SNOOZE_MILLIS,
        buttonSnoozedAt: Long? = null,
    ): Decision {
        if (!latest.aboveThreshold(config.stuckHighMmol)) return Decision.CLEAR
        if (VeryHigh.isVeryHigh(latest, config)) return Decision.SUPERSEDED
        if (trend?.arrow?.isFalling == true) return Decision.FALLING
        if (snoozedAt != null && now - snoozedAt in 0 until quickSnoozeMillis) return Decision.SNOOZED
        if (buttonSnoozedAt != null && now - buttonSnoozedAt in 0 until BUTTON_SNOOZE_MILLIS) return Decision.SNOOZED
        if (acknowledgedAt != null && now - acknowledgedAt in 0 until config.snoozeMillis) return Decision.SNOOZED
        if (highSince == null || now - highSince < config.stuckHighMinutes * 60_000L) return Decision.WAITING
        if (lastAlertedAt != null && now - lastAlertedAt in 0 until config.snoozeMillis) return Decision.KEEP
        return Decision.ALERT
    }

    /** Which high alert tier(s), if any, tapping Boost should snooze (SPEC.md §4.18). */
    enum class BoostSnooze { VERY_HIGH, HIGH, NONE }

    /**
     * Decides which high alert tier(s) tapping Boost should snooze for 60 minutes
     * (SPEC.md §4.18): Very high (and Stuck high) if a Very high alarm is showing
     * or the latest fresh reading is Very high; Stuck high alone if a Stuck high
     * alert is showing or the latest fresh reading is above [HighAlertConfig.stuckHighMmol].
     */
    fun snoozeOnBoost(
        latest: Reading?,
        veryHighShowing: Boolean,
        highShowing: Boolean,
        now: Long,
        staleMillis: Long,
        config: HighAlertConfig = HighAlertConfig(),
    ): BoostSnooze {
        val freshLatest = latest?.takeIf { now - it.timeMillis in 0 until staleMillis }
        return when {
            veryHighShowing || (freshLatest != null && VeryHigh.isVeryHigh(freshLatest, config)) -> BoostSnooze.VERY_HIGH
            highShowing || (freshLatest != null && freshLatest.aboveThreshold(config.stuckHighMmol)) -> BoostSnooze.HIGH
            else -> BoostSnooze.NONE
        }
    }

    /**
     * Next persistent-high episode alert step (`1` for the first alert, `2` for the second
     * and later alerts in the same high episode, SPEC.md §4.18). A short swipe-snooze rebound
     * or ignored-swipe repost keeps the current step instead of advancing early.
     */
    fun nextAlertStep(currentStep: Int, keepStep: Boolean): Int = when {
        currentStep <= 0 -> 1
        keepStep -> currentStep.coerceAtMost(2)
        else -> (currentStep + 1).coerceAtMost(2)
    }

    /**
     * Progressive troubleshooting prompt for persistent high notifications (SPEC.md §4.18):
     * - 1st alert in a high episode: check the infusion site (plus ketones when very high).
     * - 2nd+ alert in the same high episode: check tubing, insulin and ketones.
     */
    fun checkHint(
        alertStep: Int,
        veryHigh: Boolean,
        messages: AlertMessages = AlertMessages(),
    ): String = messages.highPrompt(alertStep, veryHigh)
}
