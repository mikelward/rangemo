package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertSoundConfigTest {
    @Test fun `defaults enable sounds and loop all tiers with 3-hour gate for primary High`() {
        val config = AlertSoundConfig()
        assertTrue(config.soundsEnabled)
        assertTrue(config.shouldLoop(AlertSoundTier.URGENT_LOW))
        assertTrue(config.shouldLoop(AlertSoundTier.LOW))
        assertTrue(config.shouldLoop(AlertSoundTier.VERY_HIGH))
        assertTrue(config.shouldLoop(AlertSoundTier.HIGH))
        assertFalse(config.shouldLoop(AlertSoundTier.HIGH, highMinutes = 60L))
        assertTrue(config.shouldLoop(AlertSoundTier.HIGH, highMinutes = 180L))
        assertEquals("On · all looping", config.summary())
    }

    @Test fun `disabling sounds stops every tier from looping`() {
        val config = AlertSoundConfig(soundsEnabled = false)
        AlertSoundTier.entries.forEach { tier ->
            assertFalse(config.shouldLoop(tier))
        }
        assertFalse(config.shouldLoop(AlertSoundTier.HIGH, highMinutes = 240L))
        assertEquals("Off", config.summary())
    }

    @Test fun `custom looping tiers control looping and summary`() {
        val lowsOnly = AlertSoundConfig(
            soundsEnabled = true,
            loopingTiers = setOf(AlertSoundTier.URGENT_LOW, AlertSoundTier.LOW),
        )
        assertTrue(lowsOnly.shouldLoop(AlertSoundTier.URGENT_LOW))
        assertTrue(lowsOnly.shouldLoop(AlertSoundTier.LOW))
        assertFalse(lowsOnly.shouldLoop(AlertSoundTier.VERY_HIGH))
        assertFalse(lowsOnly.shouldLoop(AlertSoundTier.HIGH))
        assertFalse(lowsOnly.shouldLoop(AlertSoundTier.HIGH, highMinutes = 240L))
        assertEquals("On · loop Urgent low, Low", lowsOnly.summary())

        val none = AlertSoundConfig(soundsEnabled = true, loopingTiers = emptySet())
        assertEquals("On · none looping", none.summary())
        assertEquals("", none.encodeLooping())
        assertEquals(emptySet<AlertSoundTier>(), AlertSoundConfig.decodeLooping(""))
    }

    @Test fun `encode and decode round-trip and handle null or unknown tokens`() {
        val subset = setOf(AlertSoundTier.URGENT_LOW, AlertSoundTier.VERY_HIGH)
        val encoded = AlertSoundConfig(loopingTiers = subset).encodeLooping()
        assertEquals(subset, AlertSoundConfig.decodeLooping(encoded))
        assertEquals(AlertSoundConfig.DEFAULT_LOOPING, AlertSoundConfig.decodeLooping(null))
        assertEquals(setOf(AlertSoundTier.LOW), AlertSoundConfig.decodeLooping("LOW,UNKNOWN"))
    }
}
