package app.rangemo

import android.app.Application
import android.content.ComponentName
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.rangemo.core.CamapsParser
import app.rangemo.core.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TreatActivityTest {
    @get:Rule val compose = createAndroidComposeRule<TreatActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun `Change site confirmation records CHANGED event and finishes`() {
        compose.onNodeWithText("Change site").performScrollTo().performClick()
        compose.onNodeWithText("Changed").performClick()
        assertTrue(app.repository.state.value.events.any { it.type == EventType.CHANGED })
        assertTrue(compose.activity.isFinishing)
    }

    @Test fun `Help records HELP_REQUESTED and opens dialer`() {
        compose.onNodeWithText("Help").performScrollTo().performClick()
        assertTrue(app.repository.state.value.events.any { it.type == EventType.HELP })
        assertTrue(compose.activity.isFinishing)
    }

    @Test fun `Back finishes TreatActivity`() {
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        assertTrue(compose.activity.isFinishing)
    }

    @Test fun `intent factory targets TreatActivity and carries cancelId`() {
        val intent = TreatActivity.intent(app, StatusNotifier.ID_LOW)
        assertEquals(ComponentName(app, TreatActivity::class.java), intent.component)
        assertEquals(StatusNotifier.ID_LOW, intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0))
    }

    @Test fun `TreatActivity uses singleTask with a dedicated affinity so it replaces instead of stacking`() {
        val pm = app.packageManager
        val treatInfo = pm.getActivityInfo(ComponentName(app, TreatActivity::class.java), 0)
        val mainInfo = pm.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, treatInfo.launchMode)
        assertTrue(!treatInfo.taskAffinity.isNullOrBlank())
        assertTrue(treatInfo.taskAffinity != mainInfo.taskAffinity)
    }

    @Test fun `Wait broadcast snoozes Urgent low, Low, Very high and Stuck high even when swipe snooze is off`() {
        app.repository.setSwipeSnoozeMinutes(0)
        UrgentLowAckReceiver().onReceive(
            app,
            android.content.Intent(app, UrgentLowAckReceiver::class.java)
                .setAction(UrgentLowAckReceiver.ACTION_WAIT)
                .putExtra(UrgentLowAckReceiver.EXTRA_NOTIFICATION_ID, StatusNotifier.ID_URGENT),
        )
        assertTrue(UrgentLowAck.snoozedAt(app) != null)
        UrgentLowAckReceiver().onReceive(
            app,
            android.content.Intent(app, UrgentLowAckReceiver::class.java)
                .setAction(UrgentLowAckReceiver.ACTION_WAIT)
                .putExtra(UrgentLowAckReceiver.EXTRA_NOTIFICATION_ID, StatusNotifier.ID_LOW),
        )
        assertTrue(LowAck.snoozedAt(app) != null)
        UrgentLowAckReceiver().onReceive(
            app,
            android.content.Intent(app, UrgentLowAckReceiver::class.java)
                .setAction(UrgentLowAckReceiver.ACTION_WAIT)
                .putExtra(UrgentLowAckReceiver.EXTRA_NOTIFICATION_ID, StatusNotifier.ID_VERY_HIGH),
        )
        assertTrue(VeryHighAck.snoozedAt(app) != null)
        UrgentLowAckReceiver().onReceive(
            app,
            android.content.Intent(app, UrgentLowAckReceiver::class.java)
                .setAction(UrgentLowAckReceiver.ACTION_WAIT)
                .putExtra(UrgentLowAckReceiver.EXTRA_NOTIFICATION_ID, StatusNotifier.ID_HIGH),
        )
        assertTrue(HighAck.buttonSnoozedAt(app) != null)
        val expected = 5 * 60_000L
        assertEquals(expected, SwipeSnooze.effectiveMillis(app, StatusNotifier.ID_URGENT, 0))
        assertEquals(expected, SwipeSnooze.effectiveMillis(app, StatusNotifier.ID_LOW, 0))
        assertEquals(expected, SwipeSnooze.effectiveMillis(app, StatusNotifier.ID_VERY_HIGH, 0))
    }

    @Test fun `opening Treat silences active alarm notification immediately`() {
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        nm.notify(
            StatusNotifier.ID_LOW,
            android.app.Notification.Builder(app, StatusNotifier.CHANNEL_LOW)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Low")
                .build(),
        )
        assertTrue(shadowOf(nm).getNotification(StatusNotifier.ID_LOW) != null)

        val controller = org.robolectric.Robolectric.buildActivity(
            TreatActivity::class.java,
            TreatActivity.intent(app, StatusNotifier.ID_LOW),
        ).setup()
        assertEquals(null, shadowOf(nm).getNotification(StatusNotifier.ID_LOW))
        assertEquals(
            StatusNotifier.ID_LOW,
            controller.get().intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0),
        )
        controller.pause().stop().destroy()
    }

    @Test fun `onNewIntent refreshes cancelId and silences active alert`() {
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val controller = org.robolectric.Robolectric.buildActivity(TreatActivity::class.java).setup()
        nm.notify(
            StatusNotifier.ID_HIGH,
            android.app.Notification.Builder(app, StatusNotifier.CHANNEL_HIGH)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("High")
                .build(),
        )
        assertTrue(shadowOf(nm).getNotification(StatusNotifier.ID_HIGH) != null)

        controller.newIntent(TreatActivity.intent(app, StatusNotifier.ID_HIGH))
        assertEquals(null, shadowOf(nm).getNotification(StatusNotifier.ID_HIGH))
        assertEquals(
            StatusNotifier.ID_HIGH,
            controller.get().intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0),
        )
        controller.pause().stop().destroy()
    }

    @Test fun `tapping Read pump info asks for CamAPS FX shortcuts permission when off`() {
        compose.onNodeWithText("Read").performScrollTo().performClick()
        compose.onNodeWithText("CamAPS FX shortcuts").assertIsDisplayed()
        compose.onNodeWithText("Agree").assertIsDisplayed()
        compose.onNodeWithText("No thanks").performClick()
    }

    @Test fun `return from pump info preserves cancelId on intent and across recreation`() {
        val controller = org.robolectric.Robolectric.buildActivity(
            TreatActivity::class.java,
            TreatActivity.intent(app, StatusNotifier.ID_HIGH),
        ).setup()
        controller.newIntent(TreatActivity.intent(app, skipAutoReadInfo = true))
        assertEquals(
            StatusNotifier.ID_HIGH,
            controller.get().intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0),
        )
        controller.configurationChange()
        assertEquals(
            StatusNotifier.ID_HIGH,
            controller.get().intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0),
        )
        controller.pause().stop().destroy()
    }

    @Test fun `Wait is hidden when no alarm is active and reading is in range`() {
        compose.onNodeWithText("Wait").assertDoesNotExist()
    }

    @Test fun `Wait snoozes low reading and finishes TreatActivity`() {
        val dump = NotificationDump.of(app, camapsPost(app, "3.5", System.currentTimeMillis()))
        app.repository.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        compose.onNodeWithText("Wait").performScrollTo().performClick()
        assertTrue(LowAck.snoozedAt(app) != null)
        assertTrue(compose.activity.isFinishing)
    }

    @Test fun `Wait snoozes out-of-range high reading and finishes TreatActivity`() {
        val dump = NotificationDump.of(app, camapsPost(app, "11.5", System.currentTimeMillis()))
        app.repository.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        compose.onNodeWithText("Wait").performScrollTo().performClick()
        assertTrue(HighAck.buttonSnoozedAt(app) != null)
        assertTrue(compose.activity.isFinishing)
    }

    @Test fun `Wait snoozes escalated Urgent low if reading drops while Treat is open`() {
        val lowDump = NotificationDump.of(app, camapsPost(app, "3.5", System.currentTimeMillis()))
        app.repository.onCamapsNotification(lowDump, CamapsParser.parse(lowDump.viewTexts))
        val urgentDump = NotificationDump.of(app, camapsPost(app, "2.7", System.currentTimeMillis()))
        app.repository.onCamapsNotification(urgentDump, CamapsParser.parse(urgentDump.viewTexts))
        compose.onNodeWithText("Wait").performScrollTo().performClick()
        assertTrue(UrgentLowAck.snoozedAt(app) != null)
        assertTrue(compose.activity.isFinishing)
    }
}
