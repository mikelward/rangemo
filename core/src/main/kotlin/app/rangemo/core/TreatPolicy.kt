package app.rangemo.core

/** Which treatment group to highlight first on the Treat screen. */
enum class TreatFocus { LOW, HIGH, NEUTRAL }

/**
 * Picks which treatment group to suggest first on the full-screen Treat dialog
 * from the latest fresh reading and trend. Pure logic in `:core`.
 */
object TreatPolicy {
    /** Default quick-pick carb presets for hypo treatment (grams). */
    val HYPO_PRESETS_GRAMS = listOf(10, 15)

    /** Default quick-pick carb presets for a meal bolus (grams). */
    val MEAL_PRESETS_GRAMS = MealPresets.DEFAULT_GRAMS

    const val DEFAULT_STALE_MILLIS = 10 * 60_000L

    fun focus(
        latest: Reading?,
        trend: Trend?,
        lowConfig: LowAlertConfig = LowAlertConfig(),
        highConfig: HighAlertConfig = HighAlertConfig(),
        now: Long = latest?.timeMillis ?: 0L,
        staleMillis: Long = DEFAULT_STALE_MILLIS,
    ): TreatFocus {
        if (latest == null || now - latest.timeMillis !in 0 until staleMillis) return TreatFocus.NEUTRAL
        val isLow = latest.belowThreshold(lowConfig.lowMmol) ||
            UrgentLow.isUrgent(latest, trend, lowConfig) ||
            trend?.arrow == TrendArrow.DOUBLE_DOWN ||
            (trend != null && trend.arrow.isFalling && latest.mmol + trend.mmolPerMinute * 20 < lowConfig.lowMmol)
        if (isLow) return TreatFocus.LOW
        val isHigh = latest.aboveThreshold(highConfig.stuckHighMmol) ||
            VeryHigh.isVeryHigh(latest, highConfig) ||
            trend?.arrow == TrendArrow.DOUBLE_UP ||
            (trend != null && trend.arrow.isRising && latest.mmol + trend.mmolPerMinute * 15 > highConfig.stuckHighMmol)
        if (isHigh) return TreatFocus.HIGH
        return TreatFocus.NEUTRAL
    }
}
