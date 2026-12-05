package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextScaleTest {
    @Test fun `a pinch snaps to the nearest step and stays within them`() {
        assertEquals(1f, TextScale.snap(1.05f))
        assertEquals(1.15f, TextScale.snap(1.1f))
        assertEquals(2f, TextScale.snap(9f))
        assertEquals(0.85f, TextScale.snap(0.1f))
        assertEquals(2f, TextScale.clamp(3f))
        assertEquals(0.85f, TextScale.clamp(0.5f))
        assertEquals(1.2f, TextScale.clamp(1.2f))
    }

    @Test fun `it multiplies Android's font size up to twice, or Android's own if larger`() {
        assertEquals(1.5f, TextScale.combined(1f, 1.5f))
        assertEquals(2f, TextScale.combined(1.5f, 2f))
        assertEquals(1.7f, TextScale.combined(2f, 0.85f), 1e-6f)
        assertEquals(2.5f, TextScale.combined(2.5f, 1.3f))
    }

    @Test fun `labels are percentages`() {
        assertEquals("100%", TextScale.label(1f))
        assertEquals("115%", TextScale.label(1.15f))
        assertEquals("85%", TextScale.label(0.85f))
    }
}
