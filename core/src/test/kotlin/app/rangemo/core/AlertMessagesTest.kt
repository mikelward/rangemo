package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertMessagesTest {
    @Test fun `defaults match standard prompts and summarize as Default`() {
        val defaults = AlertMessages()
        assertTrue(defaults.isDefault)
        assertEquals("Default", defaults.summary())
        assertEquals("Check your site.", defaults.highPrompt(1, veryHigh = false))
        assertEquals("Check your site and ketones.", defaults.highPrompt(1, veryHigh = true))
        assertEquals("Check your tubing, insulin and ketones.", defaults.highPrompt(2, veryHigh = false))
        assertEquals("Check your tubing, insulin and ketones.", defaults.highPrompt(2, veryHigh = true))
        assertEquals("Tap Treated once you've had carbs.", defaults.lowPrompt())
        assertEquals("Treat it now.", defaults.urgentLowPrompt())
    }

    @Test fun `normalized trims blanks collapses newlines and caps length`() {
        val longText = "a".repeat(AlertMessages.MAX_LENGTH + 25)
        val normalized = AlertMessages(
            firstHigh = "  Check cannula\nnow  ",
            secondHigh = "   \r\n  ",
            veryHigh = longText,
            low = "Eat 15g\r\nglucose",
            urgentLow = "",
        ).normalized()

        assertFalse(normalized.isDefault)
        assertEquals("Check cannula now", normalized.firstHigh)
        assertNull(normalized.secondHigh)
        assertEquals(AlertMessages.MAX_LENGTH, normalized.veryHigh!!.length)
        assertEquals("Eat 15g glucose", normalized.low)
        assertNull(normalized.urgentLow)
        assertEquals("3 custom", normalized.summary())
    }

    @Test fun `custom prompts override matching tiers while leaving others at default`() {
        val custom = AlertMessages(
            firstHigh = "Check cannula.",
            secondHigh = "Replace tubing and vial.",
            veryHigh = "Check ketones right away!",
            low = "Take 4 glucose tabs.",
            urgentLow = "Juice box immediately!",
        )
        assertEquals("Check cannula.", HighAlert.checkHint(1, veryHigh = false, messages = custom))
        assertEquals("Check ketones right away!", HighAlert.checkHint(1, veryHigh = true, messages = custom))
        assertEquals("Replace tubing and vial.", HighAlert.checkHint(2, veryHigh = false, messages = custom))
        assertEquals("Replace tubing and vial.", HighAlert.checkHint(2, veryHigh = true, messages = custom))
        assertEquals("Take 4 glucose tabs.", custom.lowPrompt())
        assertEquals("Juice box immediately!", custom.urgentLowPrompt())
        assertEquals("5 custom", custom.summary())

        val single = AlertMessages(firstHigh = "Check site first")
        assertEquals("1 custom", single.summary())
        assertEquals("Check site first", single.highPrompt(1, veryHigh = false))
        assertEquals("Check your site and ketones.", single.highPrompt(1, veryHigh = true))
    }

    @Test fun `joinSentences adds period only when first sentence lacks terminal punctuation`() {
        assertEquals("Check ketones. Swipe to snooze 5 min.", AlertMessages.joinSentences("Check ketones", "Swipe to snooze 5 min."))
        assertEquals("Check ketones. Swipe to snooze 5 min.", AlertMessages.joinSentences("Check ketones.", "Swipe to snooze 5 min."))
        assertEquals("Check ketones! Swipe to snooze 5 min.", AlertMessages.joinSentences("Check ketones!", "Swipe to snooze 5 min."))
        assertEquals("Site kinked? Swipe to snooze 5 min.", AlertMessages.joinSentences("Site kinked?", "Swipe to snooze 5 min."))
    }
}
