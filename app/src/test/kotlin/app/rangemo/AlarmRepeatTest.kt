package app.rangemo

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AlarmRepeatTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Before fun setUp() = app.allowNotifications()

    private fun repeats(id: Int) = alarms.scheduledAlarms.filter {
        val intent = shadowOf(it.operation).savedIntent
        intent.component?.className == AlarmRepeatReceiver::class.java.name && intent.getIntExtra(AlarmRepeat.EXTRA_ID, -1) == id
    }

    @Test fun `an unanswered urgent low sounds again until it's answered`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        val first = repeats(StatusNotifier.ID_URGENT).single()
        assertTrue(first.triggerAtTime - now in AlarmRepeat.INTERVAL_MILLIS - 1_000..AlarmRepeat.INTERVAL_MILLIS + 5_000)

        // Another app's sound cut it off; the repeat posts it again, sounding, and re-arms.
        val expires = shadowOf(first.operation).savedIntent.getLongExtra(AlarmRepeat.EXTRA_EXPIRES, 0)
        assertTrue(expires - now in 14 * MINUTE..15 * MINUTE + 5_000)
        assertTrue(AlarmRepeat.repeat(app, StatusNotifier.ID_URGENT, expires, now + AlarmRepeat.INTERVAL_MILLIS))
        val again = app.posted(StatusNotifier.ID_URGENT)!!
        assertTrue(again.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(0, again.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        assertEquals("Urgent low: 2.8 mmol/L", again.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(1, repeats(StatusNotifier.ID_URGENT).size)

        // Treated, Ease-off, OK or a swipe removes it: the repeats stop.
        manager.cancel(StatusNotifier.ID_URGENT)
        assertFalse(AlarmRepeat.repeat(app, StatusNotifier.ID_URGENT, expires, now + 2 * AlarmRepeat.INTERVAL_MILLIS))
    }

    @Test fun `with exact alarms allowed, a repeat is an alarm clock alarm Doze can't hold`() {
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        try {
            StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
            assertNotNull(repeats(StatusNotifier.ID_URGENT).single().alarmClockInfo)
        } finally {
            org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        }
    }

    @Test fun `a repeat never outlives the alarm's reading`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showLow(Reading(now, 3.6), null, GlucoseUnit.MMOL)
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        assertEquals(1, repeats(StatusNotifier.ID_LOW).size)
        val expires = shadowOf(repeats(StatusNotifier.ID_LOW).single().operation).savedIntent.getLongExtra(AlarmRepeat.EXTRA_EXPIRES, 0)
        assertFalse(AlarmRepeat.repeat(app, StatusNotifier.ID_LOW, expires, now + 16 * MINUTE))
    }

    @Test fun `the receiver repeats the alarm it names`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        AlarmRepeatReceiver().onReceive(app, shadowOf(repeats(StatusNotifier.ID_URGENT).single().operation).savedIntent)
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))
        AlarmRepeatReceiver().onReceive(app, android.content.Intent())
    }

    @Test fun `alerts that play once don't repeat`() {
        StatusNotifier(app).showMealReminder()
        assertTrue(alarms.scheduledAlarms.none { shadowOf(it.operation).savedIntent.component?.className == AlarmRepeatReceiver::class.java.name })
    }
}
