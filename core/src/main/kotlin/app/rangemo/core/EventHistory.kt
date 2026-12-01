package app.rangemo.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** High-level grouping for filtering the on-device event history timeline. */
enum class EventCategory(val label: String) {
    ALERT("Alerts"),
    ACTION("Actions"),
    LOOP("Loop"),
}

/** Where an event originated. */
enum class EventSource(val label: String) {
    /** Recorded on the primary phone by Rangemo. */
    PRIMARY("Primary"),
    /** Observed directly from CamAPS FX (e.g. final delivered bolus/carbs or active mode countdown). */
    CAMAPS("CamAPS FX"),
    /** Recorded locally on a follower phone (e.g. escalated alert, local dismiss, signal loss). */
    FOLLOWER("Follower"),
}

/**
 * Events recorded in Rangemo's on-device history on both Primary and Follower
 * (`SPEC.md` §4.21).
 */
enum class EventType(val category: EventCategory, val label: String) {
    // Alerts
    URGENT_LOW(EventCategory.ALERT, "Urgent low"),
    LOW(EventCategory.ALERT, "Low"),
    VERY_HIGH(EventCategory.ALERT, "Very high"),
    STUCK_HIGH(EventCategory.ALERT, "Stuck high"),
    LOW_SOON(EventCategory.ALERT, "Low soon"),
    FALLING_FAST(EventCategory.ALERT, "Falling fast"),
    HIGH_SOON(EventCategory.ALERT, "High soon"),
    RISING_FAST(EventCategory.ALERT, "Rising fast"),
    BACK_IN_RANGE(EventCategory.ALERT, "Back in range"),
    SIGNAL_LOSS(EventCategory.ALERT, "Signal loss"),
    FOLLOWER_ESCALATION(EventCategory.ALERT, "Follower alert"),

    // Actions
    TREATED(EventCategory.ACTION, "Treated"),
    CHANGED(EventCategory.ACTION, "Changed"),
    KETONES(EventCategory.ACTION, "Ketones"),
    HELP(EventCategory.ACTION, "Help requested"),
    ALERT_SNOOZED(EventCategory.ACTION, "Alert snoozed"),
    FOLLOWER_DISMISSED(EventCategory.ACTION, "Alert dismissed"),
    BOOST_TAPPED(EventCategory.ACTION, "Boost tapped"),
    EASE_OFF_TAPPED(EventCategory.ACTION, "Ease-off tapped"),
    MEAL_TAPPED(EventCategory.ACTION, "Meal tapped"),
    BOLUS_DELIVERED(EventCategory.ACTION, "Bolus delivered"),

    // Loop / CamAPS FX state
    AUTO_MODE_CHANGED(EventCategory.LOOP, "Auto mode"),
    BOOST_STARTED(EventCategory.LOOP, "Boost on"),
    BOOST_ENDED(EventCategory.LOOP, "Boost ended"),
    EASE_OFF_STARTED(EventCategory.LOOP, "Ease-off on"),
    EASE_OFF_ENDED(EventCategory.LOOP, "Ease-off ended"),
}

/**
 * One timestamped entry in Rangemo's event history.
 *
 * [carbsGrams] holds prefilled grams on [EventType.MEAL_TAPPED] or final carbs
 * observed in CamAPS FX on [EventType.BOLUS_DELIVERED]. [bolusUnits] holds the
 * final insulin bolus observed in CamAPS FX when accessibility is enabled.
 */
