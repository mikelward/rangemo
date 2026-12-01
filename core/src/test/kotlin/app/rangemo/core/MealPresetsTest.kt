package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MealPresetsTest {
    @Test fun `defaults are 20, 30, 40 g`() {
        val presets = MealPresets()
        assertEquals(listOf(20, 30, 40), presets.grams)
        assertEquals(listOf(20, 30, 40), TreatPolicy.MEAL_PRESETS_GRAMS)
        assertEquals("20 g · 30 g · 40 g", presets.summary())
        assertEquals("20,30,40", presets.encode())
    }

    @Test fun `normalized clamps, sorts ascending, and falls back on duplicates or wrong count`() {
        assertEquals(listOf(15, 25, 50), MealPresets(listOf(50, 15, 25)).normalized().grams)
        assertEquals(listOf(1, 30, 250), MealPresets(listOf(0, 30, 999)).normalized().grams)
        assertEquals(MealPresets.DEFAULT_GRAMS, MealPresets(listOf(20, 20, 40)).normalized().grams)
        assertEquals(MealPresets.DEFAULT_GRAMS, MealPresets(listOf(20, 30)).normalized().grams)
        assertEquals(MealPresets.DEFAULT_GRAMS, MealPresets(listOf(10, 20, 30, 40)).normalized().grams)
        assertEquals(MealPresets.DEFAULT_GRAMS, MealPresets(listOf(10, 20, 30, 30)).normalized().grams)
        assertEquals(MealPresets.DEFAULT_GRAMS, MealPresets(emptyList()).normalized().grams)
    }

    @Test fun `decode round-trips encoded presets and falls back on bad input`() {
        val custom = MealPresets(listOf(15, 35, 60))
        assertEquals(custom, MealPresets.decode(custom.encode()))
        assertEquals(custom, MealPresets.decode(" 60 , 15 , 35 "))
        assertEquals(MealPresets(), MealPresets.decode(null))
        assertEquals(MealPresets(), MealPresets.decode(""))
        assertEquals(MealPresets(), MealPresets.decode("20,30"))
        assertEquals(MealPresets(), MealPresets.decode("20,30,abc"))
        assertEquals(MealPresets(), MealPresets.decode("0,30,40"))
        assertEquals(MealPresets(), MealPresets.decode("20,30,300"))
        assertEquals(MealPresets(), MealPresets.decode("20,20,40"))
    }

    @Test fun `parse validates range, distinctness, count, and sorts ascending`() {
        assertEquals(
            MealPresets.ParseResult.Valid(MealPresets(listOf(15, 25, 45))),
            MealPresets.parse(listOf("45", "15", "25")),
        )
        assertTrue(MealPresets.parse(listOf("20", "30")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("", "30", "40")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("0", "30", "40")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("20", "30", "251")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("20", "12.5", "40")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("20", "1000", "40")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("+20", "30", "40")) is MealPresets.ParseResult.Invalid)
        assertTrue(MealPresets.parse(listOf("20", "abc", "40")) is MealPresets.ParseResult.Invalid)
        val duplicate = MealPresets.parse(listOf("20", "20", "40"))
        assertEquals(MealPresets.ParseResult.Invalid("Amounts must be different."), duplicate)
    }
}
