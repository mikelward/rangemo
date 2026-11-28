package app.steadmo.core

/** Temporary CamAPS FX modes Steadmo can open and read from CamAPS FX's home screen (SPEC.md §4.6). */
enum class CamapsMode(val label: String) {
    BOOST("Boost"),
    EASE_OFF("Ease-off"),
    ;

    companion object {
        private val BOOST_TEXT = Regex("""^\s*boost\s*$""", RegexOption.IGNORE_CASE)
        private val EASE_OFF_TEXT = Regex("""^\s*ease[\s-]*off\s*$""", RegexOption.IGNORE_CASE)

        fun fromLabel(text: String): CamapsMode? = when {
            BOOST_TEXT.matches(text) -> BOOST
            EASE_OFF_TEXT.matches(text) -> EASE_OFF
            else -> null
        }
    }
}

/**
 * An active Boost or Ease-off countdown observed on CamAPS FX's home screen.
 * Expires automatically at [endsAtMillis] so stale state never lingers.
 */
data class ActiveCamapsMode(
    val mode: CamapsMode,
    val endsAtMillis: Long,
) {
    fun isActive(now: Long): Boolean = endsAtMillis > now

    /** Whole minutes remaining, rounded up so the final minute reads "1 min left", or null if expired. */
    fun remainingMinutes(now: Long): Long? {
        val left = endsAtMillis - now
        if (left <= 0L) return null
        return (left + 59_999L) / 60_000L
    }

    /** Compact label for snapshots and bug report, e.g. "Boost (1 h 24 min left)". */
    fun statusText(now: Long): String? =
        remainingMinutes(now)?.let { "${mode.label} (${formatDuration(it)} left)" }

    /** Static label for notifications and widgets that stays accurate between refreshes, e.g. "Boost until 15:30". */
    fun untilText(endTime: String): String = "${mode.label} until $endTime"

    /** Chip label for the home screen, e.g. "Boost · 1 h 24 min left". */
    fun chipText(now: Long): String? =
        remainingMinutes(now)?.let { "${mode.label} · ${formatDuration(it)} left" }

    /** Whether [other] represents the same active mode within [toleranceMillis] (ignoring 1-second timer jitter). */
    fun sameAs(other: ActiveCamapsMode?, toleranceMillis: Long = SHIFT_TOLERANCE_MILLIS): Boolean =
        other != null && mode == other.mode && kotlin.math.abs(endsAtMillis - other.endsAtMillis) < toleranceMillis

    /**
     * Whether observing this mode represents a newly started or extended Boost
     * relative to [previous], meaning the user just acted on high glucose in
     * CamAPS FX (SPEC.md §4.18).
     */
    fun isNewOrExtendedBoost(previous: ActiveCamapsMode?, now: Long): Boolean {
        if (mode != CamapsMode.BOOST || !isActive(now)) return false
        val prevBoost = previous?.takeIf { it.mode == CamapsMode.BOOST && it.isActive(now) }
            ?: return true
        return endsAtMillis >= prevBoost.endsAtMillis + SHIFT_TOLERANCE_MILLIS
    }

    companion object {
        const val SHIFT_TOLERANCE_MILLIS = 60_000L

        fun formatDuration(minutes: Long): String =
            if (minutes < 60) "$minutes min" else "${minutes / 60} h" + (minutes % 60).let { if (it > 0) " $it min" else "" }
    }
}

/** Result of inspecting a CamAPS FX screen for Boost / Ease-off state. */
sealed interface ModeObservation {
    data class Active(val active: ActiveCamapsMode) : ModeObservation
    data object Inactive : ModeObservation
    data object Unknown : ModeObservation
}

/**
 * Reads active Boost or Ease-off state and remaining time from CamAPS FX's home
 * screen (SPEC.md §4.6). CamAPS FX's notification still says "Auto mode On"
 * while Boost or Ease-off is running, so the home screen's countdown is the
 * only place the active mode appears.
 */
object CamapsModeReader {
    /** Countdown timer `H:MM:SS` or `HH:MM:SS` (requires seconds so wall-clock times like `14:04` never match). */
    private val COUNTDOWN = Regex("""^\s*(\d{1,2}):([0-5]\d):([0-5]\d)\s*$""")
    private val AUTO_MODE = Regex("""^\s*auto\s*mode\b""", RegexOption.IGNORE_CASE)
    private val DISMISS = Regex("""^\s*(cancel|close|not now|no|dismiss)\s*$""", RegexOption.IGNORE_CASE)
    private val CONTROLS = Regex("""SeekBar|Slider|Switch|CheckBox|RadioButton|ToggleButton|Spinner""")

