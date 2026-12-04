package app.rangemo

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.AlertSoundConfig
import app.rangemo.core.AlertSoundTier
import app.rangemo.core.CamapsParser
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowerEscalationPolicy
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import app.rangemo.core.Trend
import app.rangemo.core.TrendArrow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
class AlertSoundSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: RangemoApp get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        AlertSoundPrefs.save(app, AlertSoundConfig())
    }

    @Test fun `disabling alert sounds posts silent non-looping alerts and stops active AlarmSoundService`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        var now = 1_700_000_000_000L
        val notifier = StatusNotifier(app) { now }
        val repo = GlucoseRepository(app, notifier, writer = { it.run() }, clock = { now })

        // Start a looping Low alert.
        val dump = NotificationDump.of(app, camapsPost(app, "3.5", now))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        assertEquals(true, app.posted(StatusNotifier.ID_LOW)!!.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, false))

        // Turning off alert sounds immediately stops AlarmSoundService and redraws silently without looping.
        repo.setAlertSoundConfig(AlertSoundConfig(soundsEnabled = false))
        assertEquals(AlarmSoundService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
        val silentLow = app.posted(StatusNotifier.ID_LOW)!!
        assertEquals(StatusNotifier.CHANNEL_SILENT_ALERTS, silentLow.channelId)
        assertEquals(0, silentLow.flags and Notification.FLAG_INSISTENT)
        assertEquals(false, silentLow.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))

        // New Urgent low while sounds are disabled is also silent and non-looping.
        now += 60_000L
        notifier.showUrgentLow(Reading(now, 2.7), GlucoseUnit.MMOL)
        val silentUrgent = app.posted(StatusNotifier.ID_URGENT)!!
        assertEquals(StatusNotifier.CHANNEL_SILENT_ALERTS, silentUrgent.channelId)
        assertEquals(0, silentUrgent.flags and Notification.FLAG_INSISTENT)
        assertEquals(false, silentUrgent.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))
    }

    @Test fun `unchecking a tier stops that tier from looping while other tiers still loop`() {
        val now = 1_700_000_000_000L
        val notifier = StatusNotifier(app) { now }
        val repo = GlucoseRepository(app, notifier, writer = { it.run() }, clock = { now })

        repo.setAlertSoundConfig(
            AlertSoundConfig(
                soundsEnabled = true,
                loopingTiers = setOf(AlertSoundTier.URGENT_LOW, AlertSoundTier.LOW),
            ),
        )
        notifier.showLow(Reading(now, 3.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)
        notifier.showVeryHigh(Reading(now, 16.0), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)
        notifier.showHigh(Reading(now, 12.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 11.1, highMinutes = 200L)

        assertEquals(true, app.posted(StatusNotifier.ID_LOW)!!.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, false))
        assertEquals(false, app.posted(StatusNotifier.ID_VERY_HIGH)!!.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))
        assertEquals(false, app.posted(StatusNotifier.ID_HIGH)!!.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))
        assertEquals(0, app.posted(StatusNotifier.ID_VERY_HIGH)!!.flags and Notification.FLAG_INSISTENT)
        assertEquals(0, app.posted(StatusNotifier.ID_HIGH)!!.flags and Notification.FLAG_INSISTENT)
    }

    @Test fun `AlarmRepeat stops if sounds are disabled or tier is unchecked`() {
        val now = 1_700_000_000_000L
        val notifier = StatusNotifier(app) { now }
        notifier.showLow(Reading(now, 3.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)
        AlertSoundPrefs.save(app, AlertSoundConfig(soundsEnabled = false))
        assertFalse(AlarmRepeat.repeat(app, StatusNotifier.ID_LOW, now + 60_000L, now + 30_000L))
    }

    @Test fun `disabling sounds silences Back in range and strips FLAG_INSISTENT from active test alarms`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val now = 1_700_000_000_000L
        val notifier = StatusNotifier(app) { now }
        val repo = GlucoseRepository(app, notifier, writer = { it.run() }, clock = { now })

        // Test alarm uses FLAG_INSISTENT when exact alarms aren't allowed.
        notifier.showTestAlert(TestAlert.LOW)
        assertTrue(app.posted(StatusNotifier.ID_LOW_TEST)!!.flags and Notification.FLAG_INSISTENT != 0)

        // Disabling sounds strips FLAG_INSISTENT and switches the active test alarm to the silent channel.
        repo.setAlertSoundConfig(AlertSoundConfig(soundsEnabled = false))
        val updatedTest = app.posted(StatusNotifier.ID_LOW_TEST)!!
        assertEquals(0, updatedTest.flags and Notification.FLAG_INSISTENT)
        assertEquals(StatusNotifier.CHANNEL_SILENT_ALERTS, updatedTest.channelId)
        assertEquals(false, updatedTest.extras.getBoolean(StatusNotifier.EXTRA_LOOPING, true))

        // Back in range also routes to CHANNEL_SILENT_ALERTS when alert sounds are off.
        notifier.showBackInRange(Reading(now, 5.4), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)
        assertEquals(StatusNotifier.CHANNEL_SILENT_ALERTS, app.posted(StatusNotifier.ID_IN_RANGE)!!.channelId)

        // Non-looping follower alert still keeps quiet reading-age refreshes armed without FLAG_INSISTENT.
        val decision = FollowerEscalationPolicy.Decision.Escalate(
            tier = EscalationTier.URGENT_LOW,
            alertSince = now - 5 * MINUTE,
            unansweredMinutes = 5,
        )
        val msg = FollowerEscalationPolicy.Message("Alex: Urgent low", "2.8 mmol/L · 1 min ago")
        val followerId = notifier.showFollowerEscalation(decision, msg, "+1 555-0100", now)
        assertEquals(StatusNotifier.CHANNEL_SILENT_ALERTS, app.posted(followerId)!!.channelId)
        assertEquals(0, app.posted(followerId)!!.flags and Notification.FLAG_INSISTENT)
        assertTrue(AlarmRepeat.repeat(app, followerId, Long.MAX_VALUE, now + 30_000L))
        assertEquals(0, app.posted(followerId)!!.flags and Notification.FLAG_INSISTENT)
    }

    @Test fun `SettingsScreen Alert sounds dialog toggles sound, looping tiers, Reset and Save`() {
        val saved = mutableListOf<AlertSoundConfig>()
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    alertSoundConfig = AlertSoundConfig(),
                    onSetAlertSoundConfig = { saved += it },
                )
            }
        }

        compose.onNodeWithText("Alert sounds").performScrollTo().performClick()
        compose.onNodeWithText("Loop until dismissed").assertIsDisplayed()
        compose.onNodeWithText("High (after 3 h)").performClick()
        compose.onNodeWithText("Very high").performClick()
        compose.onNodeWithText("Save").performClick()

        assertEquals(
            listOf(
                AlertSoundConfig(
                    soundsEnabled = true,
                    loopingTiers = setOf(AlertSoundTier.URGENT_LOW, AlertSoundTier.LOW),
                ),
            ),
            saved,
        )

        // Open again, Reset restores all defaults, then toggle Alert sounds off and Save.
        compose.onNodeWithText("Alert sounds").performScrollTo().performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(AlertSoundConfig(), saved.last())
    }

    @Test fun `AlertSoundsDialog in Follower mode labels High without 3-hour qualifier`() {
        val saved = mutableListOf<AlertSoundConfig>()
        compose.setContent {
            RangemoTheme(dark = false) {
                AlertSoundsDialog(
                    config = AlertSoundConfig(),
                    isFollower = true,
                    onSave = { saved += it },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("High").assertIsDisplayed().performClick()
        compose.onNodeWithText("Save").performClick()
        assertFalse(AlertSoundTier.HIGH in saved.single().loopingTiers)
    }
}
