package app.rangemo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pinch
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.TextScale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TextSizeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun reset() = TextSize.set(app, 1f)

    @Test fun `the text size is kept and multiplies Android's font size on every screen`() {
        TextSize.set(app, 1.3f)
        TextSize.load(app)
        assertEquals(1.3f, TextSize.scale)
        var fontScale = 0f
        compose.setContent { RangemoTheme { fontScale = LocalDensity.current.fontScale } }
        compose.waitForIdle()
        assertEquals(1.3f, fontScale, 1e-6f)
    }

    @Test fun `Settings shows the text size and changes it`() {
        compose.setContent { RangemoTheme { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}) } }
        compose.onNodeWithText("Text size").performScrollTo().performClick()
        compose.onNodeWithText("150%").performClick()
        assertEquals(1.5f, TextSize.scale)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("150%").performScrollTo()
    }

    @Test fun `a pinch over several frames keeps going as the text grows, and is kept`() {
        compose.setContent {
            RangemoTheme(pinchToResize = true) {
                Box(Modifier.fillMaxSize().testTag("screen")) { Text("9.4") }
            }
        }
        val node = compose.onNodeWithTag("screen")
        node.performTouchInput {
            down(0, center + Offset(-50f, 0f))
            down(1, center + Offset(50f, 0f))
        }
        // Each step redraws at the new size before the fingers move again.
        for (step in 1..4) {
            node.performTouchInput {
                moveTo(0, center + Offset(-50f - 25f * step, 0f))
                moveTo(1, center + Offset(50f + 25f * step, 0f))
            }
            compose.waitForIdle()
        }
        assertTrue(TextSize.scale > 2.5f / 1.5f) // the last move still counted: 200 px / 100 px
        node.performTouchInput {
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(2f, TextSize.scale)
        TextSize.load(app)
        assertEquals(2f, TextSize.scale)
    }

    @Test fun `spreading two fingers makes text bigger and lands on a step`() {
        compose.setContent {
            RangemoTheme(pinchToResize = true) {
                Box(Modifier.fillMaxSize().testTag("screen")) { Text("9.4") }
            }
        }
        compose.onNodeWithTag("screen").performTouchInput {
            pinch(
                start0 = center + Offset(-50f, 0f), end0 = center + Offset(-150f, 0f),
                start1 = center + Offset(50f, 0f), end1 = center + Offset(150f, 0f),
            )
        }
        compose.waitForIdle()
        assertTrue(TextSize.scale > 1f)
        assertTrue(TextSize.scale in TextScale.STEPS)
    }
}
