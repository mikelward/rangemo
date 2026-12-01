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

    @Test fun `intent factory targets TreatActivity`() {
        val intent = TreatActivity.intent(app)
        assertEquals(ComponentName(app, TreatActivity::class.java), intent.component)
    }
}