data class HistoryEvent(
    val timeMillis: Long,
    val type: EventType,
    val source: EventSource = EventSource.PRIMARY,
    val carbsGrams: Double? = null,
    val bolusUnits: Double? = null,
    val detail: String? = null,
) {
    /** Compact display of insulin and/or carb amounts, e.g. "3.6 U · 45 g", or null if neither is set. */
    fun amountsLabel(): String? {
        val parts = listOfNotNull(
            bolusUnits?.let { "${formatAmount(it)} U" },
            carbsGrams?.let { "${formatAmount(it)} g" },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** Subtitle shown under the event title in the timeline, or null if none applies. */
    fun subtitle(): String? {
        val parts = mutableListOf<String>()
        amountsLabel()?.let { amount ->
            if (type == EventType.MEAL_TAPPED) {
                parts += "$amount (prefill)"
            } else {
                parts += amount
            }
        }
        detail?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    companion object {
        /** Formats a carb or insulin amount cleanly without unnecessary trailing zeroes. */
        fun formatAmount(value: Double): String {
            val rounded = (value * 100.0).roundToLong() / 100.0
            val whole = rounded.roundToLong()
            if (abs(rounded - whole) < 1e-6) return whole.toString()
            val text = String.format(Locale.US, "%.2f", rounded)
            return text.trimEnd('0').trimEnd('.')
        }
    }
}

/**
 * Events recorded on-device, oldest first, kept for [RETENTION_MILLIS] (90 days).
 *
 * Deduplicates exact entries so merging rolling 24-hour snapshots on Follower
 * never duplicates events.
 */
class EventLog(initial: List<HistoryEvent> = emptyList()) {
    private val events = initial
        .distinct()
        .sortedWith(EVENT_ORDER)
        .toMutableList()

    val all: List<HistoryEvent> get() = events.toList()
    val latest: HistoryEvent? get() = events.lastOrNull()

    /** Adds [event] if not already present, prunes expired entries, and returns whether the log changed. */
    fun add(event: HistoryEvent, now: Long = event.timeMillis): Boolean {
        val before = events.size
        val added = if (event !in events) {
            events += event
            events.sortWith(EVENT_ORDER)
            true
        } else {
            false
        }
        val pruned = prune(now)
        return added || pruned || events.size != before
    }

    /** Merges [incoming] events without duplicates and prunes anything older than [RETENTION_MILLIS]. */
    fun merge(incoming: List<HistoryEvent>, now: Long): Boolean {
        val existing = events.toHashSet()
        var changed = false
        val cutoff = now - RETENTION_MILLIS
        for (event in incoming) {
            if (event.timeMillis >= cutoff && existing.add(event)) {
                events += event
                changed = true
            }
        }
        if (changed) events.sortWith(EVENT_ORDER)
        if (prune(now)) changed = true
        return changed
    }

    /** Drops events older than [RETENTION_MILLIS] relative to [now]. */
    fun prune(now: Long): Boolean {
        val cutoff = now - RETENTION_MILLIS
        return events.removeAll { it.timeMillis < cutoff }
    }

    /** One RFC-4180 CSV row per event (`time,type,source,carbs,bolus,detail`), for on-device storage. */
    fun encode(): String = events.joinToString("\n") { e ->
        listOf(
            e.timeMillis.toString(),
            e.type.name,
            e.source.name,
            e.carbsGrams?.let(HistoryEvent::formatAmount).orEmpty(),
            e.bolusUnits?.let(HistoryEvent::formatAmount).orEmpty(),
            HistoryExport.csvField(e.detail.orEmpty()),
        ).joinToString(",")
    }

    companion object {
        const val RETENTION_MILLIS = 90L * 24 * 60 * 60_000L
        const val NEAREST_READING_MAX_DELTA_MILLIS = 10 * 60_000L

        private val EVENT_ORDER = compareBy<HistoryEvent>(
            { it.timeMillis },
            { it.type.ordinal },
            { it.source.ordinal },
            { it.detail.orEmpty() },
        )

        /** Reads [encode]'s output, skipping lines that cannot be parsed. */
        fun decode(text: String): EventLog {
            if (text.isBlank()) return EventLog()
            val parsed = text.lineSequence().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val cols = parseCsvLine(line)
                val time = cols.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val typeName = cols.getOrNull(1) ?: return@mapNotNull null
                val type = EventType.entries.firstOrNull { it.name == typeName } ?: return@mapNotNull null
                val sourceName = cols.getOrNull(2) ?: EventSource.PRIMARY.name
                val source = EventSource.entries.firstOrNull { it.name == sourceName } ?: return@mapNotNull null
                val carbs = cols.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                val bolus = cols.getOrNull(4)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                val detail = cols.getOrNull(5)?.takeIf { it.isNotEmpty() }
                HistoryEvent(time, type, source, carbs, bolus, detail)
            }.toList()
            return EventLog(parsed)
        }

        /**
         * Finds the closest reading within [maxDeltaMillis] of [eventTime] (preferring the
         * most recent reading at or before [eventTime] on ties) for contextual display.
         */
        fun nearestReading(
            eventTime: Long,
            readings: List<Reading>,
            maxDeltaMillis: Long = NEAREST_READING_MAX_DELTA_MILLIS,
        ): Reading? {
            if (readings.isEmpty()) return null
            var best: Reading? = null
            var bestDelta = Long.MAX_VALUE
            for (r in readings) {
                val delta = abs(eventTime - r.timeMillis)
                if (delta > maxDeltaMillis) continue
                val better = delta < bestDelta ||
                    (delta == bestDelta && best != null && r.timeMillis <= eventTime && best.timeMillis > eventTime)
                if (better) {
                    best = r
                    bestDelta = delta
                }
            }
            return best
        }

        internal fun parseCsvLine(line: String): List<String> {
            val out = mutableListOf<String>()
            val field = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    inQuotes && c == '"' -> {
                        if (i + 1 < line.length && line[i + 1] == '"') {
                            field.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    }
                    !inQuotes && c == '"' && field.isEmpty() -> inQuotes = true
                    !inQuotes && c == ',' -> {
                        out += field.toString()
                        field.setLength(0)
                    }
                    else -> field.append(c)
                }
                i++
            }
            out += field.toString()
            return out
        }
    }
}
