package app.rangemo

import android.app.Application
import android.app.Notification
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.CamapsParser
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import app.rangemo.core.TimelyInsight
import app.rangemo.core.TimelyInsightKind
import app.rangemo.core.TimelyInsights
import app.rangemo.core.WeeklyReport
import java.time.DayOfWeek
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TimelyInsightsAppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val direct = Executor { it.run() }
    private val utc = ZoneOffset.UTC

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, utc).toInstant().toEpochMilli()

    private fun dump(value: String, postTime: Long): Pair<NotificationDump, app.rangemo.core.CamapsStatus> {
        val views = listOf("CamAPS FX", "Auto mode", "On", value, "mmol/L")
        val d = NotificationDump(
            postTime = postTime,
            packageName = "com.camdiab.fx_alert.mmoll",
            channelId = "info",
            channelImportance = 3,
            viewTexts = views,
            extrasTexts = emptyList(),
            images = emptyList(),
        )
        return d to CamapsParser.parse(views)!!
    }

    @Before fun setUp() {
        app.allowNotifications()
        app.getSharedPreferences("timely_insights", android.content.Context.MODE_PRIVATE).edit().clear().apply()
        java.io.File(app.filesDir, "readings.csv").delete()
        java.io.File(app.filesDir, "events.csv").delete()
    }

    @Test fun `posts quiet notification and home card after recurring morning lows recover and respects opt-out and dismiss`() {
        assertTrue(TimelyInsightsStore.enabled(app))
        var now = at(17, 9, 0)
        val notifier = StatusNotifier(app, clock = { now })
        val repo = GlucoseRepository(app, notifier, writer = direct, clock = { now }, zone = { utc })

        // First morning low + recovery: single occurrence must not trigger.
        val (d1, s1) = dump("3.4", now)
        repo.onCamapsNotification(d1, s1)
        now = at(17, 9, 30)
        val (d2, s2) = dump("5.8", now)
        repo.onCamapsNotification(d2, s2)
        assertNull(repo.state.value.activeInsight)
        assertNull(app.posted(StatusNotifier.ID_TIMELY_INSIGHT))

        // Second morning low (still low -> must not trigger yet).
        now = at(19, 9, 0)
        val (d3, s3) = dump("3.5", now)
        repo.onCamapsNotification(d3, s3)
        assertNull(repo.state.value.activeInsight)

        // Recovery back in range -> posts quiet notification AND populates home card.
        now = at(19, 9, 30)
        val (d4, s4) = dump("6.0", now)
        repo.onCamapsNotification(d4, s4)
        val active = repo.state.value.activeInsight
        assertNotNull(active)
        assertEquals(TimelyInsightKind.MORNING_LOWS, active!!.kind)
        val notification = app.posted(StatusNotifier.ID_TIMELY_INSIGHT)
        assertNotNull(notification)
        assertEquals(StatusNotifier.CHANNEL_INSIGHTS, notification!!.channelId)
        assertEquals("Insight · Morning lows", notification.extras.getString(Notification.EXTRA_TITLE))
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val insightsChannel = nm.getNotificationChannel(StatusNotifier.CHANNEL_INSIGHTS)
        assertEquals(android.app.NotificationManager.IMPORTANCE_LOW, insightsChannel.importance)
        assertNull(insightsChannel.sound)
        assertFalse(insightsChannel.shouldVibrate())
        assertEquals(
            android.app.NotificationManager.IMPORTANCE_DEFAULT,
            nm.getNotificationChannel(StatusNotifier.CHANNEL_REMINDERS).importance,
        )

        // Survives restart within 24 hours.
        val reloaded = GlucoseRepository(app, notifier, writer = direct, clock = { now + 60_000L }, zone = { utc })
        assertEquals(active, reloaded.state.value.activeInsight)

        // Expires after 24 hours.
        now += TimelyInsights.CARD_TTL_MILLIS
        reloaded.pruneActiveInsight(now)
        assertNull(reloaded.state.value.activeInsight)

        // Re-record an active card and verify notification Dismiss receiver clears it (ignoring unknown actions).
        TimelyInsightsStore.recordShown(app, active.copy(detectedAt = now))
        val afterRec = GlucoseRepository(app, notifier, writer = direct, clock = { now }, zone = { utc })
        assertNotNull(afterRec.state.value.activeInsight)
        TimelyInsightDismissReceiver().onReceive(app, Intent(app, TimelyInsightDismissReceiver::class.java).setAction("other"))
        assertNotNull(TimelyInsightsStore.activeCard(app, now))
        TimelyInsightDismissReceiver().onReceive(
            app,
            Intent(app, TimelyInsightDismissReceiver::class.java).setAction(TimelyInsightsStore.ACTION_DISMISS),
        )
        assertNull(TimelyInsightsStore.activeCard(app, now))
        assertNull(app.posted(StatusNotifier.ID_TIMELY_INSIGHT))

        // Corrupt stored active card fields are cleaned up cleanly.
        app.getSharedPreferences("timely_insights", android.content.Context.MODE_PRIVATE)
            .edit().putString("active_kind", "UNKNOWN_KIND").apply()
        assertNull(TimelyInsightsStore.activeCard(app, now))

        // Opting out disables timely insights, clears active card, and prevents future notifications.
        TimelyInsightsStore.recordShown(app, active.copy(detectedAt = now))
        val repoOptOut = GlucoseRepository(app, notifier, writer = direct, clock = { now }, zone = { utc })
        assertNotNull(repoOptOut.state.value.activeInsight)
        repoOptOut.setTimelyInsightsEnabled(false)
        assertFalse(TimelyInsightsStore.enabled(app))
        assertNull(repoOptOut.state.value.activeInsight)
        assertNull(app.posted(StatusNotifier.ID_TIMELY_INSIGHT))
    }

    @Test fun `home screen shows dismissible insight card when in range and hides it when low`() {
        val now = at(19, 9, 30)
        val insight = TimelyInsight(
            kind = TimelyInsightKind.MORNING_LOWS,
            severity = WeeklyReport.IssueSeverity.MODERATE,
            title = "Morning lows",
            detail = "You had morning lows on Tue and Thu.",
            suggestion = "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
            detectedAt = now - 5 * 60_000L,
        )
        var viewed = 0
        var dismissed = 0
        val inRangeState = GlucoseState(
            readings = listOf(Reading(now - 60_000L, 6.2)),
            activeInsight = insight,
        )
        compose.setContent {
            RangemoTheme {
                HomeScreen(
                    state = inRangeState,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    onWeeklyReport = { viewed++ },
                    onDismissInsight = { dismissed++ },
                    clock = { now },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Morning lows").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("View report").performScrollTo().performClick()
        compose.onNodeWithText("Dismiss").performScrollTo().performClick()
        assertEquals(1, viewed)
        assertEquals(1, dismissed)
    }

    @Test fun `home screen hides insight card while glucose is low`() {
        val now = at(19, 9, 30)
        val insight = TimelyInsight(
            kind = TimelyInsightKind.MORNING_LOWS,
            severity = WeeklyReport.IssueSeverity.MODERATE,
            title = "Morning lows",
            detail = "You had morning lows on Tue and Thu.",
            suggestion = "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
            detectedAt = now - 5 * 60_000L,
        )
        val lowState = GlucoseState(
            readings = listOf(Reading(now - 60_000L, 3.4)),
            activeInsight = insight,
        )
        compose.setContent {
            RangemoTheme {
                HomeScreen(
                    state = lowState,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    clock = { now },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Morning lows").assertDoesNotExist()
        compose.onNodeWithText("Treated low").assertIsDisplayed()
    }

    @Test fun `weekly report dialog toggles timely insights opt-out switch`() {
        var timely: Boolean? = null
        compose.setContent {
            RangemoTheme {
                WeeklyReportDialog(
                    on = true,
                    day = DayOfWeek.SATURDAY,
                    time = "11:00",
                    onToggle = {},
                    onPickDay = {},
                    onPickTime = {},
                    onDismiss = {},
                    timelyInsightsOn = true,
                    onTimelyInsightsOn = { timely = it },
                )
            }
        }
        compose.onNodeWithText("Timely insights").performScrollTo().performClick()
        assertEquals(false, timely)
    }
}
