package app.rangemo.core

/**
 * A hypo treatment recorded in Rangemo with "Treated" (SPEC.md §4.10). It is
 * Rangemo's own note, not logged in CamAPS FX.
 */
object Treatment {
    /** Recheck reminder after treating. */
    const val RECHECK_MILLIS = 15 * 60_000L

    /** Rise alerts after a treatment are expected, so they hold off this long. */
    const val HOLD_MILLIS = 45 * 60_000L

    /** Kept for 90 days, like readings and events, for the weekly report and history export. */
    const val RETENTION_MILLIS = 90L * 24 * 60 * 60_000L

    /**
     * Whether a notification's "Treated" at [at] repeats the one at [last]: a
     * notification button can't be disabled, so a second tap inside the recheck
     * window is the same treatment. The home screen's "Treated again" is how a
     * second round of carbs is recorded.
     */
    fun isRepeat(last: Long?, at: Long): Boolean = last != null && at - last in 0 until RECHECK_MILLIS

    /**
     * Where the graph marks treatments, oldest first: taps within 15 minutes of
     * a mark fold into it, so a burst of taps draws one mark, not a bar.
     */
    fun marks(treatments: List<Long>): List<Long> = treatments.sorted().fold(mutableListOf()) { marks, t ->
        if (marks.isEmpty() || t - marks.last() >= RECHECK_MILLIS) marks += t
        marks
    }

    /** Whether [kind] is a rise that a treatment at [treatedAt] explains, at [now]. */
    fun explains(kind: AlertKind, treatedAt: Long?, now: Long): Boolean =
        treatedAt != null &&
            (kind == AlertKind.RISING_FAST || kind == AlertKind.HIGH_SOON) &&
            now - treatedAt in 0 until HOLD_MILLIS

    /**
     * Whether [trend] shows glucose visibly rising after a treatment at
     * [treatedAt], so a calm low alert doesn't cry wolf while carbs are working.
     */
    fun isRecovering(trend: Trend?, treatedAt: Long?, now: Long): Boolean =
        treatedAt != null &&
            trend?.arrow?.isRising == true &&
            now - treatedAt in 0 until HOLD_MILLIS

    enum class RecheckOutcome { URGENT_LOW, LOW, RECOVERING, RECOVERED, STALE }

    /**
     * What should happen 15 minutes after "Treated" (SPEC.md §4.10): stale or
     * missing readings ask for a manual check, while fresh ones re-alert only if
     * still urgently low or low without turning upward.
     */
    fun recheck(
        latest: Reading?,
        trend: Trend?,
        now: Long,
        treatedAt: Long?,
        staleMillis: Long,
        lowConfig: LowAlertConfig = LowAlertConfig(),
    ): RecheckOutcome {
        if (latest == null || now - latest.timeMillis >= staleMillis) return RecheckOutcome.STALE
        if (UrgentLow.isUrgent(latest, trend, lowConfig)) return RecheckOutcome.URGENT_LOW
        if (!latest.belowThreshold(lowConfig.lowMmol)) return RecheckOutcome.RECOVERED
        if (isRecovering(trend, treatedAt, now)) return RecheckOutcome.RECOVERING
        return RecheckOutcome.LOW
    }
}

/** Alerts that a low treatment answers: offered "Treated". */
val AlertKind.isLow: Boolean get() = this == AlertKind.LOW_SOON || this == AlertKind.FALLING_FAST
