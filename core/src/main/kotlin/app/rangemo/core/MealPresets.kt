package app.rangemo.core

/**
 * User-configurable quick-pick carb amounts (grams) for meal boluses
 * (SPEC.md §4.5, §4.9, §4.15): shown on the Meal screen, the home screen
 * widget, and launcher shortcuts. Rangemo only copies and prefills the
 * amount in CamAPS FX; it never confirms or delivers insulin.
 */
data class MealPresets(
    val grams: List<Int> = DEFAULT_GRAMS,
) {
    /**
     * Returns three distinct whole-gram amounts within [MIN_GRAMS]..[MAX_GRAMS],
     * sorted ascending, falling back to [DEFAULT_GRAMS] if the list is invalid.
     */
    fun normalized(): MealPresets {
        if (grams.size != COUNT) return MealPresets(DEFAULT_GRAMS)
        val valid = grams.map { it.coerceIn(MIN_GRAMS, MAX_GRAMS) }.distinct().sorted()
        return if (valid.size == COUNT) MealPresets(valid) else MealPresets(DEFAULT_GRAMS)
    }

    /** Compact summary for Settings, e.g. `"20 g · 30 g · 40 g"`. */
    fun summary(): String = normalized().grams.joinToString(" · ") { "$it g" }

    /** Serialized form for on-device preferences, e.g. `"20,30,40"`. */
    fun encode(): String = normalized().grams.joinToString(",")

    sealed interface ParseResult {
        data class Valid(val presets: MealPresets) : ParseResult
        data class Invalid(val message: String) : ParseResult
    }

    companion object {
        const val COUNT = 3
        const val MIN_GRAMS = 1
        const val MAX_GRAMS = 250
        val DEFAULT_GRAMS = listOf(20, 30, 40)

        /** Parses a persisted [encode] string, falling back to defaults if missing or corrupt. */
        fun decode(raw: String?): MealPresets {
            if (raw.isNullOrBlank()) return MealPresets()
            val parts = raw.split(",")
            if (parts.size != COUNT) return MealPresets()
            val parsed = parts.mapNotNull { it.trim().toIntOrNull() }
            if (parsed.size != COUNT || parsed.any { it !in MIN_GRAMS..MAX_GRAMS }) return MealPresets()
            val distinct = parsed.distinct().sorted()
            return if (distinct.size == COUNT) MealPresets(distinct) else MealPresets()
        }

        /** Validates three user-entered carb strings from Settings. */
        fun parse(inputs: List<String>): ParseResult {
            if (inputs.size != COUNT) {
                return ParseResult.Invalid("Enter $COUNT amounts from $MIN_GRAMS to $MAX_GRAMS g.")
            }
            val parsed = inputs.map { raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) null else trimmed.toIntOrNull()
            }
            if (parsed.any { it == null || it !in MIN_GRAMS..MAX_GRAMS }) {
                return ParseResult.Invalid("Enter whole numbers from $MIN_GRAMS to $MAX_GRAMS g.")
            }
            val values = parsed.filterNotNull()
            if (values.distinct().size != COUNT) {
                return ParseResult.Invalid("Amounts must be different.")
            }
            return ParseResult.Valid(MealPresets(values.sorted()))
        }
    }
}
