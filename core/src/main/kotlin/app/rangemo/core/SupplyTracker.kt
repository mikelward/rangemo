package app.rangemo.core

import java.util.Locale
import kotlin.math.round

/** Pump and CGM supplies whose age Rangemo can track on-device. */
enum class SupplyKind(val label: String, val defaultHours: Int) {
    SITE("Site", 60),
    INSULIN("Insulin", 60),
    SENSOR("Sensor", 240),
}

/** Last-changed timestamps and optional custom age limits (in hours) for each supply. */
data class SupplyState(
    val changedAt: Map<SupplyKind, Long> = emptyMap(),
    val limitHours: Map<SupplyKind, Int> = emptyMap(),
) {
    fun limitHoursOf(kind: SupplyKind): Int = limitHours[kind] ?: kind.defaultHours
}

/**
 * Pure-Kotlin supply age rules: tracks infusion site (default 2.5 d / 60 h),
 * insulin cartridge (default 2.5 d / 60 h), and CGM sensor (default 10 d / 240 h),
 * flags overdue supplies, and formats high-alert age callouts.
 */
object SupplyTracker {
    const val HOUR_MILLIS = 3_600_000L
    const val DAY_MILLIS = 24 * HOUR_MILLIS

    fun ageMillis(state: SupplyState, kind: SupplyKind, now: Long): Long? {
        val changed = state.changedAt[kind] ?: return null
        return (now - changed).takeIf { it >= 0L }
    }

    fun isDue(state: SupplyState, kind: SupplyKind, now: Long): Boolean {
        val age = ageMillis(state, kind, now) ?: return false
        return age >= state.limitHoursOf(kind) * HOUR_MILLIS
    }

    fun dueKinds(state: SupplyState, now: Long): List<SupplyKind> =
        SupplyKind.entries.filter { isDue(state, it, now) }

    fun formatAge(millis: Long): String {
        val clamped = millis.coerceAtLeast(0L)
        if (clamped < 60_000L) return "just now"
        if (clamped < HOUR_MILLIS) return "${clamped / 60_000L} min"
        if (clamped < DAY_MILLIS) return "${clamped / HOUR_MILLIS} h"
        val tenths = round(clamped.toDouble() / DAY_MILLIS * 10.0).toLong()
        return if (tenths % 10L == 0L) {
            "${tenths / 10L} d"
        } else {
            String.format(Locale.US, "%.1f d", tenths / 10.0)
        }
    }

    /**
     * Short age callout added to Stuck high and Very high notifications when the
     * infusion site or insulin cartridge is past its age limit, or null when fresh.
     */
    fun highAlertNote(state: SupplyState, now: Long): String? {
        val siteAge = ageMillis(state, SupplyKind.SITE, now)?.takeIf { isDue(state, SupplyKind.SITE, now) }
        val insulinAge = ageMillis(state, SupplyKind.INSULIN, now)?.takeIf { isDue(state, SupplyKind.INSULIN, now) }
        return when {
            siteAge != null && insulinAge != null ->
                "Site (${formatAge(siteAge)}) and insulin (${formatAge(insulinAge)}) are due for a change."
            siteAge != null -> "Site is ${formatAge(siteAge)} old."
            insulinAge != null -> "Insulin is ${formatAge(insulinAge)} old."
            else -> null
        }
    }
}
