package app.rangemo.widget

import app.rangemo.core.GlucoseUnit
import app.rangemo.GlucoseState
import app.rangemo.MINUTE
import app.rangemo.R
import app.rangemo.Samples
import app.rangemo.core.RangeSide
import java.text.SimpleDateFormat
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetModelTest {
    private val fmt = SimpleDateFormat("HH:mm").apply { timeZone = TimeZone.getTimeZone("UTC") }

    @Test fun `nothing is shown until the disclaimer is accepted`() {
        assertEquals(WidgetModel.NeedsDisclaimer, WidgetModel.of(Samples.rising(), false, Samples.NOW, fmt))
    }

    @Test fun `waiting before the first reading`() {
        assertEquals(WidgetModel.Waiting, WidgetModel.of(GlucoseState(), true, Samples.NOW, fmt))
    }

    @Test fun `a reading with its arrow, time, rate and mode`() {
        val m = WidgetModel.of(Samples.rising(), true, Samples.NOW, fmt) as WidgetModel.Showing
        assertEquals("9.4", m.value)
        assertEquals(R.drawable.ic_trend_up, m.arrow)
        assertEquals("Rising", m.arrowLabel)
        assertEquals(RangeSide.IN_RANGE, m.side)
        assertFalse(m.stale)
        assertEquals(fmt.format(Samples.NOW), m.time)
        assertEquals("+0.12/min", m.rate)
        assertEquals("Auto mode on", m.autoMode)
    }

    @Test fun `mg per dL shows whole numbers`() {
        val state = Samples.rising().copy(unit = GlucoseUnit.MGDL)
        val m = WidgetModel.of(state, true, Samples.NOW, fmt) as WidgetModel.Showing
        assertEquals("169", m.value)
        assertEquals("+2.2/min", m.rate)
        assertEquals(GlucoseUnit.MGDL, m.unit)
    }

    @Test fun `old readings are stale, and a single one has no trend`() {
        val m = WidgetModel.of(Samples.single(), true, Samples.NOW + 11 * MINUTE, fmt) as WidgetModel.Showing
        assertTrue(m.stale)
        assertNull(m.rate)
        assertEquals("No trend yet", m.arrowLabel)
        assertEquals(R.drawable.ic_trend_unknown, m.arrow)
    }

    @Test fun `an old Auto mode report says when it was`() {
        val m = WidgetModel.of(Samples.rising(), true, Samples.NOW + 20 * MINUTE, fmt) as WidgetModel.Showing
        assertEquals("Auto mode on at ${fmt.format(Samples.NOW)}", m.autoMode)
    }

    @Test fun `falling fast keeps its sign`() {
        val m = WidgetModel.of(Samples.fallingFast(), true, Samples.NOW, fmt) as WidgetModel.Showing
        assertTrue(m.rate!!, m.rate!!.startsWith("−"))
    }

    @Test fun `active Boost or Ease-off shows end time and clears when expired`() {
        val endsAt = Samples.NOW + 45 * MINUTE
        val active = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, endsAt)
        val m = WidgetModel.of(Samples.rising().copy(activeMode = active), true, Samples.NOW, fmt) as WidgetModel.Showing
        assertEquals("Boost until ${fmt.format(endsAt)}", m.activeMode)

        val expired = WidgetModel.of(Samples.rising().copy(activeMode = active), true, endsAt, fmt) as WidgetModel.Showing
        assertNull(expired.activeMode)
    }
}
