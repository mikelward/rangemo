package app.rangemo.core

/**
 * "Back in range" after a low the user was alarmed about or treated (SPEC.md
 * §4.20): one gentle notification once glucose is at or above Low and not
 * falling.
 */
object BackInRange {
    /** A low longer ago than this before the recovering reading is old news. */
    const val MAX_GAP_MILLIS = 60 * 60_000L

    enum class Decision {
        /** No low to recover from, or still low: nothing to do. */
        NONE,

        /** Recovered: say so. */
        NOTIFY,

        /** Recovered, but the low was too long ago to mention: forget it. */
        FORGET,
    }

    /**
     * What [latest] means for a low last seen at [lastLowAt] (null when no low
     * was alarmed or treated).
     */
    fun decide(latest: Reading, trend: Trend?, lastLowAt: Long?, lowMmol: Double): Decision = when {
        lastLowAt == null -> Decision.NONE
        // The reading that sounded the alarm (a predicted urgent low can be at Low) is no recovery.
        latest.timeMillis <= lastLowAt -> Decision.NONE
        latest.belowThreshold(lowMmol) -> Decision.NONE
        // Without a trend yet, "not falling" can't be told; wait for one.
        trend == null || trend.arrow.isFalling -> Decision.NONE
        latest.timeMillis - lastLowAt > MAX_GAP_MILLIS -> Decision.FORGET
        else -> Decision.NOTIFY
    }
}
