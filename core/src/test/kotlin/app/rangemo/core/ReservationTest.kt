package app.rangemo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReservationTest {
    @Test fun `knows the reservation apps by package`() {
        assertEquals(ReservationApp.OPENTABLE, ReservationApp.of("com.opentable"))
        assertEquals(ReservationApp.RESY, ReservationApp.of("com.resy.android"))
        assertEquals(ReservationApp.THEFORK, ReservationApp.of("com.lafourchette.lafourchette"))
        assertNull(ReservationApp.of("com.deliveroo.orderapp"))
    }

    @Test fun `prompts when the table is ready or the booking is now or within 15 minutes`() {
        listOf(
            listOf("Your table is ready", "Head to the host stand"),
            listOf("Dishoom", "Your reservation is in 15 minutes"),
            listOf("Barrafina", "Your booking starts in 10 min"),
            listOf("You've checked in at Hawksmoor"),
            listOf("Your reservation starts now"),
            listOf("Your table at Ottolenghi is in a few minutes"),
        ).forEach { assertTrue(it.toString(), ReservationPrompt.soon(it)) }
    }

    @Test fun `not ahead of time, nor about a cancelled, changed or past meal`() {
        listOf(
            listOf("Reminder", "Your reservation is tomorrow at 19:30"),
            listOf("Your reservation is in 2 hours"),
            listOf("Your reservation is in 30 minutes"),
            listOf("Your reservation was cancelled"),
            listOf("Your reservation has been changed", "It's now in 10 minutes"),
            listOf("How was Dishoom?", "Rate your meal"),
            listOf("Thanks for dining with us"),
            listOf("Dishoom", "Your reservation is now confirmed for Friday at 19:30"),
            listOf("You're booked!", "Table for 2 at Barrafina, Saturday 20:00"),
            listOf("Your reservation is now 2 people"),
        ).forEach { assertFalse(it.toString(), ReservationPrompt.soon(it)) }
    }
}
