package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupplyTrackerTest {
    private val hour = SupplyTracker.HOUR_MILLIS
    private val now = 1_000 * hour

    @Test fun `age and due rules follow defaults for Site, Insulin and Sensor`() {
        val fresh = SupplyState(
            changedAt = mapOf(
                SupplyKind.SITE to now - 59 * hour,
                SupplyKind.INSULIN to now - 48 * hour,
                SupplyKind.SENSOR to now - 200 * hour,
            ),
        )
        assertFalse(SupplyTracker.isDue(fresh, SupplyKind.SITE, now))
        assertFalse(SupplyTracker.isDue(fresh, SupplyKind.INSULIN, now))
        assertFalse(SupplyTracker.isDue(fresh, SupplyKind.SENSOR, now))
        assertEquals(emptyList<SupplyKind>(), SupplyTracker.dueKinds(fresh, now))
        assertNull(SupplyTracker.highAlertNote(fresh, now))

        val due = SupplyState(
            changedAt = mapOf(
                SupplyKind.SITE to now - 60 * hour,
                SupplyKind.INSULIN to now - 65 * hour,
                SupplyKind.SENSOR to now - 240 * hour,
            ),
        )
        assertTrue(SupplyTracker.isDue(due, SupplyKind.SITE, now))
        assertTrue(SupplyTracker.isDue(due, SupplyKind.INSULIN, now))
        assertTrue(SupplyTracker.isDue(due, SupplyKind.SENSOR, now))
        assertEquals(listOf(SupplyKind.SITE, SupplyKind.INSULIN, SupplyKind.SENSOR), SupplyTracker.dueKinds(due, now))
        assertEquals(
            "Site (2.5 d) and insulin (2.7 d) are due for a change.",
            SupplyTracker.highAlertNote(due, now),
        )
    }

    @Test fun `highAlertNote reports site or insulin individually and ignores sensor`() {
        val siteOnly = SupplyState(
            changedAt = mapOf(
                SupplyKind.SITE to now - 72 * hour,
                SupplyKind.SENSOR to now - 250 * hour,
            ),
        )
        assertEquals("Site is 3 d old.", SupplyTracker.highAlertNote(siteOnly, now))

        val insulinOnly = SupplyState(
            changedAt = mapOf(SupplyKind.INSULIN to now - 62 * hour),
        )
        assertEquals("Insulin is 2.6 d old.", SupplyTracker.highAlertNote(insulinOnly, now))
    }

    @Test fun `formatAge handles minutes, hours and days`() {
        assertEquals("just now", SupplyTracker.formatAge(30_000L))
        assertEquals("12 min", SupplyTracker.formatAge(12 * 60_000L))
        assertEquals("18 h", SupplyTracker.formatAge(18 * hour))
        assertEquals("2.5 d", SupplyTracker.formatAge(60 * hour))
        assertEquals("3 d", SupplyTracker.formatAge(72 * hour))
        assertNull(SupplyTracker.ageMillis(SupplyState(), SupplyKind.SITE, now))
        assertNull(SupplyTracker.ageMillis(SupplyState(mapOf(SupplyKind.SITE to now + 1000)), SupplyKind.SITE, now))
    }
}
