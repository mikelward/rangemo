package app.rangemo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FontSizeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun load() = FontSizePrefs.load(app)

    @After fun reset() {
        FontSizePrefs.setScale(app, DEFAULT_TEXT_SCALE)
        FontSizePrefs.setPinch(app, true)
    }

    @Test fun `the text size is kept, and every screen draws at it`() {
        FontSizePrefs.setScale(app, 1.3f)
        FontSizePrefs.load(app)
        assertEquals(1.3f, FontSizePrefs.settings.value.scale, 1e-6f)
        var fontScale = 0f
        compose.setContent { RangemoTheme(fontSize = rememberRangemoFontSize()) { fontScale = LocalDensity.current.fontScale } }
        compose.waitForIdle()
        assertEquals(1.3f, fontScale, 1e-6f)
    }

    @Test fun `Settings opens the text size, steps it a percent a tap and switches the pinch off`() {
        compose.setContent {
            RangemoTheme(fontSize = rememberRangemoFontSize()) { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}) }
        }
        compose.onNodeWithText("Text size").performScrollTo().performClick()
        compose.onNodeWithTag(TEXT_SIZE_LARGER_TAG).performClick()
        assertEquals(1.01f, FontSizePrefs.settings.value.scale, 1e-6f)
        compose.onNodeWithTag(TEXT_SIZE_SMALLER_TAG).performClick()
        compose.onNodeWithTag(TEXT_SIZE_SMALLER_TAG).performClick()
        assertEquals(0.99f, FontSizePrefs.settings.value.scale, 1e-6f)
        compose.onNodeWithText("Pinch to change").performScrollTo().performClick()
        assertFalse(FontSizePrefs.settings.value.pinchEnabled)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("99% · pinch off").performScrollTo()
    }

    @Test fun `a stored size out of range comes back within it`() {
        app.getSharedPreferences("text_size", 0).edit().putFloat("scale", 9f).apply()
        FontSizePrefs.load(app)
        assertEquals(com.mikelward.androidzoom.MAX_FONT_SCALE, FontSizePrefs.settings.value.scale, 1e-6f)
        assertEquals(1.16f, stepFontScale(1.153f, 1), 1e-6f)
    }
}
