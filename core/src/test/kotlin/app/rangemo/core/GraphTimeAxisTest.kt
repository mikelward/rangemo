package app.rangemo.core

import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class GraphTimeAxisTest {
    @Test fun `emits whole hours inside 3-hour window in 24-hour and 12-hour formats`() {
        val now = ZonedDateTime.of(2026, 11, 27, 13, 26, 40, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val ticks24 = GraphTimeAxis.ticks(now, zone = ZoneOffset.UTC, is24Hour = true)
        assertEquals(
            listOf(
                GraphTimeTick(ZonedDateTime.of(2026, 11, 27, 11, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), "11:00"),
                GraphTimeTick(ZonedDateTime.of(2026, 11, 27, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), "12:00"),
                GraphTimeTick(ZonedDateTime.of(2026, 11, 27, 13, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), "13:00"),
            ),
            ticks24,
        )

        val ticks12 = GraphTimeAxis.ticks(now, zone = ZoneOffset.UTC, is24Hour = false)
        assertEquals(listOf("11 AM", "12 PM", "1 PM"), ticks12.map { it.label })
    }

    @Test fun `includes both endpoints when now lands exactly on the hour`() {
        val now = ZonedDateTime.of(2026, 11, 27, 13, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val ticks = GraphTimeAxis.ticks(now, zone = ZoneOffset.UTC, is24Hour = true)
        assertEquals(listOf("10:00", "11:00", "12:00", "13:00"), ticks.map { it.label })
    }

    @Test fun `handles midnight rollover, half-hour offsets, and DST transitions`() {
        // Midnight rollover in 12-hour format
        val afterMidnight = ZonedDateTime.of(2026, 11, 28, 1, 15, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(
            listOf("11 PM", "12 AM", "1 AM"),
            GraphTimeAxis.ticks(afterMidnight, zone = ZoneOffset.UTC, is24Hour = false).map { it.label },
        )

        // Half-hour timezone (Asia/Kolkata, UTC+05:30): whole local hours
        val kolkata = ZoneId.of("Asia/Kolkata")
        val istNow = ZonedDateTime.of(2026, 11, 27, 13, 20, 0, 0, kolkata).toInstant().toEpochMilli()
        assertEquals(
            listOf("11:00", "12:00", "13:00"),
            GraphTimeAxis.ticks(istNow, zone = kolkata, is24Hour = true).map { it.label },
        )

        // DST fall-back (America/New_York, 2026-11-01): repeated 01:00 hour still emits 3 distinct real-hour ticks
        val ny = ZoneId.of("America/New_York")
        val fallBackNow = ZonedDateTime.of(2026, 11, 1, 2, 30, 0, 0, ny).toInstant().toEpochMilli()
        val fallBackTicks = GraphTimeAxis.ticks(fallBackNow, zone = ny, is24Hour = true)
        assertEquals(listOf("01:00", "01:00", "02:00"), fallBackTicks.map { it.label })
        assertEquals(3, fallBackTicks.map { it.timeMillis }.distinct().size)

        // DST spring-forward (America/New_York, 2026-03-08): skips 02:00 cleanly
        val springNow = ZonedDateTime.of(2026, 3, 8, 4, 15, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            listOf("01:00", "03:00", "04:00"),
            GraphTimeAxis.ticks(springNow, zone = ny, is24Hour = true).map { it.label },
        )

        // 30-minute DST shift (Australia/Lord_Howe): preserves minutes in 12-hour format if off the hour
        val lordHowe = ZoneId.of("Australia/Lord_Howe")
        val lhNow = ZonedDateTime.of(2026, 10, 4, 4, 0, 0, 0, lordHowe).toInstant().toEpochMilli()
        assertEquals(
            listOf("1 AM", "2:30 AM", "3:30 AM"),
            GraphTimeAxis.ticks(lhNow, zone = lordHowe, is24Hour = false).map { it.label },
        )
    }

    @Test fun `returns empty list for non-positive window`() {
        assertEquals(emptyList<GraphTimeTick>(), GraphTimeAxis.ticks(1_000_000L, ZoneOffset.UTC, windowMillis = 0L))
    }
}
