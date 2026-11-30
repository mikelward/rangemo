package app.steadmo.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Exports readings and events as a single chronological RFC-4180 CSV file for
 * offline analysis (`SPEC.md` §4.21).
 *
 * Glucose columns (`glucose_mmol`, `glucose_mgdl`, `bound`) are populated only
 * on `reading` rows so spreadsheet averages and time-in-range formulas never
 * double-count readings, while `event` rows sit chronologically right beside
 * their surrounding readings.
 */
object HistoryExport {
    const val HEADER =
        "timestamp_ms,local_time,record_type,glucose_mmol,glucose_mgdl,bound,event_type,carbs_g,bolus_u,auto_mode,detail,source"

    private val LOCAL_TIME_FMT = DateTimeFormatter.ISO_OFFSET_DATE_TIME
    private val FILE_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private sealed interface Row {
        val timeMillis: Long
        val sortOrder: Int

        data class ReadingRow(val reading: Reading) : Row {
            override val timeMillis: Long get() = reading.timeMillis
            override val sortOrder: Int get() = 0
        }

        data class EventRow(val event: HistoryEvent) : Row {
            override val timeMillis: Long get() = event.timeMillis
            override val sortOrder: Int get() = 1
        }
    }

    /** Formats [readings] and [events] into a single chronological UTF-8 CSV string. */
    fun toCsv(
        readings: List<Reading>,
        events: List<HistoryEvent>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val rows = ArrayList<Row>(readings.size + events.size)
        for (r in readings) rows += Row.ReadingRow(r)
        for (e in events) rows += Row.EventRow(e)
        rows.sortWith(compareBy<Row>({ it.timeMillis }, { it.sortOrder }))

        val sb = StringBuilder(HEADER.length + 1 + rows.size * 72)
        sb.append(HEADER).append('\n')
        for (row in rows) {
            val localTime = Instant.ofEpochMilli(row.timeMillis).atZone(zone).format(LOCAL_TIME_FMT)
            when (row) {
                is Row.ReadingRow -> {
                    val r = row.reading
                    val mmol = String.format(Locale.US, "%.1f", r.mmol)
                    val mgdl = (r.mmol * MGDL_PER_MMOL).roundToInt().toString()
                    val bound = r.bound?.name.orEmpty()
                    sb.append(r.timeMillis).append(',')
                        .append(localTime).append(',')
                        .append("reading,")
                        .append(mmol).append(',')
                        .append(mgdl).append(',')
                        .append(bound).append(',')
                        .append(",,,,,")
                        .append('\n')
                }
                is Row.EventRow -> {
                    val e = row.event
                    val autoMode = if (e.type == EventType.AUTO_MODE_CHANGED) e.detail.orEmpty() else ""
                    val detail = if (e.type == EventType.AUTO_MODE_CHANGED) "" else e.detail.orEmpty()
                    sb.append(e.timeMillis).append(',')
                        .append(localTime).append(',')
                        .append("event,,,,")
                        .append(e.type.name).append(',')
                        .append(e.carbsGrams?.let(HistoryEvent::formatAmount).orEmpty()).append(',')
                        .append(e.bolusUnits?.let(HistoryEvent::formatAmount).orEmpty()).append(',')
                        .append(csvField(autoMode)).append(',')
                        .append(csvField(detail)).append(',')
                        .append(e.source.name)
                        .append('\n')
                }
            }
        }
        return sb.toString()
    }

    /** Suggested filename for Android's save picker and share sheet. */
    fun fileName(
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        personName: String? = null,
    ): String {
        val date = Instant.ofEpochMilli(now).atZone(zone).format(FILE_DATE_FMT)
        val slug = personName?.trim()?.lowercase(Locale.US)
            ?.replace(Regex("""[^a-z0-9]+"""), "-")
            ?.trim('-')
            ?.take(24)
            .orEmpty()
        return if (slug.isEmpty()) "steadmo-history-$date.csv" else "steadmo-$slug-history-$date.csv"
    }

    /** Escapes [value] per RFC 4180 (quoting when it contains commas, quotes, CR, or LF). */
    fun csvField(value: String): String {
        val sanitized = value.replace('\r', ' ').replace('\n', ' ')
        return if (sanitized.any { it == ',' || it == '"' }) {
            "\"${sanitized.replace("\"", "\"\"")}\""
        } else {
            sanitized
        }
    }
}
