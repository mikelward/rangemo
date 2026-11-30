package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CamapsModeTest {
    private val min = 60_000L
    private val now = 1_700_000_000_000L

    private fun screen(vararg children: ScreenNode) = ScreenNode(className = "FrameLayout", children = children.toList())
    private fun label(text: String) = ScreenNode(text = text)
    private fun button(text: String) = ScreenNode(text = text, clickable = true)

    @Test fun `ActiveCamapsMode formats remaining minutes, expires at endsAt, and deduplicates 1s ticks`() {
        val boost = ActiveCamapsMode(CamapsMode.BOOST, now + (83 * min) + 45_000L)
        assertTrue(boost.isActive(now))
        assertEquals(84L, boost.remainingMinutes(now))
        assertEquals("Boost (1 h 24 min left)", boost.statusText(now))
        assertEquals("Boost · 1 h 24 min left", boost.chipText(now))

        val exactHour = ActiveCamapsMode(CamapsMode.EASE_OFF, now + 60 * min)
        assertEquals("Ease-off (1 h left)", exactHour.statusText(now))
        assertEquals("Ease-off · 1 h left", exactHour.chipText(now))

        // Final second rounds up to 1 min left; at or past endsAt returns null.
        val lastSecond = ActiveCamapsMode(CamapsMode.BOOST, now + 1_000L)
        assertEquals(1L, lastSecond.remainingMinutes(now))
        assertEquals("Boost (1 min left)", lastSecond.statusText(now))
        assertFalse(lastSecond.isActive(now + 1_000L))
        assertNull(lastSecond.remainingMinutes(now + 1_000L))
        assertNull(lastSecond.statusText(now + 1_000L))
        assertNull(lastSecond.chipText(now + 1_000L))

        // 1-second timer jitter counts as the same mode; >= 60s shift or mode switch does not.
        assertTrue(boost.sameAs(boost.copy(endsAtMillis = boost.endsAtMillis - 2_000L)))
        assertFalse(boost.sameAs(boost.copy(endsAtMillis = boost.endsAtMillis + 60_000L)))
        assertFalse(boost.sameAs(boost.copy(mode = CamapsMode.EASE_OFF)))
        assertFalse(boost.sameAs(null))
    }

    @Test fun `observe reads active Boost and Ease-off from CamAPS FX v1_4 home screen`() {
        val realBoostHome = screen(
            ScreenNode(className = "ImageButton", description = "Open options", clickable = true),
            label("CamAPS FX"),
            ScreenNode(
                className = "DrawerLayout",
                children = listOf(
                    ScreenNode(
                        children = listOf(
                            ScreenNode(
                                className = "HorizontalScrollView",
                                children = listOf(
                                    ScreenNode(className = "LinearLayout", description = "Home"),
                                    ScreenNode(className = "LinearLayout", description = "Bolus calculator", clickable = true),
                                    ScreenNode(className = "LinearLayout", description = "Calibration", clickable = true),
                                ),
                            ),
                            ScreenNode(
                                className = "FrameLayout",
                                children = listOf(
                                    label("22.1"),
                                    label("mmol/L"),
                                    label("Boost"),
                                    label("01:23:45"),
                                    ScreenNode(className = "ImageButton", description = "Cancel", clickable = true),
                                    ScreenNode(className = "android.widget.Switch", clickable = true),
                                    label("Auto mode"),
                                    label("On"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + ((1 * 3600 + 23 * 60 + 45) * 1_000L))),
            CamapsModeReader.observe(realBoostHome, now),
        )

        val easeOffHome = screen(
            label("5.8"),
            label("mmol/L"),
            label("Ease-off"),
            label("00:45:00"),
            ScreenNode(className = "ImageButton", description = "Cancel", clickable = true),
            label("Auto mode"),
            label("On"),
        )
        assertEquals(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, now + 45 * min)),
            CamapsModeReader.observe(easeOffHome, now),
        )

        // Non-adjacent countdown in the same container still matches if unique.
        val spaced = screen(label("Ease off"), label("Active"), label("0:15:30"), label("Auto mode"))
        assertEquals(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, now + (15 * 60 + 30) * 1_000L)),
            CamapsModeReader.observe(spaced, now),
        )
    }

    @Test fun `observe detects inactive home screen and returns Unknown on dialogs, forms, or non-home screens`() {
        val inactiveHome = screen(label("CamAPS FX"), button("Boost"), button("Ease-off"), label("Auto mode"), label("On"))
        assertEquals(ModeObservation.Inactive, CamapsModeReader.observe(inactiveHome, now))

        // Boost confirmation dialog (no Auto mode, and has Cancel) -> Unknown.
        val dialog = screen(label("Boost for 2 hours?"), button("Cancel"), button("Boost"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(dialog, now))

        // Even if Auto mode appeared on a dialog with Cancel and no countdown -> Unknown.
        val dialogWithAutoMode = screen(label("Auto mode"), button("Cancel"), button("Boost"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(dialogWithAutoMode, now))

        // Form with editable field -> Unknown.
        val form = screen(label("Auto mode"), label("Boost"), label("01:00:00"), ScreenNode(editable = true))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(form, now))

        // Bolus screen (no Auto mode) -> Unknown.
        val bolus = screen(label("Carbs"), label("01:00:00"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(bolus, now))

        // Wall-clock time (HH:MM) is never mistaken for a countdown.
        val clockTime = screen(label("Auto mode"), label("Boost"), label("14:04"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(clockTime, now))

        // Zero countdown or >24h invalid countdown -> Unknown.
        val zero = screen(label("Auto mode"), label("Boost"), label("00:00:00"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(zero, now))
        assertEquals(24 * 3600 * 1_000L, CamapsModeReader.parseCountdownMillis("24:00:00"))
        assertNull(CamapsModeReader.parseCountdownMillis("24:00:01"))
        assertNull(CamapsModeReader.parseCountdownMillis("25:00:00"))
        assertNull(CamapsModeReader.parseCountdownMillis("01:60:00"))
        assertEquals("Boost until 15:30", ActiveCamapsMode(CamapsMode.BOOST, now + min).untilText("15:30"))

        // Ambiguous screen showing both modes with timers -> Unknown.
        val ambiguous = screen(label("Auto mode"), label("Boost"), label("01:00:00"), label("Ease-off"), label("00:30:00"))
        assertEquals(ModeObservation.Unknown, CamapsModeReader.observe(ambiguous, now))
    }

    @Test fun `isNewOrExtendedBoost detects fresh or extended Boost and ignores jitter, Ease-off, and expired modes`() {
        val boost = ActiveCamapsMode(CamapsMode.BOOST, now + 60 * min)
        assertTrue(boost.isNewOrExtendedBoost(previous = null, now = now))
        assertTrue(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.BOOST, now), now = now))
        assertTrue(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.EASE_OFF, now + 30 * min), now = now))

        // Same Boost with sub-minute jitter or shortened end time does not count as new or extended.
        assertFalse(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.BOOST, now + 60 * min - 59_000L), now = now))
        assertFalse(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.BOOST, now + 60 * min + 2_000L), now = now))
        assertFalse(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.BOOST, now + 90 * min), now = now))

        // Extended by at least 60 seconds counts as extended Boost.
        assertTrue(boost.isNewOrExtendedBoost(previous = ActiveCamapsMode(CamapsMode.BOOST, now + 59 * min), now = now))

        // Ease-off or already-expired Boost never counts.
        assertFalse(ActiveCamapsMode(CamapsMode.EASE_OFF, now + 60 * min).isNewOrExtendedBoost(previous = null, now = now))
        assertFalse(ActiveCamapsMode(CamapsMode.BOOST, now).isNewOrExtendedBoost(previous = null, now = now))
    }
}
