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
import app.rangemo.core.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TreatActivityTest {
    @get:Rule val compose = createAndroidComposeRule<TreatActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun `Changed site records CHANGED event and finishes`() {
        compose.onNodeWithText("Changed site").performScrollTo().performClick()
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
    }
}
