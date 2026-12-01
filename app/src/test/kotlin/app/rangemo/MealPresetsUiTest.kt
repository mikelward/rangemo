package app.rangemo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.MealPresets
import app.rangemo.widget.WidgetContent
import app.rangemo.widget.WidgetModel
import java.text.SimpleDateFormat
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MealPresetsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun `setMealPresets persists across recreation and updates launcher shortcuts`() {
        val now = 1_700_000_000_000L
        val repo1 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        assertEquals(MealPresets(listOf(20, 30, 40)), repo1.state.value.mealPresets)

        repo1.setMealPresets(MealPresets(listOf(50, 15, 25)))
        assertEquals(MealPresets(listOf(15, 25, 50)), repo1.state.value.mealPresets)

        val shortcuts = ShortcutManagerCompat.getDynamicShortcuts(app).sortedBy { it.rank }
        assertEquals(listOf("15 g", "25 g", "50 g", "Boost"), shortcuts.map { it.shortLabel.toString() })
        assertEquals("rangemo://widget/meal/50", shortcuts[2].intent.dataString)

        val repo2 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        assertEquals(MealPresets(listOf(15, 25, 50)), repo2.state.value.mealPresets)
    }

    @Test fun `SettingsScreen Meal bolus presets dialog validates, saves sorted presets, and resets`() {
        var presets by mutableStateOf(MealPresets())
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    mealPresets = presets,
                    onSetMealPresets = { presets = it },
                )
            }
        }

        compose.onNodeWithText("20 g · 30 g · 40 g").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Meal bolus presets").performScrollTo().performClick()

        // Duplicate amount disables Save and shows validation error.
        compose.onNodeWithText("Preset 2 (g)").performScrollTo().performTextReplacement("20")
        compose.onNodeWithText("Amounts must be different.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Out-of-range amount disables Save and shows range error.
        compose.onNodeWithText("Preset 2 (g)").performScrollTo().performTextReplacement("300")
        compose.onNodeWithText("Enter whole numbers from 1 to 250 g.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Valid unsorted amounts save sorted ascending.
        compose.onNodeWithText("Preset 1 (g)").performScrollTo().performTextReplacement("55")
        compose.onNodeWithText("Preset 2 (g)").performScrollTo().performTextReplacement("15")
        compose.onNodeWithText("Preset 3 (g)").performScrollTo().performTextReplacement("35")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(MealPresets(listOf(15, 35, 55)), presets)
        compose.onNodeWithText("15 g · 35 g · 55 g").performScrollTo().assertIsDisplayed()

        // Reset to defaults restores 20, 30, 40.
        compose.onNodeWithText("Meal bolus presets").performScrollTo().performClick()
        compose.onNodeWithText("Reset to defaults").performScrollTo().performClick()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(MealPresets(listOf(20, 30, 40)), presets)
    }

    @Test fun `MealScreen renders custom meal bolus presets and dispatches tapped grams`() {
        val tapped = mutableListOf<Int>()
        val state = Samples.rising().copy(mealPresets = MealPresets(listOf(15, 25, 50)))
        compose.setContent {
            RangemoTheme(dark = false) {
                MealScreen(
                    state = state,
                    onBack = {},
                    onMeal = { tapped += it },
                    onOtherMeal = {},
                    onAddMeal = {},
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        compose.onNodeWithText("15 g").performScrollTo().performClick()
        compose.onNodeWithText("25 g").performScrollTo().performClick()
        compose.onNodeWithText("50 g").performScrollTo().performClick()
        assertEquals(listOf(15, 25, 50), tapped)
    }

    @Test fun `WidgetContent renders custom meal bolus presets`() = runGlanceAppWidgetUnitTest {
        setContext(app)
        setAppWidgetSize(DpSize(320.dp, 420.dp))
        val state = Samples.rising().copy(mealPresets = MealPresets(listOf(15, 25, 50)))
        val model = WidgetModel.of(state, true, Samples.NOW, SimpleDateFormat("HH:mm"))
        provideComposable { GlanceTheme { WidgetContent(model, Samples.NOW) } }
        listOf("15 g", "25 g", "50 g", "Other").forEach { onNode(hasText(it)).assertExists() }
    }
}
