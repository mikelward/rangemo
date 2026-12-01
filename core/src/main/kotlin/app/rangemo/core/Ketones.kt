package app.rangemo.core

import java.util.Locale
import kotlin.math.roundToInt

/** Severity band for a blood ketone reading (mmol/L). */
enum class KetoneLevel { NORMAL, CAUTION, URGENT }

/**
 * Configurable blood ketone thresholds in mmol/L (default ≥ 0.6 caution,
 * ≥ 1.5 urgent medical help). Enforces a minimum [MIN_GAP_MMOL] gap between
 * caution and urgent thresholds.
 */
data class KetoneConfig(
    val cautionMmol: Double = DEFAULT_CAUTION_MMOL,
    val urgentMmol: Double = DEFAULT_URGENT_MMOL,
) {
    fun normalized(): KetoneConfig {
        val c = roundTenth(cautionMmol).coerceIn(MIN_CAUTION_MMOL, MAX_CAUTION_MMOL)
        val u = roundTenth(urgentMmol).coerceIn(
            maxOf(MIN_URGENT_MMOL, roundTenth(c + MIN_GAP_MMOL)),
            MAX_URGENT_MMOL,
        )
        return KetoneConfig(cautionMmol = c, urgentMmol = u)
    }

    fun canDecreaseCaution(): Boolean = roundTenth(cautionMmol - STEP_MMOL) >= MIN_CAUTION_MMOL
    fun canIncreaseCaution(): Boolean = roundTenth(cautionMmol + STEP_MMOL) <= minOf(MAX_CAUTION_MMOL, roundTenth(urgentMmol - MIN_GAP_MMOL))
    fun canDecreaseUrgent(): Boolean = roundTenth(urgentMmol - STEP_MMOL) >= maxOf(MIN_URGENT_MMOL, roundTenth(cautionMmol + MIN_GAP_MMOL))
    fun canIncreaseUrgent(): Boolean = roundTenth(urgentMmol + STEP_MMOL) <= MAX_URGENT_MMOL

    fun stepCaution(delta: Int): KetoneConfig =
        copy(cautionMmol = roundTenth(cautionMmol + delta * STEP_MMOL)).normalized()

    fun stepUrgent(delta: Int): KetoneConfig =
        copy(urgentMmol = roundTenth(urgentMmol + delta * STEP_MMOL)).normalized()

    fun summary(): String = "Caution ≥ ${Ketones.format(cautionMmol)} · Urgent ≥ ${Ketones.format(urgentMmol)}"

    companion object {
        const val DEFAULT_CAUTION_MMOL = 0.6
        const val DEFAULT_URGENT_MMOL = 1.5
        const val MIN_CAUTION_MMOL = 0.3
        const val MAX_CAUTION_MMOL = 1.5
        const val MIN_URGENT_MMOL = 0.6
        const val MAX_URGENT_MMOL = 3.0
        const val MIN_GAP_MMOL = 0.3
        const val STEP_MMOL = 0.1

        private fun roundTenth(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    }
}

/**
 * Pure-Kotlin blood ketone parsing, classification, and guidance rules (mmol/L).
 * Rangemo never doses or replaces clinical sick-day advice.
 */
object Ketones {
    const val MIN_VALUE_MMOL = 0.0
    const val MAX_VALUE_MMOL = 8.0

    /** Parses a user-entered blood ketone reading in mmol/L (accepting '.' or ','), or null if invalid. */
    fun parse(input: String): Double? {
        val cleaned = input.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        val value = cleaned.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < MIN_VALUE_MMOL || value > MAX_VALUE_MMOL) return null
        return (value * 10.0).roundToInt() / 10.0
    }

    fun level(mmol: Double, config: KetoneConfig = KetoneConfig()): KetoneLevel {
        val norm = config.normalized()
        val rounded = (mmol * 10.0).roundToInt() / 10.0
        return when {
            rounded >= norm.urgentMmol -> KetoneLevel.URGENT
            rounded >= norm.cautionMmol -> KetoneLevel.CAUTION
            else -> KetoneLevel.NORMAL
        }
    }

    fun format(mmol: Double): String = String.format(Locale.US, "%.1f mmol/L", mmol)

    fun guidance(level: KetoneLevel, config: KetoneConfig = KetoneConfig()): String {
        val norm = config.normalized()
        return when (level) {
            KetoneLevel.NORMAL -> "Below ${format(norm.cautionMmol)} — normal."
            KetoneLevel.CAUTION -> "Elevated (≥ ${format(norm.cautionMmol)}). Follow your sick-day plan, drink water, and recheck."
            KetoneLevel.URGENT -> "High ketones (≥ ${format(norm.urgentMmol)}). Follow your sick-day plan and seek urgent medical help."
        }
    }
}
