package app.rangemo.core

/**
 * User-customizable prompt text for Rangemo's main glucose alarms (SPEC.md §4.8, §4.18).
 *
 * Each field holds a trimmed, single-paragraph override (capped at [MAX_LENGTH] characters),
 * or `null` to use Rangemo's default wording. Dynamic reading details (glucose value, trend
 * arrow, duration, Boost countdown, swipe snooze hint) stay intact around the prompt.
 */
data class AlertMessages(
    val firstHigh: String? = null,
    val secondHigh: String? = null,
    val veryHigh: String? = null,
    val low: String? = null,
    val urgentLow: String? = null,
) {
    /** Trims whitespace, collapses line breaks to spaces, drops blanks to `null`, and caps length. */
    fun normalized(): AlertMessages = AlertMessages(
        firstHigh = normalize(firstHigh),
        secondHigh = normalize(secondHigh),
        veryHigh = normalize(veryHigh),
        low = normalize(low),
        urgentLow = normalize(urgentLow),
    )

    val isDefault: Boolean
        get() = firstHigh == null && secondHigh == null && veryHigh == null && low == null && urgentLow == null

    /** Prompt for Stuck high / Very high at [alertStep] (`1` = first alert, `2+` = second and later). */
    fun highPrompt(alertStep: Int, veryHigh: Boolean): String = when {
        alertStep >= 2 -> secondHigh ?: DEFAULT_SECOND_HIGH
        veryHigh -> this.veryHigh ?: DEFAULT_VERY_HIGH
        else -> firstHigh ?: DEFAULT_FIRST_HIGH
    }

    /** Prompt appended to the Low alarm after `"Below <threshold>."`. */
    fun lowPrompt(): String = low ?: DEFAULT_LOW

    /** Prompt shown on the Urgent low notification and full-screen alarm. */
    fun urgentLowPrompt(): String = urgentLow ?: DEFAULT_URGENT_LOW

    /** Compact summary for Settings. */
    fun summary(): String {
        val count = listOf(firstHigh, secondHigh, veryHigh, low, urgentLow).count { it != null }
        return when (count) {
            0 -> "Default"
            1 -> "1 custom"
            else -> "$count custom"
        }
    }

    companion object {
        const val MAX_LENGTH = 160
        const val DEFAULT_FIRST_HIGH = "Check your site."
        const val DEFAULT_SECOND_HIGH = "Check your tubing, insulin and ketones."
        const val DEFAULT_VERY_HIGH = "Check your site and ketones."
        const val DEFAULT_LOW = "Tap Treated once you've had carbs."
        const val DEFAULT_URGENT_LOW = "Treat it now."

        fun normalize(text: String?): String? = text
            ?.replace(LINE_BREAKS, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_LENGTH)

        private val LINE_BREAKS = Regex("[\\r\\n]+")

        /** Joins two sentences, adding a period to [first] only if it does not already end with sentence punctuation. */
        fun joinSentences(first: String, second: String): String {
            val trimmed = first.trimEnd()
            val endsWithPunctuation = trimmed.lastOrNull() in setOf('.', '!', '?')
            return if (endsWithPunctuation) "$trimmed $second" else "$trimmed. $second"
        }
    }
}
