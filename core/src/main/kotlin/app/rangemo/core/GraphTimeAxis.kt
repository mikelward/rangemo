package app.rangemo.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One whole-hour time label on the glucose chart's x-axis. */
data class GraphTimeTick(
    val timeMillis: Long,
    val label: String,
)

/**
 * Computes whole-hour x-axis ticks inside `[now - windowMillis, now]` in [zone],
 * formatted for 24-hour (`"13:00"`) or 12-hour (`"1 PM"`) display.
 */
object GraphTimeAxis {
    private val FORMAT_24H = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val FORMAT_12H = DateTimeFormatter.ofPattern("h a", Locale.US)
    private val FORMAT_12H_MINUTES = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun ticks(
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean = true,
        windowMillis: Long = GraphMarkers.DEFAULT_WINDOW_MILLIS,
    ): List<GraphTimeTick> {
        if (windowMillis <= 0L) return emptyList()
        val windowStart = now - windowMillis
        var cursor = Instant.ofEpochMilli(windowStart).atZone(zone).truncatedTo(ChronoUnit.HOURS)
        if (cursor.toInstant().toEpochMilli() < windowStart) {
            cursor = cursor.plusHours(1)
        }
        val ticks = mutableListOf<GraphTimeTick>()
        while (true) {
            val t = cursor.toInstant().toEpochMilli()
            if (t > now) break
            val fmt = when {
                is24Hour -> FORMAT_24H
                cursor.minute == 0 -> FORMAT_12H
                else -> FORMAT_12H_MINUTES
            }
            ticks += GraphTimeTick(timeMillis = t, label = cursor.format(fmt))
            cursor = cursor.plusHours(1)
        }
        return ticks
    }
}
