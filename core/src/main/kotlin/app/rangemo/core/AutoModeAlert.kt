package app.rangemo.core

/** Loop states that warrant alerting the user. */
enum class AutoModeIssue { OFF, ATTEMPTING }

/**
 * Pure-Kotlin rules for alerting when CamAPS FX Auto mode turns Off (immediately)
 * or stays Attempting for [ATTEMPTING_DELAY_MILLIS] (15 minutes). Repeats at most
 * every [REPEAT_MILLIS] while the issue persists and clears once Auto mode is On.
 */
object AutoModeAlert {
    const val ATTEMPTING_DELAY_MILLIS = 15 * 60_000L
    const val REPEAT_MILLIS = 30 * 60_000L

    fun isOff(autoMode: String?): Boolean =
        autoMode?.trim()?.equals("Off", ignoreCase = true) == true

    fun isAttempting(autoMode: String?): Boolean =
        autoMode?.trim()?.equals("Attempting", ignoreCase = true) == true

    fun isOn(autoMode: String?): Boolean =
        autoMode?.trim()?.equals("On", ignoreCase = true) == true

    fun issue(autoMode: String?, attemptingSince: Long?, now: Long): AutoModeIssue? = when {
        isOff(autoMode) -> AutoModeIssue.OFF
        isAttempting(autoMode) && attemptingSince != null && now - attemptingSince >= ATTEMPTING_DELAY_MILLIS ->
            AutoModeIssue.ATTEMPTING
        else -> null
    }

    fun shouldAlert(issue: AutoModeIssue?, lastAlertedAt: Long?, now: Long): Boolean {
        if (issue == null) return false
        return lastAlertedAt == null || now < lastAlertedAt || now - lastAlertedAt >= REPEAT_MILLIS
    }
}
