package app.rangemo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.EventType
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.KetoneConfig
import app.rangemo.core.KetoneLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KetonesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun `recordKetones logs EventType KETONES and setKetoneConfig persists across recreation`() {
        var now = 1_700_000_000_000L
        val repo1 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        repo1.setKetoneConfig(KetoneConfig(cautionMmol = 0.8, urgentMmol = 2.0))
        assertEquals(KetoneLevel.NORMAL, repo1.recordKetones(0.7, now))
        assertEquals(KetoneLevel.CAUTION, repo1.recordKetones(0.8, now + 60_000L))
        assertEquals(KetoneLevel.URGENT, repo1.recordKetones(2.1, now + 120_000L))

        val ketoneEvents = repo1.state.value.events.filter { it.type == EventType.KETONES }
        assertEquals(listOf("0.7 mmol/L", "0.8 mmol/L", "2.1 mmol/L"), ketoneEvents.map { it.detail })

        val repo2 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        assertEquals(KetoneConfig(0.8, 2.0), repo2.state.value.ketoneConfig)
    }

    @Test fun `TreatScreen Test ketones dialog records normal, caution, and urgent with Help`() {
        val recorded = mutableListOf<Double>()
        var helps = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(
                    state = Samples.rising(),
                    onBack = {},
                    onHypo = {},
                    onOtherMeal = {},
                    onMode = {},
                    onSiteChanged = {},
                    onKetones = { recorded += it },
                    onHelp = { helps++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        // Normal reading records and dismisses.
        compose.onNodeWithText("Test ketones").performScrollTo().performClick()
        compose.onNodeWithText("Ketones (mmol/L)").performTextInput("0.3")
        compose.onNodeWithText("Record").performClick()
        assertEquals(listOf(0.3), recorded)
        compose.onNodeWithText("Ketones (mmol/L)").assertDoesNotExist()

        // Caution reading shows guidance, age, and Done.
        compose.onNodeWithText("Test ketones").performScrollTo().performClick()
        compose.onNodeWithText("Ketones (mmol/L)").performTextInput("0.9")
        compose.onNodeWithText("Record").performClick()
        compose.onNodeWithText("Ketones: 0.9 mmol/L").assertIsDisplayed()
        compose.onNodeWithText("Recorded ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()

        // Urgent reading shows guidance and one-tap Help button.
        compose.onNodeWithText("Test ketones").performScrollTo().performClick()
        compose.onNodeWithText("Ketones (mmol/L)").performTextInput("1.8")
        compose.onNodeWithText("Record").performClick()
        compose.onNodeWithText("Ketones: 1.8 mmol/L").assertIsDisplayed()
        val helpButtons = compose.onAllNodesWithText("Help")
        helpButtons[helpButtons.fetchSemanticsNodes().lastIndex].performClick()

        assertEquals(listOf(0.3, 0.9, 1.8), recorded)
        assertEquals(1, helps)
    }

    @Test fun `SettingsScreen Ketones dialog steps thresholds and resets to defaults`() {
        var config by mutableStateOf(KetoneConfig())
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    ketoneConfig = config,
                    onSetKetoneConfig = { config = it },
                )
            }
        }

        compose.onNodeWithText("Ketones").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Raise ketone caution threshold").performClick()
        compose.onNodeWithContentDescription("Raise ketone urgent threshold").performClick()
        assertEquals(KetoneConfig(0.7, 1.6), config)

        compose.onNodeWithText("Reset").performClick()
        assertEquals(KetoneConfig(), config)
        compose.onNodeWithText("Close").performClick()
        assertTrue(config == KetoneConfig())
    }
}
