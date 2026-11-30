package app.steadmo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventHistoryTest {
    private val min = 60_000L

    @Test fun `adds sorts deduplicates and prunes beyond 90 days`() {
        val log = EventLog()
        val e1 = HistoryEvent(10 * min, EventType.TREATED)
        val e2 = HistoryEvent(5 * min, EventType.URGENT_LOW, detail = "2.8 mmol/L")
        assertTrue(log.add(e1))
        assertTrue(log.add(e2))
        assertFalse(log.add(e1))
        assertEquals(listOf(e2, e1), log.all)
        assertEquals(e1, log.latest)

        val future = EventLog.RETENTION_MILLIS + 10 * min
        val e3 = HistoryEvent(future, EventType.BACK_IN_RANGE)
        assertTrue(log.add(e3, now = future))
        assertEquals(listOf(e1, e3), log.all)

        assertTrue(log.prune(future + 1))
        assertEquals(listOf(e3), log.all)
        assertFalse(log.prune(future + 1))
    }

    @Test fun `merge combines snapshots without duplicates and preserves follower events`() {
        val local = HistoryEvent(10 * min, EventType.FOLLOWER_ESCALATION, EventSource.FOLLOWER, detail = "Urgent low")
        val shared = HistoryEvent(5 * min, EventType.URGENT_LOW, EventSource.PRIMARY)
        val log = EventLog(listOf(local, shared))

        val incoming = listOf(
            shared,
            HistoryEvent(15 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 42.0, bolusUnits = 3.6),
        )
        assertTrue(log.merge(incoming, now = 20 * min))
        assertEquals(3, log.all.size)
        assertFalse(log.merge(incoming, now = 20 * min))

        val tooOld = listOf(HistoryEvent(0L, EventType.LOW))
        assertTrue(log.merge(tooOld, now = EventLog.RETENTION_MILLIS + 100 * min))
        assertEquals(emptyList<HistoryEvent>(), log.all)
        assertFalse(log.merge(tooOld, now = EventLog.RETENTION_MILLIS + 100 * min))
    }

    @Test fun `encode and decode round-trip with commas quotes and corrupt lines`() {
        val events = listOf(
            HistoryEvent(1_000L, EventType.MEAL_TAPPED, EventSource.PRIMARY, carbsGrams = 45.0),
            HistoryEvent(2_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 42.5, bolusUnits = 3.65, detail = "Check \"site\", tubing"),
            HistoryEvent(3_000L, EventType.FOLLOWER_DISMISSED, EventSource.FOLLOWER, detail = "Urgent low"),
        )
        val encoded = EventLog(events).encode()
        val decoded = EventLog.decode("$encoded\n\nbad-line\n123,UNKNOWN_TYPE,PRIMARY,,,\n123,TREATED,UNKNOWN_SOURCE,,,\n")
        assertEquals(events, decoded.all)
        assertEquals(emptyList<HistoryEvent>(), EventLog.decode("   ").all)
    }

    @Test fun `amountsLabel subtitle and formatAmount format cleanly`() {
        assertEquals("45", HistoryEvent.formatAmount(45.0))
        assertEquals("3.6", HistoryEvent.formatAmount(3.60))
        assertEquals("3.65", HistoryEvent.formatAmount(3.651))

        val mealTap = HistoryEvent(1L, EventType.MEAL_TAPPED, carbsGrams = 40.0)
        assertEquals("40 g", mealTap.amountsLabel())
        assertEquals("40 g (prefill)", mealTap.subtitle())

        val bolus = HistoryEvent(2L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6, detail = "Confirmed")
        assertEquals("3.6 U · 45 g", bolus.amountsLabel())
        assertEquals("3.6 U · 45 g · Confirmed", bolus.subtitle())

        val plain = HistoryEvent(3L, EventType.TREATED)
        assertNull(plain.amountsLabel())
        assertNull(plain.subtitle())

        val mode = HistoryEvent(4L, EventType.AUTO_MODE_CHANGED, detail = "On")
        assertEquals("On", mode.subtitle())
    }

    @Test fun `nearestReading prefers closest reading within window and breaks ties to earlier reading`() {
        val readings = listOf(
            Reading(0 * min, 5.0),
            Reading(10 * min, 6.0),
            Reading(30 * min, 8.0),
        )
        assertEquals(Reading(0 * min, 5.0), EventLog.nearestReading(5 * min, readings))
        assertEquals(Reading(10 * min, 6.0), EventLog.nearestReading(8 * min, readings))
        assertNull(EventLog.nearestReading(20 * min, readings, maxDeltaMillis = 5 * min))
        assertNull(EventLog.nearestReading(5 * min, emptyList()))
    }
}
