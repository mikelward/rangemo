package app.steadmo.core

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryExportTest {
    private val utc = ZoneOffset.UTC

    @Test fun `exports single chronological CSV with readings before tied events and blank glucose on event rows`() {
        val t0 = Instant.parse("2026-11-29T10:00:00Z").toEpochMilli()
        val t1 = Instant.parse("2026-11-29T10:05:00Z").toEpochMilli()
        val t2 = Instant.parse("2026-11-29T10:07:00Z").toEpochMilli()
        val readings = listOf(
            Reading(t1, 2.2, Bound.BELOW),
            Reading(t0, 6.4),
        )
        val events = listOf(
            HistoryEvent(t2, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6, detail = "Lunch, \"pasta\""),
            HistoryEvent(t0, EventType.AUTO_MODE_CHANGED, EventSource.PRIMARY, detail = "On"),
            HistoryEvent(t1, EventType.URGENT_LOW, EventSource.PRIMARY),
        )

        val csv = HistoryExport.toCsv(readings, events, zone = utc)
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals(6, lines.size)
        assertEquals(HistoryExport.HEADER, lines[0])
        assertEquals("$t0,2026-11-29T10:00:00Z,reading,6.4,115,,,,,,,", lines[1])
        assertEquals("$t0,2026-11-29T10:00:00Z,event,,,,AUTO_MODE_CHANGED,,,On,,PRIMARY", lines[2])
        assertEquals("$t1,2026-11-29T10:05:00Z,reading,2.2,40,BELOW,,,,,,", lines[3])
        assertEquals("$t1,2026-11-29T10:05:00Z,event,,,,URGENT_LOW,,,,,PRIMARY", lines[4])
        assertEquals(
            "$t2,2026-11-29T10:07:00Z,event,,,,BOLUS_DELIVERED,45,3.6,,\"Lunch, \"\"pasta\"\"\",CAMAPS",
            lines[5],
        )
    }

    @Test fun `fileName formats primary and sanitized follower names`() {
        val now = Instant.parse("2026-11-29T15:00:00Z").toEpochMilli()
        assertEquals("steadmo-history-2026-11-29.csv", HistoryExport.fileName(now, utc))
        assertEquals("steadmo-alex-history-2026-11-29.csv", HistoryExport.fileName(now, utc, "Alex"))
        assertEquals("steadmo-sam-jr-history-2026-11-29.csv", HistoryExport.fileName(now, utc, "  Sam Jr.! "))
        assertEquals("steadmo-history-2026-11-29.csv", HistoryExport.fileName(now, utc, "   "))
    }

    @Test fun `csvField sanitizes newlines and quotes commas`() {
        assertEquals("plain", HistoryExport.csvField("plain"))
        assertEquals("a b c", HistoryExport.csvField("a\nb\rc"))
        assertTrue(HistoryExport.csvField("a,b").startsWith("\""))
    }
}
