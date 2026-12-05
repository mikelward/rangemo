package app.rangemo

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLooper


@RunWith(RobolectricTestRunner::class)
class AlarmSoundTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val played = mutableListOf<Uri>()
    private var closed = 0
    private var failed: (() -> Unit)? = null
    private val usages = mutableListOf<Int>()
    private val original = AlarmSound.player

    @Before fun setUp() {
        app.allowNotifications()
        AlarmSound.player = { _, uri, audio, onError -> played += uri; usages += audio.usage; failed = onError; AutoCloseable { closed++ } }
    }

    @After fun tearDown() {
        AlarmSound.player = original
        AlarmSound.playing = false
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
    }

    private fun service() = Robolectric.buildService(AlarmSoundService::class.java, Intent(app, AlarmSoundService::class.java)).create()

    @Test fun `without exact alarms it doesn't start, and the alarm stays insistent`() {
        assertFalse(AlarmSound.start(app))
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        assertTrue(app.posted(StatusNotifier.ID_URGENT)!!.flags and Notification.FLAG_INSISTENT != 0)
    }

    @Test fun `with exact alarms an alarm starts the loop and sounds once itself`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        assertEquals(AlarmSoundService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertEquals(0, app.posted(StatusNotifier.ID_URGENT)!!.flags and Notification.FLAG_INSISTENT)
    }

    @Test fun `loops the showing alarm's sound until it's answered`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        val controller = service().startCommand(0, 1)
        val sound = manager.getNotificationChannel(StatusNotifier.CHANNEL_URGENT).sound
        assertEquals(listOf(sound), played)
        assertTrue(AlarmSound.playing)
        assertNotNull(shadowOf(controller.get()).lastForegroundNotification)
        // The CPU stays awake, so the loop keeps going with the screen off.
        val wakeLock = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()
        assertTrue(wakeLock.isHeld)

        // Still showing: keeps looping, no restart.
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(1, played.size)

        // Treated, Ease-off, OK or a swipe: it stops.
        manager.cancel(StatusNotifier.ID_URGENT)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        controller.destroy()
        assertEquals(1, closed)
        assertFalse(AlarmSound.playing)
        assertFalse(wakeLock.isHeld)
    }

    @Test fun `switches sound when another alarm replaces the one playing`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val notifier = StatusNotifier(app)
        notifier.showLow(Reading(System.currentTimeMillis(), 3.6), null, GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        notifier.cancelLow()
        notifier.showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(
            listOf(StatusNotifier.CHANNEL_LOW, StatusNotifier.CHANNEL_URGENT).map { manager.getNotificationChannel(it).sound },
            played,
        )
    }

    @Test fun `a sound that won't play leaves the repeats to it, and is retried`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val working = AlarmSound.player
        AlarmSound.player = { _, _, _, _ -> throw java.io.IOException("no such sound") }
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        assertFalse(AlarmSound.playing)

        // Once it loads again, the next check starts the loop.
        AlarmSound.player = working
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(AlarmSound.playing)
    }

    @Test fun `a player that fails mid-alarm is replaced, and the repeats sound meanwhile`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        failed!!()
        ShadowLooper.idleMainLooper()
        assertFalse(AlarmSound.playing)
        assertEquals(1, closed)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(2, played.size)
        assertTrue(AlarmSound.playing)
    }

    @Test fun `an alarm channel made silent in settings stays silent`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app)
        manager.getNotificationChannel(StatusNotifier.CHANNEL_URGENT).let {
            it.importance = NotificationManager.IMPORTANCE_LOW
            manager.createNotificationChannel(it)
        }
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        assertTrue(played.isEmpty())
        assertFalse(AlarmSound.playing)
    }

    @Test fun `when the backup repeat starts the loop, the notification sounds once`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(AlarmRepeat.repeat(app, StatusNotifier.ID_URGENT, now + 10 * MINUTE, now + AlarmRepeat.INTERVAL_MILLIS))
        assertEquals(0, app.posted(StatusNotifier.ID_URGENT)!!.flags and Notification.FLAG_INSISTENT)
    }

    @Test fun `a player is freed even when it can't stop`() {
        val player = android.media.MediaPlayer()
        shadowOf(player).setState(org.robolectric.shadows.ShadowMediaPlayer.State.ERROR)
        AlarmSound.release(player)
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.END, shadowOf(player).state)
    }

    @Test fun `the alarm sound plays again after 5 seconds of silence, until it's stopped`() {
        val source = "test://alarm"
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(source),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1_000, 0),
        )
        val player = android.media.MediaPlayer()
        player.setDataSource(source)
        player.prepare()
        var errors = 0
        val loop = AlarmSound.loopWithGap(player, android.os.Handler(android.os.Looper.getMainLooper()), onError = { errors++ })
        player.start()
        val looper = shadowOf(android.os.Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofMillis(1_000))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.PLAYBACK_COMPLETED, shadowOf(player).state)
        looper.idleFor(java.time.Duration.ofMillis(AlarmSound.LOOP_GAP_MILLIS - 100))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.PLAYBACK_COMPLETED, shadowOf(player).state)
        looper.idleFor(java.time.Duration.ofMillis(100))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.STARTED, shadowOf(player).state)
        // Stopped while silent: it doesn't start again.
        looper.idleFor(java.time.Duration.ofMillis(1_000))
        loop.close()
        looper.idleFor(java.time.Duration.ofMillis(AlarmSound.LOOP_GAP_MILLIS))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.END, shadowOf(player).state)
        assertEquals(0, errors)
    }

    @Test fun `while the app is open the gap is a minute, and it ends early once the user leaves`() {
        val source = "test://alarm-open"
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(source),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1_000, 0),
        )
        val player = android.media.MediaPlayer()
        player.setDataSource(source)
        player.prepare()
        var gap = AlarmSound.OPEN_GAP_MILLIS
        val loop = AlarmSound.loopWithGap(player, android.os.Handler(android.os.Looper.getMainLooper()), {}) { gap }
        player.start()
        val looper = shadowOf(android.os.Looper.getMainLooper())
        looper.idleFor(java.time.Duration.ofMillis(1_000 + 10_000))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.PLAYBACK_COMPLETED, shadowOf(player).state)
        // The user leaves the app: 10 s have passed, more than the usual 5, so it plays at once.
        gap = AlarmSound.LOOP_GAP_MILLIS
        looper.idleFor(java.time.Duration.ofMillis(AlarmSound.GAP_CHECK_MILLIS))
        assertEquals(org.robolectric.shadows.ShadowMediaPlayer.State.STARTED, shadowOf(player).state)
        loop.close()
    }

    @Test fun `the gap is a minute only while Rangemo is in front on an unlocked, awake screen`() {
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).get()
        val power = shadowOf(app.getSystemService(android.os.PowerManager::class.java))
        val keyguard = shadowOf(app.getSystemService(android.app.KeyguardManager::class.java))
        power.setIsInteractive(true)
        keyguard.setKeyguardLocked(false)
        assertEquals(AlarmSound.LOOP_GAP_MILLIS, AlarmSound.gapMillis(app))
        AppVisibility.onActivityStarted(activity)
        try {
            assertTrue(AppVisibility.visible)
            assertEquals(AlarmSound.OPEN_GAP_MILLIS, AlarmSound.gapMillis(app))
            keyguard.setKeyguardLocked(true)
            assertEquals(AlarmSound.LOOP_GAP_MILLIS, AlarmSound.gapMillis(app))
            keyguard.setKeyguardLocked(false)
            power.setIsInteractive(false)
            assertEquals(AlarmSound.LOOP_GAP_MILLIS, AlarmSound.gapMillis(app))
        } finally {
            AppVisibility.onActivityStopped(activity)
        }
        assertEquals(false, AppVisibility.visible)
        power.setIsInteractive(true)
        assertEquals(AlarmSound.LOOP_GAP_MILLIS, AlarmSound.gapMillis(app))
    }

    @Test fun `a sound that won't load is freed and leaves the repeats to it`() {
        AlarmSound.player = original
        val result = runCatching { AlarmSound.player(app, Uri.parse("android.resource://nowhere/1"), AlarmSound.ALARM_AUDIO) {} }
        assertTrue(result.isFailure)
    }

    @Test fun `stuck high loops too, as an alarm`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showTestAlert(TestAlert.HIGH)
        service().startCommand(0, 1)
        assertEquals(listOf(manager.getNotificationChannel(StatusNotifier.CHANNEL_HIGH).sound), played)
        assertEquals(listOf(android.media.AudioAttributes.USAGE_ALARM), usages)
    }

    @Test fun `low and urgent low loop on the alarm stream`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        assertEquals(listOf(android.media.AudioAttributes.USAGE_ALARM), usages)
    }

    @Test fun `silencing the channel while it sounds stops the sound, and unsilencing starts it`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        StatusNotifier(app).showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        service().startCommand(0, 1)
        assertTrue(AlarmSound.playing)
        fun setImportance(importance: Int) = manager.getNotificationChannel(StatusNotifier.CHANNEL_URGENT).let {
            it.importance = importance
            manager.createNotificationChannel(it)
        }
        setImportance(NotificationManager.IMPORTANCE_LOW)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(AlarmSound.playing)
        assertEquals(1, closed)
        setImportance(NotificationManager.IMPORTANCE_HIGH)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(AlarmSound.playing)
        assertEquals(2, played.size)
    }

    @Test fun `a real alarm is heard over a test left showing`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val notifier = StatusNotifier(app)
        notifier.showTestAlert(TestAlert.HIGH)
        service().startCommand(0, 1)
        notifier.showUrgentLow(Reading(System.currentTimeMillis(), 2.8), GlucoseUnit.MMOL)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(manager.getNotificationChannel(StatusNotifier.CHANNEL_URGENT).sound, played.last())
    }

    @Test fun `with no alarm showing the service stops at once`() {
        val controller = service().startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test fun `while it loops, a repeat doesn't sound the notification again`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        val before = app.posted(StatusNotifier.ID_URGENT)
        AlarmSound.playing = true
        assertTrue(AlarmRepeat.repeat(app, StatusNotifier.ID_URGENT, now + 10 * MINUTE, now + AlarmRepeat.INTERVAL_MILLIS))
        // Not posted again: the very same notification is still the one showing.
        assertTrue(before === app.posted(StatusNotifier.ID_URGENT))
    }

    @Test fun `falls back to the bundled sound when a channel's persisted URI fails`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val notifier = StatusNotifier(app)
        val staleUri = Uri.parse("android.resource://${app.packageName}/999999")
        manager.getNotificationChannel(StatusNotifier.CHANNEL_HIGH).let {
            it.setSound(staleUri, AlarmSound.ALARM_AUDIO)
            manager.createNotificationChannel(it)
        }
        val attempted = mutableListOf<Uri>()
        AlarmSound.player = { _, uri, _, _ ->
            attempted += uri
            if (uri == staleUri) throw java.io.IOException("Prepare failed.: status=0x1")
            AutoCloseable { closed++ }
        }
        notifier.showTestAlert(TestAlert.HIGH)
        service().startCommand(0, 1)

        val expectedBundled = Uri.parse("android.resource://${app.packageName}/raw/alert_high")
        assertEquals(listOf(staleUri, expectedBundled), attempted)
        assertTrue(AlarmSound.playing)
        // Keeps looping the fallback on subsequent checks without retrying the broken URI.
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(2, attempted.size)
    }

    @Test fun `falls back to the system default alarm sound if both channel and bundled sounds fail`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val notifier = StatusNotifier(app)
        val systemDefault = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
        val attempted = mutableListOf<Uri>()
        AlarmSound.player = { _, uri, _, _ ->
            attempted += uri
            if (uri != systemDefault) throw java.io.IOException("Prepare failed.: status=0x1")
            AutoCloseable { closed++ }
        }
        notifier.showTestAlert(TestAlert.LOW)
        service().startCommand(0, 1)

        val bundled = Uri.parse("android.resource://${app.packageName}/raw/alert_low")
        assertEquals(listOf(bundled, systemDefault), attempted)
        assertTrue(AlarmSound.playing)
    }
}
