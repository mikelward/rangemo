package app.rangemo

import app.rangemo.core.EventType
import android.app.AlarmManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.CamapsParser
import app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowerEscalationPolicy
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.HighAlertConfig
import app.rangemo.core.Reading
import app.rangemo.core.Trend
import app.rangemo.core.TrendArrow
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
class SwipeSnoozeTest {
    private val app = ApplicationProvider.getApplicationContext<RangemoApp>()
    private var now = 0L
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Before fun setUp() {
        File(app.filesDir, "readings.csv").delete()
        File(app.filesDir, "events.csv").delete()
        app.allowNotifications()
        now = System.currentTimeMillis()
        UrgentLowAck.clear(app)
        LowAck.clear(app)
        VeryHighAck.clear(app)
        HighAck.clear(app)
        SwipeSnooze.cancelAll(app)
        app.repository.setSwipeSnoozeMinutes(DEFAULT_SWIPE_SNOOZE_MINUTES)
    }

    @After fun tearDown() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        AlarmSound.playing = false
    }

    private val repo by lazy { GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now }) }

    private fun post(value: String, after: Long = 0L) {
        now += after
        val dump = NotificationDump.of(app, camapsPost(app, value, now))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
    }

    private fun swipeAlarms(id: Int) = alarms.scheduledAlarms.filter {
        val intent = shadowOf(it.operation).savedIntent
        intent.component?.className == SwipeSnoozeReceiver::class.java.name &&
            intent.getIntExtra(SwipeSnooze.EXTRA_ID, -1) == id
    }

    private fun repeatAlarms(id: Int) = alarms.scheduledAlarms.filter {
        val intent = shadowOf(it.operation).savedIntent
        intent.component?.className == AlarmRepeatReceiver::class.java.name &&
            intent.getIntExtra(AlarmRepeat.EXTRA_ID, -1) == id
    }

    @Test fun `3-min swipe snooze suppresses Stuck high and re-alerts at 3 min before next CGM reading`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        repo.setSwipeSnoozeMinutes(3)
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 10.0, stuckHighMinutes = 60, veryHighMmol = 15.0))
        post("12.2", 0)
        for (i in 1..6) post("12.2", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        // Below 3 hours, Stuck high chimes once without arming looping repeats.
        assertTrue(repeatAlarms(StatusNotifier.ID_HIGH).isEmpty())

        // Swiping cancels the notification and schedules a 3-min wake-up.
        now += 15_000L
        repo.onAlertSwiped(StatusNotifier.ID_HIGH)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        val scheduled = swipeAlarms(StatusNotifier.ID_HIGH).single()
        assertNotNull(scheduled.alarmClockInfo)
        assertEquals(now + 3 * MINUTE, scheduled.triggerAtTime)

        // Still suppressed at +2 min even if a reading arrives.
        post("12.3", 2 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_HIGH))

        // At +3 min (even without a new CGM reading), the swipe snooze expires and re-alerts.
        now += MINUTE
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_HIGH)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        assertNull(HighAck.snoozedAt(app))
        assertEquals(1, HighAck.episodeStep(app))

        // Once high persists to 3 hours, Stuck high loops and arms repeats.
        for (i in 1..12) post("12.3", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        assertEquals(1, repeatAlarms(StatusNotifier.ID_HIGH).size)

        // Redrawing below 3 hours (e.g. after raising threshold) cancels pending repeats and stops looping sound.
        StatusNotifier(app, clock = { now }).showHigh(
            Reading(now, 12.3),
            Trend(0.0, TrendArrow.FLAT),
            GlucoseUnit.MMOL,
            10.0,
            highMinutes = 60L,
            quiet = true,
        )
        assertTrue(repeatAlarms(StatusNotifier.ID_HIGH).isEmpty())
        assertEquals(AlarmSoundService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)

        // Re-post at 3 hours so swiping stops repeats and looping sound too.
        StatusNotifier(app, clock = { now }).showHigh(
            Reading(now, 12.3),
            Trend(0.0, TrendArrow.FLAT),
            GlucoseUnit.MMOL,
            10.0,
            highMinutes = 180L,
            quiet = false,
        )
        assertEquals(1, repeatAlarms(StatusNotifier.ID_HIGH).size)
        now += 15_000L
        repo.onAlertSwiped(StatusNotifier.ID_HIGH)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertTrue(repeatAlarms(StatusNotifier.ID_HIGH).isEmpty())
        assertEquals(AlarmSoundService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
    }

    @Test fun `3-min swipe snooze works across Urgent low, Low, and Very high`() {
        repo.setSwipeSnoozeMinutes(3)

        // Urgent low
        post("2.7", 0)
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))
        repo.onAlertSwiped(StatusNotifier.ID_URGENT)
        assertNull(app.posted(StatusNotifier.ID_URGENT))
        assertEquals(1, swipeAlarms(StatusNotifier.ID_URGENT).size)
        now += 3 * MINUTE - 2_000L // within early-alarm slack
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_URGENT)
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))
        assertNull(UrgentLowAck.snoozedAt(app))
        // History says it sounded again, so every alarm heard has a row.
        assertEquals(GlucoseRepository.AGAIN, repo.state.value.events.last { it.type == EventType.URGENT_LOW }.detail)

        // Recover to clear Urgent low, then test Low
        post("5.5", 5 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_URGENT))
        post("3.5", 5 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        repo.onAlertSwiped(StatusNotifier.ID_LOW)
        assertNull(app.posted(StatusNotifier.ID_LOW))
        assertEquals(1, swipeAlarms(StatusNotifier.ID_LOW).size)
        now += 3 * MINUTE
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_LOW)
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        assertNull(LowAck.snoozedAt(app))
        assertEquals(GlucoseRepository.AGAIN, repo.state.value.events.last { it.type == EventType.LOW }.detail)

        // Recover, then test Very high
        post("6.0", 5 * MINUTE)
        post("15.8", 5 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        repo.onAlertSwiped(StatusNotifier.ID_VERY_HIGH)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertEquals(1, swipeAlarms(StatusNotifier.ID_VERY_HIGH).size)
        now += 3 * MINUTE
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_VERY_HIGH)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(VeryHighAck.snoozedAt(app))
        assertEquals(GlucoseRepository.AGAIN, repo.state.value.events.last { it.type == EventType.VERY_HIGH }.detail)
    }

    @Test fun `reading with timestamp slightly before wall-clock swipe does not break through snooze`() {
        repo.setSwipeSnoozeMinutes(3)
        post("15.4", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // User swipes 10s after the reading arrived.
        now += 10_000L
        repo.onAlertSwiped(StatusNotifier.ID_VERY_HIGH)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // An in-flight reading with postTime 2s before the swipe arrives: must stay snoozed.
        val earlierPost = now - 2_000L
        val dump = NotificationDump.of(app, camapsPost(app, "15.5", earlierPost))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `answering, resolving, extending duration, or stale reading cancels or defers swipe snooze`() {
        repo.setSwipeSnoozeMinutes(3)
        post("15.4", 0)
        repo.onAlertSwiped(StatusNotifier.ID_VERY_HIGH)
        assertEquals(1, swipeAlarms(StatusNotifier.ID_VERY_HIGH).size)

        // Extending swipe snooze to 5 min reschedules; firing at 3 min defers to 5 min.
        repo.setSwipeSnoozeMinutes(5)
        now += 3 * MINUTE
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_VERY_HIGH)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertEquals(1, swipeAlarms(StatusNotifier.ID_VERY_HIGH).size)

        // Boost cancels the pending swipe snooze completely.
        repo.onBoostTapped()
        assertTrue(swipeAlarms(StatusNotifier.ID_VERY_HIGH).isEmpty())

        // Stale reading never re-alerts when swipe snooze expires.
        VeryHighAck.clear(app)
        post("15.6", 5 * MINUTE)
        repo.onAlertSwiped(StatusNotifier.ID_VERY_HIGH)
        now += StatusNotifier.STALE_MILLIS + MINUTE
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_VERY_HIGH)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `swiping Alarm sounding forwards to the active alarm, test alert, or follower escalation`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val controller = Robolectric.buildService(AlarmSoundService::class.java, Intent(app, AlarmSoundService::class.java)).create()
        StatusNotifier(app).showTestAlert(TestAlert.HIGH)
        controller.startCommand(0, 1)
        val fg = shadowOf(controller.get()).lastForegroundNotification!!
        val deleteIntent = shadowOf(fg.deleteIntent).savedIntent
        assertEquals(AlarmSound.ACTION_DISMISSED, deleteIntent.action)
        assertNotNull(fg.contentIntent)

        // Swiping "Alarm sounding" stops an active test alert.
        AlarmSoundDismissReceiver().onReceive(app, deleteIntent)
        assertNull(app.posted(StatusNotifier.ID_HIGH_TEST))

        // Swiping a test alert directly also carries the stop deleteIntent.
        StatusNotifier(app).showTestAlert(TestAlert.LOW)
        val testNotif = app.posted(StatusNotifier.ID_LOW_TEST)!!
        assertEquals(UrgentLowAckReceiver.ACTION_TEST_OK, shadowOf(testNotif.deleteIntent).savedIntent.action)

        // Swiping "Alarm sounding" while a primary alarm is active forwards to onAlertSwiped.
        val appRepo = app.repository
        appRepo.setSwipeSnoozeMinutes(3)
        val dump = NotificationDump.of(app, camapsPost(app, "2.7", System.currentTimeMillis()))
        appRepo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))
        AlarmSoundDismissReceiver().onReceive(app, deleteIntent)
        assertNull(app.posted(StatusNotifier.ID_URGENT))
        assertNotNull(UrgentLowAck.snoozedAt(app))

        // Swiping "Alarm sounding" with no alarm showing (or unexpected action) is a safe no-op.
        AlarmSoundDismissReceiver().onReceive(app, Intent("unexpected"))
        AlarmSoundDismissReceiver().onReceive(app, deleteIntent)

        // Swiping "Alarm sounding" while a follower escalation is active dismisses it locally.
        val since = System.currentTimeMillis() - 10 * MINUTE
        val decision = FollowerEscalationPolicy.Decision.Escalate(EscalationTier.LOW, since, 10)
        val message = FollowerEscalationPolicy.Message("Low alert", "Alex is low")
        StatusNotifier(app).showFollowerEscalation(decision, message, "", System.currentTimeMillis())
        assertNotNull(app.posted(StatusNotifier.ID_FOLLOWER_LOW))
        AlarmSoundDismissReceiver().onReceive(app, deleteIntent)
        assertNull(app.posted(StatusNotifier.ID_FOLLOWER_LOW))
    }

    @Test fun `SwipeSnooze restore and receiver handle valid, expired, off, and missing-id cases`() {
        val t0 = System.currentTimeMillis()
        LowAck.snooze(app, t0)
        HighAck.snooze(app, t0 - 10 * MINUTE)
        SwipeSnooze.restore(app, 3, now = t0 + MINUTE)
        assertEquals(1, swipeAlarms(StatusNotifier.ID_LOW).size)
        assertTrue(swipeAlarms(StatusNotifier.ID_HIGH).isEmpty())

        SwipeSnooze.restore(app, 0, now = t0 + MINUTE)
        assertTrue(swipeAlarms(StatusNotifier.ID_LOW).isEmpty())

        // Receiver ignores missing ID and delegates valid IDs.
        SwipeSnoozeReceiver().onReceive(app, Intent())
        SwipeSnoozeReceiver().onReceive(app, Intent(app, SwipeSnoozeReceiver::class.java).putExtra(SwipeSnooze.EXTRA_ID, StatusNotifier.ID_LOW))
    }
}
