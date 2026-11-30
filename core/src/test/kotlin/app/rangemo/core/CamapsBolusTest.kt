package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CamapsBolusTest {
    private fun screen(vararg children: ScreenNode) = ScreenNode(className = "FrameLayout", children = children.toList())
    private fun label(text: String) = ScreenNode(text = text)
    private fun button(text: String) = ScreenNode(text = text, clickable = true)
    private fun field(text: String? = null, hint: String? = null) = ScreenNode(text = text, hint = hint, editable = true)

    private fun camapsCalculator(carbs: String, totalUnits: String) = screen(
        label("CamAPS FX"),
        label("Carbs"), label("g CHO"), ScreenNode(text = carbs, clickable = true),
        label("="), label("3.4"), label(totalUnits), label("Total Units"),
        button("Cancel"), button("Next"),
    )

    private val carbDialog = screen(
        label("Carbohydrates"),
        field(text = "45", hint = "Value"),
        label("g CHO"),
        button("Cancel"),
        button("Confirm"),
    )

    private fun confirmScreen(bolusText: String, carbsText: String? = null) = screen(
        label("Bolus"),
        *(listOfNotNull(carbsText?.let(::label)) + label(bolusText)).toTypedArray(),
        button("Cancel"),
        button("Deliver"),
    )

    @Test fun `reads final carbs and total units from CamAPS FX v1_4 calculator and emits on Deliver click`() {
        val tracker = CamapsBolusTracker()
        val t0 = 10_000L
        assertNull(tracker.onScreen(camapsCalculator("45", "3.6"), t0))
        // Confirming the Carbohydrates entry dialog must NOT count as bolus delivery.
        assertTrue(CamapsBolusReader.isCarbEntryDialog(carbDialog))
        assertNull(tracker.onClick("Confirm", carbDialog, t0 + 1_000))

        // Confirmation screen with Deliver click emits the final observed bolus + carbs.
        val delivered = tracker.onClick("Deliver", confirmScreen("Bolus: 3.6 U"), t0 + 5_000)
        assertNotNull(delivered)
        assertEquals(45.0, delivered!!.carbsGrams!!, 1e-6)
        assertEquals(3.6, delivered.bolusUnits!!, 1e-6)
        assertEquals(t0 + 5_000, delivered.timeMillis)

        // Subsequent "Delivering bolus" progress screen inside 60s dedup window does not double-record.
        val progress = screen(label("Delivering bolus"), label("1.2 / 3.6 U"))
        assertNull(tracker.onScreen(progress, t0 + 10_000))
    }

    @Test fun `emits from delivering screen directly when click event was not seen`() {
        val tracker = CamapsBolusTracker()
        val t0 = 10_000L
        assertNull(tracker.onScreen(camapsCalculator("30", "2.4"), t0))
        val progress = screen(label("Delivering bolus"), label("Delivering 0.5 / 2.4 U"))
        val delivered = tracker.onScreen(progress, t0 + 4_000)
        assertEquals(ObservedBolus(carbsGrams = 30.0, bolusUnits = 2.4, timeMillis = t0 + 4_000), delivered)
    }

    @Test fun `handles correction bolus without carbs and cancel clearing draft`() {
        val tracker = CamapsBolusTracker()
        assertNull(tracker.onScreen(camapsCalculator("---", "1.5"), 1_000L))
        val delivered = tracker.onClick("Confirm", screen(label("Bolus 1.5 U"), button("Confirm")), 5_000L)
        assertEquals(ObservedBolus(carbsGrams = null, bolusUnits = 1.5, timeMillis = 5_000L), delivered)

        // Cancel clears pending draft so a later unrelated Confirm emits nothing.
        assertNull(tracker.onScreen(camapsCalculator("40", "3.0"), 100_000L))
        assertNull(tracker.onClick("Cancel", camapsCalculator("40", "3.0"), 101_000L))
        assertNull(tracker.onClick("Deliver", screen(label("Bolus"), button("Deliver")), 102_000L))
    }

    @Test fun `ignores expired drafts and non-bolus screens`() {
        val tracker = CamapsBolusTracker()
        val home = screen(label("CamAPS FX"), label("Auto mode"), label("On"), label("6.4"), label("mmol/L"))
        assertNull(CamapsBolusReader.readDraft(home, 0L))
        assertNull(tracker.onScreen(camapsCalculator("45", "3.6"), 0L))
        assertNull(tracker.onClick("Deliver", screen(label("Deliver"), button("Deliver")), CamapsBolusTracker.DRAFT_TTL_MILLIS + 1))
        assertFalse(CamapsBolusReader.isDeliveryClick("Cancel", confirmScreen("Bolus: 3.6 U")))
        assertFalse(CamapsBolusReader.isDeliveryClick("", confirmScreen("Bolus: 3.6 U")))
    }

    @Test fun `parses CamAPS FX bolus notifications and deduplicates with accessibility`() {
        val parsed = CamapsBolusReader.parseNotification(listOf("CamAPS FX", "Delivering bolus 4.2 U", "Carbs: 50 g"), 20_000L)
        assertEquals(ObservedBolus(carbsGrams = 50.0, bolusUnits = 4.2, timeMillis = 20_000L), parsed)

        assertNull(CamapsBolusReader.parseNotification(listOf("CamAPS FX", "Auto mode", "On", "6.4", "mmol/L"), 20_000L))

        val tracker = CamapsBolusTracker()
        assertNull(tracker.onScreen(camapsCalculator("50", "4.2"), 18_000L))
        val fromNotif = tracker.onNotification(ObservedBolus(carbsGrams = null, bolusUnits = 4.2, timeMillis = 20_000L))
        assertEquals(ObservedBolus(carbsGrams = 50.0, bolusUnits = 4.2, timeMillis = 20_000L), fromNotif)
        assertNull(tracker.onNotification(ObservedBolus(carbsGrams = null, bolusUnits = 4.2, timeMillis = 25_000L)))
    }

    @Test fun `explicit zero or cleared carbs overwrite previous draft instead of inheriting stale carbs`() {
        val tracker = CamapsBolusTracker()
        assertNull(tracker.onScreen(camapsCalculator("45", "3.6"), 10_000L))
        // User removes carbs (sets 0) for a correction-only bolus.
        assertNull(tracker.onScreen(camapsCalculator("0", "1.5"), 12_000L))
        val delivered = tracker.onClick("Deliver", confirmScreen("Bolus: 1.5 U"), 15_000L)
        assertEquals(ObservedBolus(carbsGrams = null, bolusUnits = 1.5, timeMillis = 15_000L), delivered)

        // Clearing carbs to "---" on a new bolus also overrides earlier carbs.
        val tracker2 = CamapsBolusTracker()
        assertNull(tracker2.onScreen(camapsCalculator("30", "2.4"), 10_000L))
        assertNull(tracker2.onScreen(camapsCalculator("---", "1.2"), 12_000L))
        val delivered2 = tracker2.onClick("Deliver", confirmScreen("Bolus: 1.2 U"), 15_000L)
        assertEquals(ObservedBolus(carbsGrams = null, bolusUnits = 1.2, timeMillis = 15_000L), delivered2)

        // Setting both carbs and units to 0 clears any prior non-zero draft.
        val tracker3 = CamapsBolusTracker()
        assertNull(tracker3.onScreen(camapsCalculator("45", "3.6"), 10_000L))
        assertNull(tracker3.onScreen(camapsCalculator("0", "0.0"), 12_000L))
        assertNull(tracker3.onClick("Deliver", screen(label("Bolus"), button("Deliver")), 15_000L))

        // Clearing Total Units to "---" preserves carbs without inheriting stale units.
        val tracker4 = CamapsBolusTracker()
        assertNull(tracker4.onScreen(camapsCalculator("45", "3.6"), 10_000L))
        assertNull(tracker4.onScreen(camapsCalculator("45", "---"), 12_000L))
        val carbsOnly = tracker4.onClick("Deliver", screen(label("Bolus"), button("Deliver")), 15_000L)
        assertEquals(ObservedBolus(carbsGrams = 45.0, bolusUnits = null, timeMillis = 15_000L), carbsOnly)
    }

    @Test fun `deduplicates delivery episode past 60s until user leaves delivering screen`() {
        val tracker = CamapsBolusTracker()
        val t0 = 10_000L
        assertNull(tracker.onScreen(camapsCalculator("45", "3.6"), t0))
        val delivered = tracker.onClick("Deliver", confirmScreen("Bolus: 3.6 U"), t0 + 5_000)
        assertEquals(ObservedBolus(carbsGrams = 45.0, bolusUnits = 3.6, timeMillis = t0 + 5_000), delivered)

        val progress = screen(label("Delivering bolus"), label("Delivering 1.2 / 3.6 U"))
        val finished = screen(label("Bolus delivered"), label("Bolus: 3.6 U"), button("OK"))
        // Transition to delivering screen and stay on it past the 60s window.
        assertNull(tracker.onScreen(progress, t0 + 10_000))
        assertNull(tracker.onScreen(progress, t0 + 90_000))
        assertNull(tracker.onScreen(finished, t0 + 150_000))
        // Tapping OK to dismiss "Bolus delivered" must not emit a duplicate bolus.
        assertNull(tracker.onClick("OK", finished, t0 + 155_000))
        // Empty transient window must not reset the active delivery episode.
        assertNull(tracker.onScreen(screen(), t0 + 156_000))
        assertNull(tracker.onScreen(finished, t0 + 160_000))
        // Accompanying notification right after delivering screen activity is also suppressed.
        assertNull(tracker.onNotification(ObservedBolus(carbsGrams = null, bolusUnits = 3.6, timeMillis = t0 + 165_000)))

        // Returning to CamAPS FX Home ends the delivery episode, allowing a new bolus to record.
        val home = screen(label("CamAPS FX"), label("Auto mode"), label("On"), label("6.4"), label("mmol/L"))
        assertNull(tracker.onScreen(home, t0 + 170_000))
        assertNull(tracker.onScreen(camapsCalculator("20", "1.6"), t0 + 180_000))
        val next = tracker.onScreen(screen(label("Delivering bolus"), label("Delivering 0.4 / 1.6 U")), t0 + 185_000)
        assertEquals(ObservedBolus(carbsGrams = 20.0, bolusUnits = 1.6, timeMillis = t0 + 185_000), next)
        // Staying on the second delivering screen past 60s also does not re-emit.
        assertNull(tracker.onScreen(screen(label("Bolus delivered"), label("Bolus: 1.6 U")), t0 + 300_000))
    }

    @Test fun `ObservedBolus rejects empty amounts`() {
        assertThrows(IllegalArgumentException::class.java) {
            ObservedBolus(carbsGrams = null, bolusUnits = null, timeMillis = 0L)
        }
    }
}
