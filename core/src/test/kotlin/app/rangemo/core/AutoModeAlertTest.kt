package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoModeAlertTest {
    private val min = 60_000L
    private val now = 100 * min

    @Test fun `Off triggers immediately and Attempting triggers after 15 minutes`() {
        assertTrue(AutoModeAlert.isOn("On"))
        assertTrue(AutoModeAlert.isOff("off"))
        assertTrue(AutoModeAlert.isAttempting("Attempting"))

        assertEquals(AutoModeIssue.OFF, AutoModeAlert.issue("Off", null, now))
        assertNull(AutoModeAlert.issue("On", null, now))
        assertNull(AutoModeAlert.issue("Attempting", null, now))
        assertNull(AutoModeAlert.issue("Attempting", now - 10 * min, now))
        assertEquals(AutoModeIssue.ATTEMPTING, AutoModeAlert.issue("Attempting", now - 15 * min, now))
    }

    @Test fun `shouldAlert respects 30 minute repeat window`() {
        assertFalse(AutoModeAlert.shouldAlert(null, null, now))
        assertTrue(AutoModeAlert.shouldAlert(AutoModeIssue.OFF, null, now))
        assertFalse(AutoModeAlert.shouldAlert(AutoModeIssue.OFF, now - 10 * min, now))
        assertTrue(AutoModeAlert.shouldAlert(AutoModeIssue.OFF, now - 30 * min, now))
        assertTrue(AutoModeAlert.shouldAlert(AutoModeIssue.OFF, now + 5 * min, now))
    }
}
