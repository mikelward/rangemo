package app.rangemo

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.AutoModeAlert
import app.rangemo.core.AutoModeIssue
import app.rangemo.core.CamapsParser
import app.rangemo.core.EventType
import app.rangemo.core.SupplyKind
import app.rangemo.core.SupplyState
import app.rangemo.core.SupplyTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SuppliesAndAutoModeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val nm: NotificationManager get() = app.getSystemService(NotificationManager::class.java)

    @Before fun grantNotifications() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun camapsDump(postTime: Long, glucose: String, autoMode: String): NotificationDump =
        NotificationDump(
            postTime = postTime,
            packageName = "com.camdiab.fx_alert.mmoll",
            channelId = "my_diabetes_info",
            viewTexts = listOf("CamAPS FX", "Auto mode", autoMode, glucose, "mmol/L"),
            extrasTexts = emptyList(),
            images = emptyList(),
        )

    private fun post(repo: GlucoseRepository, postTime: Long, glucose: String, autoMode: String) {
        val dump = camapsDump(postTime, glucose, autoMode)
        val status = CamapsParser.parse(dump.viewTexts)
        repo.onCamapsNotification(dump, status)
    }

    @Test fun `overdue site age appears in Very high notification and resets on supply change`() {
        var now = 1_700_000_000_000L
        val repo = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        repo.onSupplyChanged(setOf(SupplyKind.SITE), now = now - 62 * SupplyTracker.HOUR_MILLIS)

        post(repo, now, "16.0", "On")
        val veryHigh = shadowOf(nm).getNotification(StatusNotifier.ID_VERY_HIGH)
        assertNotNull(veryHigh)
        val body = veryHigh.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Expected overdue site age in body, got: $body", body.contains("Site is 2.6 d old."))

        // Redrawing active alarms (e.g. changing swipe snooze) preserves the overdue supply note.
        repo.setSwipeSnoozeMinutes(2)
        val redrawn = shadowOf(nm).getNotification(StatusNotifier.ID_VERY_HIGH)
        val redrawnBody = redrawn.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Expected overdue site age after redraw, got: $redrawnBody", redrawnBody.contains("Site is 2.6 d old."))

        now += 60_000L
        repo.onSupplyChanged(setOf(SupplyKind.SITE, SupplyKind.INSULIN), now = now)
        assertEquals(now, repo.state.value.supplies.changedAt[SupplyKind.SITE])
        assertEquals(now, repo.state.value.supplies.changedAt[SupplyKind.INSULIN])
        assertEquals(
            "Site & insulin",
            repo.state.value.events.last { it.type == EventType.CHANGED }.detail,
        )
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_VERY_HIGH))
    }

    @Test fun `Auto mode Off alerts immediately, Attempting alerts after 15 min, On clears it`() {
        var now = 1_700_000_000_000L
        val repo = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })

        post(repo, now, "6.5", "Attempting")
        assertNull(repo.state.value.autoModeIssue)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        now += AutoModeAlert.ATTEMPTING_DELAY_MILLIS
        post(repo, now, "6.7", "Attempting")
        assertEquals(AutoModeIssue.ATTEMPTING, repo.state.value.autoModeIssue)
        assertNotNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        now += 60_000L
        post(repo, now, "6.8", "On")
        assertNull(repo.state.value.autoModeIssue)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        now += 60_000L
        post(repo, now, "7.0", "Off")
        assertEquals(AutoModeIssue.OFF, repo.state.value.autoModeIssue)
        val offNotif = shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE)
        assertNotNull(offNotif)
        assertEquals(StatusNotifier.STALE_MILLIS, offNotif.timeoutAfter)

        now += 60_000L
        post(repo, now, "7.1", "Attempting")
        assertNull(repo.state.value.autoModeIssue)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))
    }

    @Test fun `Auto mode timing persists across repository recreation`() {
        var now = 1_700_000_000_000L
        val repo1 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        post(repo1, now, "6.5", "Attempting")
        assertNull(repo1.state.value.autoModeIssue)

        // Simulate process recreation 15 min later: Attempting timer continues from original start.
        now += AutoModeAlert.ATTEMPTING_DELAY_MILLIS
        val repo2 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        post(repo2, now, "6.7", "Attempting")
        assertEquals(AutoModeIssue.ATTEMPTING, repo2.state.value.autoModeIssue)
        assertNotNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        // Transitioning ATTEMPTING -> OFF within 30 min quietly replaces the showing notification title.
        now += 2 * 60_000L
        post(repo2, now, "6.7", "Off")
        assertEquals(AutoModeIssue.OFF, repo2.state.value.autoModeIssue)
        val refreshed = shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE)
        assertNotNull(refreshed)
        assertEquals("Auto mode is off", refreshed.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())

        // Switching to Follower mode cancels the Primary Auto mode notification.
        repo2.setFollowerMode(follower = true, personName = "Alex", clearReadings = false)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        // Recreating in Primary mode 3 min later: 30-min repeat guard still holds (no new sound).
        now += 3 * 60_000L
        val repo3 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        post(repo3, now, "6.8", "Off")
        assertEquals(AutoModeIssue.OFF, repo3.state.value.autoModeIssue)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))
    }

    @Test fun `Auto mode repeat guard does not start when notification permission is denied`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var now = 1_700_000_000_000L
        val repo = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })

        post(repo, now, "7.0", "Off")
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))

        // Grant permission 1 min later: next Off report alerts immediately instead of waiting 30 min.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        now += 60_000L
        post(repo, now, "7.1", "Off")
        assertNotNull(shadowOf(nm).getNotification(StatusNotifier.ID_AUTO_MODE))
    }

    @Test fun `HomeScreen shows Auto mode warning when fresh and hides it when stale`() {
        var openedCamaps = 0
        var openedTreat = 0
        val state = Samples.rising().copy(
            autoModeTime = Samples.NOW - 60_000L,
            autoModeIssue = AutoModeIssue.OFF,
            supplies = SupplyState(
                changedAt = mapOf(SupplyKind.SITE to Samples.NOW - 62 * SupplyTracker.HOUR_MILLIS),
            ),
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = state,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = { openedCamaps++ },
                    onMeal = {},
                    onTreat = { openedTreat++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        compose.onNodeWithText("Auto mode is off").assertIsDisplayed()
        compose.onNodeWithText("Open CamAPS FX").performScrollTo().performClick()
        compose.onNodeWithText("Time to change?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Site is 2.6 d old").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Log change").performScrollTo().performClick()

        assertEquals(1, openedCamaps)
        assertEquals(1, openedTreat)
    }

    @Test fun `HomeScreen hides Auto mode warning when autoModeTime is stale even if statusTime is fresh`() {
        val state = Samples.rising().copy(
            statusTime = Samples.NOW - 60_000L,
            autoModeTime = Samples.NOW - 20 * 60_000L,
            autoModeIssue = AutoModeIssue.OFF,
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = state,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        compose.onNodeWithText("Auto mode is off").assertDoesNotExist()
    }

    @Test fun `glucose-only notification does not refresh autoModeTime and Wait 1-min expiry still re-alerts after setting raised to 5 min`() {
        var now = 1_700_000_000_000L
        val repo = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })

        // Auto mode Off recorded at t0.
        post(repo, now, "16.0", "Off")
        val offTime = now
        assertEquals(offTime, repo.state.value.autoModeTime)

        // Glucose-only notification 5 min later updates statusTime but NOT autoModeTime.
        now += 5 * 60_000L
        val glucoseOnlyDump = NotificationDump(
            postTime = now,
            packageName = "com.camdiab.fx_alert.mmoll",
            channelId = "my_diabetes_info",
            viewTexts = listOf("CamAPS FX", "16.1", "mmol/L"),
            extrasTexts = emptyList(),
            images = emptyList(),
        )
        repo.onCamapsNotification(glucoseOnlyDump, CamapsParser.parse(glucoseOnlyDump.viewTexts))
        assertEquals(now, repo.state.value.statusTime)
        assertEquals(offTime, repo.state.value.autoModeTime)

        // Press Wait with 1-min snooze, then change swipe-snooze setting to 5 min: 1-min Wait still re-alerts.
        repo.setSwipeSnoozeMinutes(1)
        repo.onAlertWait(StatusNotifier.ID_VERY_HIGH, now)
        assertNull(shadowOf(nm).getNotification(StatusNotifier.ID_VERY_HIGH))
        repo.setSwipeSnoozeMinutes(5)
        now += 60_000L
        repo.onSwipeSnoozeExpired(StatusNotifier.ID_VERY_HIGH, now)
        assertNotNull(shadowOf(nm).getNotification(StatusNotifier.ID_VERY_HIGH))
    }
}
