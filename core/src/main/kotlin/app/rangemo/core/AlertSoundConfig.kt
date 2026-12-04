package app.rangemo.core

/** Alert tiers that can be configured to loop until dismissed. */
enum class AlertSoundTier(val label: String) {
    URGENT_LOW("Urgent low"),
    LOW("Low"),
    VERY_HIGH("Very high"),
    HIGH("High"),
}

/**
 * User-configurable alert sound and looping settings (SPEC.md §4.15).
 *
 * When [soundsEnabled] is false, all Rangemo alert notifications are posted silently
 * and never loop. When true, only tiers in [loopingTiers] loop (with Primary Stuck high
 * still waiting until [HighAlert.LOOP_AFTER_MINUTES] when [highMinutes] is supplied).
 */
data class AlertSoundConfig(
    val soundsEnabled: Boolean = true,
    val loopingTiers: Set<AlertSoundTier> = DEFAULT_LOOPING,
) {
    fun shouldLoop(tier: AlertSoundTier, highMinutes: Long? = null): Boolean {
        if (!soundsEnabled) return false
        if (tier !in loopingTiers) return false
        if (tier == AlertSoundTier.HIGH && highMinutes != null) {
            return HighAlert.shouldLoop(highMinutes)
        }
        return true
    }

    fun encodeLooping(): String =
        AlertSoundTier.entries.filter { it in loopingTiers }.joinToString(",") { it.name }

    fun summary(): String {
        if (!soundsEnabled) return "Off"
        if (loopingTiers.isEmpty()) return "On · none looping"
        if (loopingTiers == AlertSoundTier.entries.toSet()) return "On · all looping"
        val labels = AlertSoundTier.entries.filter { it in loopingTiers }.joinToString(", ") { it.label }
        return "On · loop $labels"
    }

    companion object {
        val DEFAULT_LOOPING: Set<AlertSoundTier> = AlertSoundTier.entries.toSet()

        fun decodeLooping(raw: String?): Set<AlertSoundTier> {
            if (raw == null) return DEFAULT_LOOPING
            if (raw.isBlank()) return emptySet()
            return raw.split(',')
                .mapNotNull { name -> AlertSoundTier.entries.firstOrNull { it.name == name.trim() } }
                .toSet()
        }
    }
}
