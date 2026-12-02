package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PumpInfoTest {
    private val now = 1_700_000_000_000L

    @Test fun `parse extracts all fields from captured CamAPS FX Information dialog`() {
        val lines = listOf(
            "Information",
            "Active insulin: 1.65 U",
            "Insulin infusion rate: 1.95 U/h",
            "Pump reservoir: 126 U",
            "Pump battery: 60 %",
            "Bolus: 4.40 U 3 h 9 min ago",
            "Pump connect: 9 min ago",
            "Sensor data: 0 min ago",
            "Target glucose: 5.8 mmol/L",
            "Insulin today: 28.2 U",
            "Insulin yesterday: 42.6 U",
            "Glucose today: 9.1 mmol/L",
            "Glucose yesterday: 9.5 mmol/L",
        )
        val info = PumpInfo.parse(lines, now)
        assertNotNull(info)
        info!!
        assertEquals(now, info.capturedAt)
        assertEquals(1.65, info.activeInsulinUnits!!, 1e-9)
        assertEquals(1.95, info.infusionRateUnitsPerHour!!, 1e-9)
        assertEquals(126, info.reservoirUnits)
        assertEquals(60, info.batteryPercent)
        assertEquals(4.40, info.lastBolusUnits!!, 1e-9)
        assertEquals("3 h 9 min ago", info.lastBolusAgo)
        assertEquals(9, info.pumpConnectMinutesAgo)
        assertEquals(5.8, info.targetMmol!!, 1e-9)
        assertEquals(28.2, info.insulinTodayUnits!!, 1e-9)
        assertEquals(42.6, info.insulinYesterdayUnits!!, 1e-9)
        assertTrue(info.isFresh(now + 5 * 60_000L))
        assertFalse(info.isFresh(now + PumpInfo.STALE_MILLIS + 1L))
    }

    @Test fun `parse converts mgdl target, handles commas, and ignores non-info screens`() {
        val mgdl = PumpInfo.parse(
            listOf("Active insulin: 0,85 U", "Target glucose: 105 mg/dL", "Pump connect: 1 h 5 min ago"),
            now,
        )
        assertNotNull(mgdl)
        assertEquals(0.85, mgdl!!.activeInsulinUnits!!, 1e-9)
        assertEquals(5.8, mgdl.targetMmol!!, 1e-9)
        assertEquals(65, mgdl.pumpConnectMinutesAgo)

        assertNull(PumpInfo.parse(listOf("CamAPS FX", "11.5", "mmol/L", "Boost", "Ease-off"), now))
        assertNull(PumpInfo.parse(listOf("Active insulin: 1.0 U"), now))
    }

    @Test fun `callouts surface factual warnings for low with IOB, high with basal and overdue site, and pump health`() {
        val info = PumpInfoSnapshot(
            capturedAt = now,
            activeInsulinUnits = 1.65,
            infusionRateUnitsPerHour = 1.95,
            reservoirUnits = 15,
            batteryPercent = 15,
            pumpConnectMinutesAgo = 25,
        )
        val lowCallouts = PumpInfo.callouts(
            info = info,
            latest = Reading(now - 60_000L, 3.6),
            trend = null,
            now = now,
        )
        assertTrue(lowCallouts.any { it.text.contains("1.65 U active insulin") && it.severity == PumpCalloutSeverity.WARN })
        assertTrue(lowCallouts.any { it.text.contains("25 min ago") })
        assertTrue(lowCallouts.any { it.text.contains("reservoir low (15 U)") })
        assertTrue(lowCallouts.any { it.text.contains("battery low (15%)") })

        val highOverdue = PumpInfo.callouts(
            info = info.copy(reservoirUnits = 100, batteryPercent = 80, pumpConnectMinutesAgo = 5),
            latest = Reading(now - 60_000L, 12.2),
            trend = null,
            supplies = SupplyState(changedAt = mapOf(SupplyKind.SITE to now - 62 * SupplyTracker.HOUR_MILLIS)),
            now = now,
        )
        assertEquals(1, highOverdue.size)
        assertEquals(PumpCalloutSeverity.WARN, highOverdue.single().severity)
        assertTrue(highOverdue.single().text.contains("1.95 U/h"))
        assertTrue(highOverdue.single().text.contains("Site is 2.6 d old."))

        val highFreshSite = PumpInfo.callouts(
            info = info.copy(reservoirUnits = 100, batteryPercent = 80, pumpConnectMinutesAgo = 5),
            latest = Reading(now - 60_000L, 12.2),
            trend = null,
            now = now,
        )
        assertEquals(1, highFreshSite.size)
        assertEquals(PumpCalloutSeverity.INFO, highFreshSite.single().severity)
        assertTrue(highFreshSite.single().text.contains("1.95 U/h"))
        assertTrue(highFreshSite.single().text.contains("1.65 U"))

        // Stale snapshot produces no callouts.
        assertTrue(
            PumpInfo.callouts(
                info = info.copy(capturedAt = now - PumpInfo.STALE_MILLIS - 1L),
                latest = Reading(now - 60_000L, 12.2),
                trend = null,
                now = now,
            ).isEmpty(),
        )
    }

    @Test fun `pump connect age includes elapsed time since snapshot capture`() {
        val capturedAt = 10_000_000L
        val info = PumpInfoSnapshot(capturedAt = capturedAt, pumpConnectMinutesAgo = 19)
        val fiveMinLater = capturedAt + 5 * 60_000L

        assertEquals(24, info.effectivePumpConnectMinutesAgo(fiveMinLater))
        val callouts = PumpInfo.callouts(info = info, latest = null, trend = null, now = fiveMinLater)
        assertTrue(callouts.any { it.text.contains("24 min ago") && it.severity == PumpCalloutSeverity.WARN })
    }

    @Test fun `last bolus age advances as snapshot ages`() {
        val capturedAt = 10_000_000L
        val recent = PumpInfo.parse(listOf("Active insulin: 2.00 U", "Bolus: 3.50 U 0 min ago"), capturedAt)!!
        assertEquals(0, recent.lastBolusMinutesAgo)
        assertEquals("9 min ago", recent.effectiveLastBolusAgo(capturedAt + 9 * 60_000L))

        val older = PumpInfo.parse(listOf("Active insulin: 1.00 U", "Bolus: 4.40 U 1 h 55 min ago"), capturedAt)!!
        assertEquals("2 h ago", older.effectiveLastBolusAgo(capturedAt + 5 * 60_000L))
        assertEquals("2 h 3 min ago", older.effectiveLastBolusAgo(capturedAt + 8 * 60_000L))
        assertTrue(older.sameValuesAs(older.copy(capturedAt = capturedAt + 5_000L)))
        assertFalse(older.sameValuesAs(older.copy(activeInsulinUnits = 1.25)))
    }
}