    fun observe(screen: ScreenNode, now: Long): ModeObservation {
        if (hasField(screen) || !hasAutoMode(screen)) return ModeObservation.Unknown

        val activeMatches = mutableListOf<Pair<CamapsMode, Long>>()
        walk(screen) { node ->
            val children = node.children
            if (children.size < 2) return@walk
            val modes = mutableListOf<Pair<Int, CamapsMode>>()
            val timers = mutableListOf<Pair<Int, Long>>()
            children.forEachIndexed { index, child ->
                if (child.clickable || child.editable) return@forEachIndexed
                val text = ownTexts(child).joinToString(" ").trim()
                if (text.isEmpty()) return@forEachIndexed
                CamapsMode.fromLabel(text)?.let { modes += index to it }
                parseCountdownMillis(text)?.let { timers += index to it }
            }
            if (modes.isEmpty() || timers.isEmpty()) return@walk
            // Prefer an adjacent label + countdown pair (as in CamAPS FX v1.4's home FrameLayout).
            for ((mi, mode) in modes) {
                val adjacent = timers.firstOrNull { (ti, _) -> ti == mi + 1 || ti == mi - 1 }
                if (adjacent != null) {
                    activeMatches += mode to adjacent.second
                }
            }
            if (activeMatches.isEmpty() && modes.size == 1 && timers.size == 1) {
                activeMatches += modes.single().second to timers.single().second
            }
        }

        val distinctModes = activeMatches.map { it.first }.distinct()
        if (distinctModes.size > 1) return ModeObservation.Unknown
        activeMatches.firstOrNull()?.let { (mode, remainingMillis) ->
            return if (remainingMillis > 0L) {
                ModeObservation.Active(ActiveCamapsMode(mode, now + remainingMillis))
            } else {
                ModeObservation.Unknown
            }
        }

        // Inactive home screen: Auto mode is visible, there is no dialog dismiss button,
        // and at least one clickable Boost or Ease-off button is present.
        if (hasClickableDismiss(screen)) return ModeObservation.Unknown
        if (hasClickableModeButton(screen)) return ModeObservation.Inactive
        return ModeObservation.Unknown
    }

    internal fun parseCountdownMillis(text: String): Long? {
        val match = COUNTDOWN.matchEntire(text) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: return null
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val totalSeconds = (hours * 3600L) + (minutes * 60L) + seconds
        if (totalSeconds > MAX_MODE_SECONDS) return null
        return totalSeconds * 1_000L
    }

    private const val MAX_MODE_SECONDS = 24 * 3600L

    private fun hasAutoMode(screen: ScreenNode): Boolean {
        var found = false
        walk(screen) { node ->
            if (!found && !node.clickable && !node.editable) {
                val text = listOfNotNull(node.text, node.description).joinToString(" ").trim()
                if (AUTO_MODE.containsMatchIn(text)) found = true
            }
        }
        return found
    }

    private fun hasClickableModeButton(screen: ScreenNode): Boolean {
        var found = false
        walk(screen) { node ->
            if (!found && node.clickable && !node.editable && !CONTROLS.containsMatchIn(node.className.orEmpty())) {
                val text = allTexts(node).joinToString(" ").trim()
                if (CamapsMode.fromLabel(text) != null) found = true
            }
        }
        return found
    }

    private fun hasClickableDismiss(screen: ScreenNode): Boolean {
        var found = false
        walk(screen) { node ->
            if (!found && node.clickable && !node.editable) {
                val text = allTexts(node).joinToString(" ").trim()
                if (DISMISS.containsMatchIn(text)) found = true
            }
        }
        return found
    }

    private fun hasField(node: ScreenNode): Boolean = node.editable || node.children.any { hasField(it) }

    private fun ownTexts(node: ScreenNode): List<String> =
        listOfNotNull(node.text, node.description).ifEmpty { node.children.flatMap { ownTexts(it) } }

    private fun allTexts(node: ScreenNode): List<String> =
        listOfNotNull(node.text, node.description) + node.children.flatMap { allTexts(it) }

    private fun walk(node: ScreenNode, visit: (ScreenNode) -> Unit) {
        visit(node)
        node.children.forEach { walk(it, visit) }
    }
}
