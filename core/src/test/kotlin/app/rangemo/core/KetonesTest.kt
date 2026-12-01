package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KetonesTest {
    @Test fun `parse accepts valid decimals with dot or comma and rejects invalid input`() {
        assertEquals(0.0, Ketones.parse("0")!!, 1e-9)
        assertEquals(0.6, Ketones.parse("0.6")!!, 1e-9)
        assertEquals(1.5, Ketones.parse(" 1,5 ")!!, 1e-9)
        assertEquals(2.3, Ketones.parse("2.34")!!, 1e-9)
        assertEquals(8.0, Ketones.parse("8.0")!!, 1e-9)
        assertNull(Ketones.parse(""))
        assertNull(Ketones.parse("   "))
        assertNull(Ketones.parse("abc"))
        assertNull(Ketones.parse("-0.1"))
        assertNull(Ketones.parse("8.1"))
        assertNull(Ketones.parse("NaN"))
        assertNull(Ketones.parse("Infinity"))
    }

    @Test fun `level classifies Normal, Caution, and Urgent against default and custom thresholds`() {
        val defaults = KetoneConfig()
        assertEquals(KetoneLevel.NORMAL, Ketones.level(0.0, defaults))
        assertEquals(KetoneLevel.NORMAL, Ketones.level(0.5, defaults))
        assertEquals(KetoneLevel.CAUTION, Ketones.level(0.6, defaults))
        assertEquals(KetoneLevel.CAUTION, Ketones.level(1.4, defaults))
        assertEquals(KetoneLevel.URGENT, Ketones.level(1.5, defaults))
        assertEquals(KetoneLevel.URGENT, Ketones.level(3.2, defaults))

        val custom = KetoneConfig(cautionMmol = 0.8, urgentMmol = 2.0)
        assertEquals(KetoneLevel.NORMAL, Ketones.level(0.7, custom))
        assertEquals(KetoneLevel.CAUTION, Ketones.level(0.8, custom))
        assertEquals(KetoneLevel.CAUTION, Ketones.level(1.9, custom))
        assertEquals(KetoneLevel.URGENT, Ketones.level(2.0, custom))
    }

    @Test fun `KetoneConfig normalizes bounds, gap, stepping, and summary`() {
        val clampedLow = KetoneConfig(cautionMmol = 0.1, urgentMmol = 0.2).normalized()
        assertEquals(KetoneConfig.MIN_CAUTION_MMOL, clampedLow.cautionMmol, 1e-9)
        assertEquals(KetoneConfig.MIN_URGENT_MMOL, clampedLow.urgentMmol, 1e-9)
        assertFalse(clampedLow.canDecreaseCaution())
        assertFalse(clampedLow.canDecreaseUrgent())
        assertTrue(clampedLow.canIncreaseUrgent())

        val clampedHigh = KetoneConfig(cautionMmol = 2.0, urgentMmol = 5.0).normalized()
        assertEquals(KetoneConfig.MAX_CAUTION_MMOL, clampedHigh.cautionMmol, 1e-9)
        assertEquals(KetoneConfig.MAX_URGENT_MMOL, clampedHigh.urgentMmol, 1e-9)
        assertFalse(clampedHigh.canIncreaseCaution())
        assertFalse(clampedHigh.canIncreaseUrgent())
        assertTrue(clampedHigh.canDecreaseCaution())

        val stepped = KetoneConfig().stepCaution(1).stepUrgent(-1)
        assertEquals(0.7, stepped.cautionMmol, 1e-9)
        assertEquals(1.4, stepped.urgentMmol, 1e-9)
        assertEquals("Caution ≥ 0.7 mmol/L · Urgent ≥ 1.4 mmol/L", stepped.summary())
    }

    @Test fun `guidance mentions thresholds for each level`() {
        val cfg = KetoneConfig(0.6, 1.5)
        assertTrue(Ketones.guidance(KetoneLevel.NORMAL, cfg).contains("0.6 mmol/L"))
        assertTrue(Ketones.guidance(KetoneLevel.CAUTION, cfg).contains("0.6 mmol/L"))
        assertTrue(Ketones.guidance(KetoneLevel.URGENT, cfg).contains("1.5 mmol/L"))
    }
}
