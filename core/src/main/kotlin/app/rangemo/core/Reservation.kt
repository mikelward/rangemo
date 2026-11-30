package app.rangemo.core

/**
 * Restaurant reservation apps whose notifications suggest a pre-bolus
 * (SPEC.md §4.19). Like delivery apps, read on the device only and never
 * stored. Package names are best guesses until bug reports confirm them.
 */
enum class ReservationApp(val label: String, private val prefixes: List<String>) {
    OPENTABLE("OpenTable", listOf("com.opentable")),
    RESY("Resy", listOf("com.resy.")),
    SEVENROOMS("SevenRooms", listOf("com.sevenrooms.")),
    THEFORK("TheFork", listOf("com.lafourchette.", "com.thefork.")),
    TOCK("Tock", listOf("com.exploretock.")),
    ;

    companion object {
        fun of(packageName: String): ReservationApp? =
            entries.firstOrNull { app -> app.prefixes.any { packageName.startsWith(it) } }
    }
}

object ReservationPrompt {
    /**
     * The table is ready, or the booking is now or within 15 minutes: the time
     * to bolus. A reminder the day before, or hours ahead, doesn't count.
     */
    private val soon = Regex(
        """\b(table is ready|is ready for you|ready to be seated|you('ve| have) (arrived|checked in)|checked in|""" +
            // "is now" only ending a phrase: "is now confirmed for Friday" isn't about now.
            """(starts?|begins?|is) (now|soon|shortly)(?=\s*([.!,;]|$))|in (a few|a couple of) min(ute)?s?|""" +
            """in ([1-9]|1[0-5])\s*min(ute)?s?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Not about eating now: confirmed ahead, cancelled, changed, or asking about a past meal. */
    private val notNow = Regex(
        """cancel+ed|cancel+ation|modif|changed|updated|confirm|booked|review|rate your|how was|thanks for dining|""" +
            """thank you for dining|hope you enjoyed|no.?show|tomorrow""",
        RegexOption.IGNORE_CASE,
    )

    /** Whether [texts] (a notification's title and text) say it's time to eat. */
    fun soon(texts: List<String>): Boolean =
        texts.none { notNow.containsMatchIn(it) } && texts.any { soon.containsMatchIn(it) }
}
