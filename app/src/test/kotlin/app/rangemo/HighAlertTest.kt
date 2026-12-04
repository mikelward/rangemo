package app.rangemo

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioAttributes
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.AlertMessages
import app.rangemo.core.CamapsMode
import app.rangemo.core.CamapsParser
import app.rangemo.core.EventType
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.HighAlertConfig
import app.rangemo.core.ModeObservation
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class HighAlertTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var now = 0L

    @Before fun setUp() {
        File(app.filesDir, "readings.csv").delete()
        app.allowNotifications()
        now = System.currentTimeMillis()
    }

    private val repo by lazy { GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now }) }

    private fun post(value: String, after: Long) {
        now += after
        val dump = NotificationDump.of(app, camapsPost(app, value, now))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
    }

    @Test fun `Very high and Stuck high channels are alarms that bypass DND, replacing the old High channel`() {
        StatusNotifier(app)
        val manager = app.getSystemService(NotificationManager::class.java)

        val veryHigh = manager.getNotificationChannel(StatusNotifier.CHANNEL_VERY_HIGH)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, veryHigh.importance)
        assertEquals(AudioAttributes.USAGE_ALARM, veryHigh.audioAttributes.usage)
        assertTrue(veryHigh.canBypassDnd())
        assertEquals("android.resource://${app.packageName}/raw/alert_very_high", veryHigh.sound.toString())
        assertNull(manager.getNotificationChannel("very_high"))

        val high = manager.getNotificationChannel(StatusNotifier.CHANNEL_HIGH)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, high.importance)
        assertEquals(AudioAttributes.USAGE_ALARM, high.audioAttributes.usage)
        assertTrue(high.canBypassDnd())
        assertEquals("android.resource://${app.packageName}/raw/alert_high", high.sound.toString())
        assertNull(manager.getNotificationChannel("high"))
        assertNull(manager.getNotificationChannel("high_v2"))
    }

    @Test fun `veryHighSilenced reports when the Very high channel is below Default`() {
        StatusNotifier(app)
        assertFalse(StatusNotifier.veryHighSilenced(app))

        val manager = app.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(StatusNotifier.CHANNEL_VERY_HIGH)
        manager.createNotificationChannel(
            NotificationChannel(StatusNotifier.CHANNEL_VERY_HIGH, "Very high", NotificationManager.IMPORTANCE_LOW),
        )
        assertTrue(StatusNotifier.veryHighSilenced(app))
    }

    @Test fun `Very high loops until Boost or swipe, with 5 min swipe snooze and 60 min Boost snooze`() {
        post("15.4", 0)
        val n = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: 15.4 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(StatusNotifier.CHANNEL_VERY_HIGH, n.channelId)
        assertEquals(Notification.CATEGORY_ALARM, n.category)
        assertTrue(n.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(listOf("Treat", "Wait 1 h"), n.actions.map { it.title })

        // Swiping away snoozes only Very high for 5 min (not Stuck high, and not 60 min).
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.snoozedAt(app))
        assertNull(HighAck.snoozedAt(app))
        post("15.5", 4 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        post("15.6", 4 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // Boost snoozes both Very high and Stuck high for 60 min (even across jitter below 15.0).
        repo.onBoostTapped()
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))

        post("14.6", 10 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.get(app))

        post("15.5", 20 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // Fires again once 60 min have passed.
        post("15.5", 35 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `Very high hides while falling and clears snooze only on recovery to or below stuck high`() {
        post("16.5", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )

        // Falling fast from 16.5 -> 15.2 over 5 min hides Very high without clearing snooze.
        post("15.2", 5 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.snoozedAt(app))

        // Recovery to <= 10.0 clears the snooze.
        post("9.8", 5 * MINUTE)
        assertNull(VeryHighAck.snoozedAt(app))
        assertNull(HighAck.snoozedAt(app))
    }

    @Test fun `Very high above sensor bound fires and suppresses RISING_FAST`() {
        post(">22.2", 0)
        val n = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: >22.2 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertNull(app.posted(2))
    }

    @Test fun `Very high at-or-above sensor bound fires with the same symbol`() {
        post("≥22.3", 0)
        val n = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: ≥22.3 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertNull(app.posted(2))
    }

    @Test fun `Stuck high fires once after 60 min, updates quietly, repeats at 60 min, and swipe does not block Very high`() {
        // Start 70 min in the past so wall-clock swipe aligns with simulated time at +70 min.
        now = System.currentTimeMillis() - 70 * MINUTE
        // Stay continuously at 12.2 for 60 min (every 10 min keeps gap <= 15 min).
        post("12.2", 0)
        for (i in 1..5) {
            post("12.2", 10 * MINUTE)
            assertNull("should not alert at ${i * 10} min", app.posted(StatusNotifier.ID_HIGH))
        }
        // At 60 min -> fires once (not looping until 3 hours).
        post("12.3", 10 * MINUTE)
        val n = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals("High: 12.3 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Above 11.1 for 1 h."))
        assertEquals(StatusNotifier.CHANNEL_HIGH, n.channelId)
        assertEquals(Notification.CATEGORY_ALARM, n.category)
        assertEquals(0, n.flags and Notification.FLAG_INSISTENT)
        assertEquals(false, n.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))
        assertEquals(listOf("Treat", "Wait 1 h"), n.actions.map { it.title })

        // Intermediate reading 10 min later quietly updates the shown notification.
        post("12.5", 10 * MINUTE)
        val kept = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals("High: 12.5 mmol/L", kept.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(kept.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Above 11.1 for 1 h 10 min."))
        assertTrue(kept.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // Swiping quiets Stuck high without blocking Very high.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.snoozedAt(app))
        assertNull(VeryHighAck.snoozedAt(app))

        // Climbing past 15.0 breaks through to Very high immediately while preserving HighAck.
        post("15.4", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.snoozedAt(app))
    }

    @Test fun `Stuck high hides when falling and repeats after 60 min if ignored`() {
        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))

        // Ignored for 60 min -> alerts again with sound (not only-alert-once).
        for (i in 1..6) post("12.1", 10 * MINUTE)
        val repeated = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(repeated.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)

        // Falling hides Stuck high (12.1 -> 10.8 over 5 min crosses DOWN_SLIGHT).
        post("10.8", 5 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
    }

    @Test fun `swiping Very high or High away snoozes only that alert for 5 min, while timeout expiry does not`() {
        post("15.4", 0)
        val vh = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED, shadowOf(vh.deleteIntent).savedIntent.action)

        // Expired timeout does not snooze.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() - MINUTE),
        )
        assertNull(VeryHighAck.snoozedAt(app))

        // Swiping before expiry snoozes only Very high for 5 min.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        assertNotNull(VeryHighAck.snoozedAt(app))
        assertNull(HighAck.snoozedAt(app))

        // Same for High.
        HighAck.clear(app)
        VeryHighAck.clear(app)
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() - MINUTE),
        )
        assertNull(HighAck.snoozedAt(app))

        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        assertNotNull(HighAck.snoozedAt(app))

        // Unknown action is ignored safely.
        HighAckReceiver().onReceive(app, Intent(app, HighAckReceiver::class.java).setAction("unknown"))
    }

    @Test fun `changing units redraws shown Very high and Stuck high notifications quietly`() {
        post("15.5", 0)
        repo.setUnit(GlucoseUnit.MGDL)
        val vh = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: 279 mg/dL", vh.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(vh.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // Now test Stuck high unit redraw.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        post("9.0", 5 * MINUTE) // clears acks
        repo.setUnit(GlucoseUnit.MMOL)
        post("12.0", 5 * MINUTE)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        repo.setUnit(GlucoseUnit.MGDL)
        val high = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals("High: 216 mg/dL", high.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(high.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Above 200 for 1 h."))
        assertTrue(high.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test fun `setHighAlertConfig persists thresholds and cancels alerts no longer met`() {
        post("15.4", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // Raise Very high threshold above 15.4 -> cancels Very high and clears alert state.
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 11.0, stuckHighMinutes = 30, veryHighMmol = 17.0))
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(VeryHighAck.lastAlerted(app))
        assertEquals(HighAlertConfig(11.0, 30, 17.0), repo.state.value.highConfig)

        // New repository reads persisted config.
        val reloaded = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now })
        assertEquals(HighAlertConfig(11.0, 30, 17.0), reloaded.state.value.highConfig)

        // Custom 30-min stuck high fires after 30 min at 12.0, and raising threshold cancels it.
        post("12.0", 5 * MINUTE)
        post("12.0", 10 * MINUTE)
        post("12.0", 10 * MINUTE)
        post("12.0", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))

        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 13.0, stuckHighMinutes = 30, veryHighMmol = 17.0))
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNull(HighAck.lastAlerted(app))

        // Restoring 11.0 alerts again on the next reading instead of staying silent for 60 min.
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 11.0, stuckHighMinutes = 30, veryHighMmol = 17.0))
        post("12.0", 5 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))

        // Changing unrelated Stuck high duration while glucose jittered below Very high preserves VeryHighAck.
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 10.0, stuckHighMinutes = 60, veryHighMmol = 15.0, snoozeMinutes = 30))
        val reloadedSnooze = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now })
        assertEquals(30, reloadedSnooze.state.value.highConfig.snoozeMinutes)
        post("16.0", 5 * MINUTE)
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_VERY_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        post("14.8", 5 * MINUTE)
        assertNotNull(VeryHighAck.snoozedAt(app))
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMmol = 10.0, stuckHighMinutes = 45, veryHighMmol = 15.0))
        assertNotNull(VeryHighAck.snoozedAt(app))
    }

    @Test fun `Very high updates quietly every 5 min and repeats aloud after 60 min if ignored`() {
        post("16.0", 0)
        val first = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(first.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)

        // 5 minutes later -> updates title quietly without re-alerting.
        post("16.3", 5 * MINUTE)
        val kept = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: 16.3 mmol/L", kept.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(kept.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // Ignored for 60 min -> alerts aloud again.
        post("16.5", 55 * MINUTE)
        val repeated = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: 16.5 mmol/L", repeated.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(repeated.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)
    }

    @Test fun `Very high does not start its 60-min repeat timer when notification permission is denied`() {
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        post("16.0", 0)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(VeryHighAck.lastAlerted(app))

        // Granting permission lets the next fresh reading alert immediately instead of waiting 60 min.
        app.allowNotifications()
        post("16.2", 5 * MINUTE)
        val alerted = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals("Very high: 16.2 mmol/L", alerted.extras.getString(Notification.EXTRA_TITLE))
        assertNotNull(VeryHighAck.lastAlerted(app))
    }

    @Test fun `onBoostTapped snoozes active Very high or Stuck high alerts, and is a no-op when in range`() {
        // In range -> does nothing.
        post("6.2", 0)
        repo.onBoostTapped()
        assertNull(VeryHighAck.get(app))
        assertNull(HighAck.get(app))

        // Very high -> snoozes both Very high and Stuck high and cancels notification.
        post("16.0", 5 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        repo.onBoostTapped()
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))

        // Recovery clears acks; Stuck high -> snoozes only Stuck high without blocking Very high.
        post("9.0", 5 * MINUTE)
        assertNull(VeryHighAck.get(app))
        assertNull(HighAck.get(app))
        post("12.5", 5 * MINUTE)
        for (i in 1..6) post("12.5", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        repo.onBoostTapped()
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.get(app))
        assertNull(VeryHighAck.get(app))
    }

    @Test fun `observing new or extended Boost in CamAPS FX snoozes active high alerts, but re-observing the same Boost does not`() {
        post("16.0", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        // Starting Boost directly in CamAPS FX auto-snoozes Very high + Stuck high.
        val boostStart = now
        val endsAt = boostStart + 120 * MINUTE
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, endsAt)), now)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertEquals(boostStart, VeryHighAck.get(app))
        assertEquals(boostStart, HighAck.get(app))

        // Re-observing the same Boost 10 min later (with 2s countdown jitter) does not advance the snooze.
        now += 10 * MINUTE
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, endsAt - 2_000L)), now)
        assertEquals(boostStart, VeryHighAck.get(app))

        // 60 min after Boost started, Very high re-fires with Boost copy and Bolus action.
        post("16.2", 50 * MINUTE)
        val refired = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(refired.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Boost is on until"))
        assertEquals(listOf("Treat", "Wait 1 h"), refired.actions.map { it.title })

        // Extending Boost by 60 min auto-snoozes again and clears the alarm.
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, endsAt + 60 * MINUTE)), now)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertEquals(now, VeryHighAck.get(app))

        // Recovering clears acks; Stuck high is snoozed by new Boost but not by Ease-off.
        repo.onCamapsModeObserved(ModeObservation.Inactive, now)
        post("9.0", 5 * MINUTE)
        post("12.5", 5 * MINUTE)
        for (i in 1..6) post("12.5", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))

        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, now + 60 * MINUTE)), now)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))
        assertNull(HighAck.get(app))

        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + 90 * MINUTE)), now)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertEquals(now, HighAck.get(app))
        assertNull(VeryHighAck.get(app))
    }

    @Test fun `high notifications update Boost status copy as Boost starts, expires, or is cancelled`() {
        // Start Boost while in range, then climb to Very high -> shows Treat and Wait on alarm and Treat on status.
        post("7.5", 0)
        val endsAt = now + 120 * MINUTE
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, endsAt)), now)
        post("16.0", 5 * MINUTE)
        assertEquals(listOf("Treat", "Wait 1 h"), app.posted(StatusNotifier.ID_VERY_HIGH)!!.actions.map { it.title })
        assertEquals(listOf("Treat"), app.posted(1)!!.actions.map { it.title })

        // Cancelling Boost quietly redraws Very high without Boost copy.
        repo.onCamapsModeObserved(ModeObservation.Inactive, now)
        val vhAfterCancel = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertEquals(listOf("Treat", "Wait 1 h"), vhAfterCancel.actions.map { it.title })
        assertFalse(vhAfterCancel.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Boost is on until"))
        assertTrue(vhAfterCancel.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(listOf("Treat"), app.posted(1)!!.actions.map { it.title })

        // Stuck high while Boost is active -> quietly redraws when Boost expires.
        post("9.0", 5 * MINUTE)
        val stuckBoostEnd = now + 70 * MINUTE
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, stuckBoostEnd)), now)
        post("12.2", 5 * MINUTE)
        for (i in 1..6) post("12.2", 10 * MINUTE)
        val stuckBoost = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(listOf("Treat", "Wait 1 h"), stuckBoost.actions.map { it.title })
        assertTrue(stuckBoost.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("(Boost on until"))

        now = stuckBoostEnd + MINUTE
        repo.onActiveModeExpired(now)
        val stuckAfterExpiry = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(listOf("Treat", "Wait 1 h"), stuckAfterExpiry.actions.map { it.title })
        assertTrue(stuckAfterExpiry.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // High trend alert (RISING_FAST): starting a new Boost snoozes and clears it.
        post("6.0", 65 * MINUTE)
        post("7.0", 5 * MINUTE)
        post("8.4", 5 * MINUTE) // +0.24/min -> DOUBLE_UP -> RISING_FAST
        assertEquals(listOf("Treat"), app.posted(StatusNotifier.ID_ALERT)!!.actions.map { it.title })
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + 78 * MINUTE)), now)
        assertNull(app.posted(StatusNotifier.ID_ALERT))

        // 65 min later (past the 60-min Boost snooze, Boost has 13 min left -> 3 min left at +75m):
        post("6.0", 65 * MINUTE)
        post("7.0", 5 * MINUTE)
        post("8.4", 5 * MINUTE) // +0.24/min -> DOUBLE_UP -> RISING_FAST while Boost still active
        assertEquals(listOf("Treat"), app.posted(StatusNotifier.ID_ALERT)!!.actions.map { it.title })
        post("9.8", 5 * MINUTE) // still DOUBLE_UP (inside cooldown), Boost expired 2 min ago
        assertEquals(listOf("Treat"), app.posted(StatusNotifier.ID_ALERT)!!.actions.map { it.title })
    }

    @Test fun `old replayed readings do not sound Very high or Stuck high`() {
        val old = now - 20 * MINUTE
        val dump = NotificationDump.of(app, camapsPost(app, "16.5", old))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(app.posted(StatusNotifier.ID_HIGH))
    }

    @Test fun `swipe snooze Off marks high alerts ongoing, preserves it on redraw, and reposts on swipe dismiss`() {
        post("15.5", 0)
        assertEquals(0, app.posted(StatusNotifier.ID_VERY_HIGH)!!.flags and Notification.FLAG_ONGOING_EVENT)

        repo.setSwipeSnoozeMinutes(0)
        assertTrue(app.posted(StatusNotifier.ID_VERY_HIGH)!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
        repo.setUnit(GlucoseUnit.MGDL)
        assertTrue(app.posted(StatusNotifier.ID_VERY_HIGH)!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
        repo.setUnit(GlucoseUnit.MMOL)

        // Simulating Android 14+ swipe removal of ongoing Very high -> reposts immediately instead of staying hidden.
        app.getSystemService(NotificationManager::class.java).cancel(StatusNotifier.ID_VERY_HIGH)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        repo.onSwipeDismissIgnored(StatusNotifier.ID_VERY_HIGH)
        assertTrue(app.posted(StatusNotifier.ID_VERY_HIGH)!!.flags and Notification.FLAG_ONGOING_EVENT != 0)

        // Stuck high stays dismissible and non-looping for the first 3 hours (even when Swipe to snooze is Off)...
        post("9.0", 5 * MINUTE)
        post("12.0", 5 * MINUTE)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        val oneHour = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(0, oneHour.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals(0, oneHour.flags and Notification.FLAG_INSISTENT)
        assertEquals(false, oneHour.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))
        app.getSystemService(NotificationManager::class.java).cancel(StatusNotifier.ID_HIGH)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        repo.onSwipeDismissIgnored(StatusNotifier.ID_HIGH)
        assertNull(app.posted(StatusNotifier.ID_HIGH))

        // ...and becomes ongoing, looping, and reposts on swipe dismiss once high for 3+ hours.
        for (i in 1..12) post("12.0", 10 * MINUTE)
        val threeHours = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(threeHours.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(true, threeHours.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, false))
        app.getSystemService(NotificationManager::class.java).cancel(StatusNotifier.ID_HIGH)
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        repo.onSwipeDismissIgnored(StatusNotifier.ID_HIGH)
        assertTrue(app.posted(StatusNotifier.ID_HIGH)!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test fun `persistent high notifications progress from site check to tubing, insulin and ketones and reset on recovery`() {
        now = System.currentTimeMillis() - 180 * MINUTE
        // 1st Stuck high alert after 60 min -> "Check your site."
        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        val first = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(first.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site."))
        assertEquals(1, HighAck.episodeStep(app))

        // Quiet redraw 10 min later keeps step 1.
        post("12.2", 10 * MINUTE)
        val kept = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(kept.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site."))
        assertEquals(1, HighAck.episodeStep(app))

        // Short swipe snooze (5 min) rebound keeps step 1.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java)
                .setAction(HighAckReceiver.ACTION_HIGH_DISMISSED)
                .putExtra(HighAckReceiver.EXTRA_EXPIRES, System.currentTimeMillis() + 10 * MINUTE),
        )
        post("12.3", 6 * MINUTE)
        val afterSwipe = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(afterSwipe.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site."))
        assertEquals(1, HighAck.episodeStep(app))

        // Tap Boost, still high 60 min later -> 2nd alert prompts "Check your tubing, insulin and ketones."
        repo.onBoostTapped()
        for (i in 1..6) post("12.4", 10 * MINUTE)
        val second = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(second.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your tubing, insulin and ketones."))
        assertEquals(2, HighAck.episodeStep(app))

        // Unit change redraw preserves step 2.
        repo.setUnit(GlucoseUnit.MGDL)
        val redrawn = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(redrawn.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your tubing, insulin and ketones."))
        repo.setUnit(GlucoseUnit.MMOL)

        // Recovery to <= 10.0 resets episode step back to 0.
        post("9.2", 5 * MINUTE)
        assertEquals(0, HighAck.episodeStep(app))

        // Fresh Very high episode starts at step 1 ("Check your site and ketones.") then advances to step 2.
        post("16.0", 5 * MINUTE)
        val vh1 = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(vh1.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site and ketones."))
        assertEquals(1, HighAck.episodeStep(app))

        post("16.2", 60 * MINUTE)
        val vh2 = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(vh2.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your tubing, insulin and ketones."))
        assertEquals(2, HighAck.episodeStep(app))
    }

    @Test fun `increasing stuck-high duration preserves episode step until glucose recovers`() {
        now = System.currentTimeMillis() - 120 * MINUTE
        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        val first = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(first.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site."))
        assertEquals(1, HighAck.episodeStep(app))

        // Raising duration to 90 min hides the 60-min notification but preserves episodeStep = 1.
        repo.setHighAlertConfig(HighAlertConfig(stuckHighMinutes = 90))
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertEquals(1, HighAck.episodeStep(app))

        // Remaining high through 90 min advances to step 2 instead of repeating step 1.
        for (i in 1..3) post("12.1", 10 * MINUTE)
        val ninetyMin = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(ninetyMin.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your tubing, insulin and ketones."))
        assertEquals(2, HighAck.episodeStep(app))
    }

    @Test fun `Changed button snoozes high alerts for configured snooze even when swipe snooze is off`() {
        // Align simulated time with wall clock at the 60-minute alert so HighAckReceiver's clock matches.
        now = System.currentTimeMillis() - 60 * MINUTE
        app.repository.setSwipeSnoozeMinutes(0)
        repo.setSwipeSnoozeMinutes(0)

        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        assertNotNull(app.posted(StatusNotifier.ID_HIGH))

        // Tapping Changed on Stuck high cancels it, shows a toast, and snoozes Stuck high for 60 min
        // even though Swipe to snooze is Off.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java).setAction(HighAckReceiver.ACTION_HIGH_CHANGED),
        )
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.get(app))
        assertNull(VeryHighAck.get(app))
        assertEquals(
            "Treated. High alerts snoozed for 1 h",
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
        )

        // Stuck high stays quiet inside the 60-minute snooze...
        post("12.3", 30 * MINUTE)
        assertNull(app.posted(StatusNotifier.ID_HIGH))

        // ...but Very high still breaks through if glucose climbs past 15.0!
        post("15.5", 5 * MINUTE)
        val vh = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(vh.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your tubing, insulin and ketones."))

        // Tapping Changed on Very high cancels it and snoozes both Very high and Stuck high.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java).setAction(HighAckReceiver.ACTION_VERY_HIGH_CHANGED),
        )
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
        assertEquals(
            "Changed. High alerts snoozed for 1 h",
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
        )

        // Quiet inside snooze, and re-alerts once 60 min have passed from the Changed tap.
        now = VeryHighAck.get(app)!! + 30 * MINUTE
        post("15.6", 0)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))

        now = VeryHighAck.get(app)!! + 61 * MINUTE
        post("15.7", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `after 3 hours high, Changed says and gives 15 minutes, however the high run goes on`() {
        now = System.currentTimeMillis() - 200 * MINUTE
        post("12.0", 0)
        for (i in 1..20) post("12.0", 10 * MINUTE)
        post("15.5", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertEquals("Changed. High alerts snoozed for 15 min", repo.onHighChanged(StatusNotifier.ID_VERY_HIGH))
        assertEquals(15, VeryHighAck.acknowledgedMinutes(app))
        now = VeryHighAck.get(app)!! + 14 * MINUTE
        post("15.6", 0)
        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        now = VeryHighAck.get(app)!! + 16 * MINUTE
        post("15.7", 0)
        assertNotNull(app.posted(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `custom AlertMessages persist across restarts and quietly redraw active alarms`() {
        now = System.currentTimeMillis() - 180 * MINUTE
        val custom = AlertMessages(
            firstHigh = "Inspect infusion site",
            secondHigh = "Check reservoir, tubing and ketones",
            veryHigh = "Very high: check ketones now",
            low = "Take 15g fast carbs",
            urgentLow = "Treat urgent low immediately",
        )
        repo.setAlertMessages(custom)
        assertEquals(custom, repo.state.value.alertMessages)

        // Fresh repository reloads saved custom messages from SharedPreferences.
        val reloaded = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now })
        assertEquals(custom, reloaded.state.value.alertMessages)

        // 1st Stuck high alert uses custom firstHigh; updating messages quietly redraws it.
        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        val first = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(first.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Inspect infusion site"))

        repo.setAlertMessages(custom.copy(firstHigh = "Check cannula first"))
        val redrawn = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(redrawn.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check cannula first"))
        assertTrue(redrawn.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

        // 2nd alert in the same episode uses custom secondHigh.
        repo.onBoostTapped()
        for (i in 1..6) post("12.4", 10 * MINUTE)
        val second = app.posted(StatusNotifier.ID_HIGH)!!
        assertTrue(second.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check reservoir, tubing and ketones"))

        // Recovery + Very high -> uses custom veryHigh on step 1; resetting to defaults restores default wording.
        post("8.5", 5 * MINUTE)
        post("16.0", 5 * MINUTE)
        val vh = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(vh.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Very high: check ketones now"))

        repo.setAlertMessages(AlertMessages())
        val vhDefault = app.posted(StatusNotifier.ID_VERY_HIGH)!!
        assertTrue(vhDefault.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("Check your site and ketones."))
    }

    @Test fun `Wait quiets Stuck high for 1 h without blocking Very high and switches to Help Help Help past 2 hours`() {
        now = System.currentTimeMillis() - 60 * MINUTE
        app.repository.setSwipeSnoozeMinutes(0)
        repo.setSwipeSnoozeMinutes(0)

        post("12.0", 0)
        for (i in 1..6) post("12.0", 10 * MINUTE)
        val first = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(listOf("Treat", "Wait 1 h"), first.actions.map { it.title })

        // Tapping Snooze 60 min cancels Stuck high, snoozes it for 60 min without recording a site change,
        // and still lets Very high break through immediately if glucose climbs.
        HighAckReceiver().onReceive(
            app,
            Intent(app, HighAckReceiver::class.java).setAction(HighAckReceiver.ACTION_HIGH_WAIT),
        )
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.buttonSnoozedAt(app))
        assertNull(VeryHighAck.get(app))
        assertEquals(
            "Stuck high snoozed for 1 h",
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
        )
        assertTrue(
            app.repository.state.value.events.any {
                it.type == EventType.ALERT_SNOOZED && it.detail == "Stuck high (60 min)"
            },
        )
        assertTrue(app.repository.state.value.events.none { it.type == EventType.CHANGED })

        // Quiet inside the 60-min snooze...
        for (i in 1..5) {
            post("12.3", 10 * MINUTE)
            assertNull("should stay snoozed at ${i * 10} min after Snooze 60 min", app.posted(StatusNotifier.ID_HIGH))
        }

        // ...and once 60 min pass (now > 2 hours continuously high), Stuck high re-fires with Help, Help, Help.
        post("12.4", 11 * MINUTE)
        val pastTwoHours = app.posted(StatusNotifier.ID_HIGH)!!
        assertEquals(listOf("Help", "Help", "Help"), pastTwoHours.actions.map { it.title })
    }
}
