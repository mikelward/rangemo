package app.rangemo.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Rangemo's own text size (SPEC.md §1), on top of Android's font size: a step from
 * [STEPS], set in Settings or by pinching.
 */
object TextScale {
    const val DEFAULT = 1f
    val STEPS = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f, 2f)
    val MIN = STEPS.first()
    val MAX = STEPS.last()

    /** The step nearest [scale], so a pinch lands on one Settings can show. */
    fun snap(scale: Float): Float = STEPS.minBy { abs(it - scale) }

    /** [scale] kept within the steps, for following a pinch as it happens. */
    fun clamp(scale: Float): Float = scale.coerceIn(MIN, MAX)

    /**
     * The font scale to draw with: Android's [systemFontScale] times [scale], but no larger
     * than [MAX_COMBINED] (or Android's own, if that's already larger), so the two together
     * can't push text past what the screens are tested at.
     */
    fun combined(systemFontScale: Float, scale: Float): Float =
        (systemFontScale * scale).coerceAtMost(maxOf(MAX_COMBINED, systemFontScale))

    /** "100%" and so on, for Settings. */
    fun label(scale: Float): String = "${(scale * 100).roundToInt()}%"

    const val MAX_COMBINED = 2f
}
