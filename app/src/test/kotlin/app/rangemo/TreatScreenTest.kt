package app.rangemo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.AddMealKind
import app.rangemo.core.CamapsGoal
import app.rangemo.core.CamapsMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TreatScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun `TreatScreen highlights Low and wires hypo, Ease-off, Boost, Changed site, Wait, Help and Back`() {
        val hypos = mutableListOf<Int?>()
        val modes = mutableListOf<CamapsGoal.Mode>()
        var siteChanges = 0
        var waits = 0
        var helps = 0
        var backs = 0

        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(
                    state = Samples.low(),
                    onBack = { backs++ },
                    onHypo = { hypos += it },
                    onOtherMeal = {},
                    onMode = { modes += it },
                    onSiteChanged = { siteChanges++ },
                    onWait = { waits++ },
                    onHelp = { helps++ },
                    clock = { Samples.NOW },
                )
            }
        }

        compose.onNodeWithText("Suggested · Low").assertIsDisplayed()
        compose.onNodeWithText("10 g").performScrollTo().performClick()
        compose.onNodeWithText("15 g").performScrollTo().performClick()
        compose.onNodeWithText("Other").performScrollTo().performClick()
        compose.onNodeWithText("Ease-off").performScrollTo().performClick()
        compose.onNodeWithText("Boost").performScrollTo().performClick()
        compose.onNodeWithText("Change site").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, siteChanges)
        compose.onNodeWithText("Change site").performScrollTo().performClick()
        compose.onNodeWithText("Changed").performClick()
        compose.onNodeWithText("Wait 15 min").performScrollTo().performClick()
        compose.onNodeWithText("Help").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(listOf(10, 15, null), hypos)
        assertEquals(listOf(CamapsGoal.EASE_OFF, CamapsGoal.BOOST), modes)
        assertEquals(1, siteChanges)
        assertEquals(1, waits)
        assertEquals(1, helps)
        assertEquals(1, backs)
    }

    @Test fun `TreatScreen highlights High and swaps Boost for Bolus when Boost is active`() {
        var otherMeals = 0
        val highState = Samples.rising().copy(
            readings = listOf(app.rangemo.core.Reading(Samples.NOW - 60_000L, 12.6)),
            activeMode = ActiveCamapsMode(CamapsMode.BOOST, Samples.NOW + 60 * MINUTE),
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(
                    state = highState,
                    onBack = {},
                    onHypo = {},
                    onOtherMeal = { otherMeals++ },
                    onMode = {},
                    onSiteChanged = {},
                    clock = { Samples.NOW },
                )
            }
        }

        compose.onNodeWithText("Suggested · High").assertIsDisplayed()
        compose.onNodeWithText("Bolus").performScrollTo().performClick()
        assertEquals(1, otherMeals)
    }

    @Test fun `MealScreen wires Meal bolus presets, Other, Slow or fatty, Snack and Back`() {
        val meals = mutableListOf<Int>()
        val addMeals = mutableListOf<AddMealKind>()
        var otherMeals = 0
        var backs = 0

        compose.setContent {
            RangemoTheme(dark = false) {
                MealScreen(
                    state = Samples.rising(),
                    onBack = { backs++ },
                    onMeal = { meals += it },
                    onOtherMeal = { otherMeals++ },
                    onAddMeal = { addMeals += it },
                    clock = { Samples.NOW },
                )
            }
        }

        compose.onNodeWithText("Meal bolus").assertIsDisplayed()
        compose.onNodeWithText("20 g").performScrollTo().performClick()
        compose.onNodeWithText("30 g").performScrollTo().performClick()
        compose.onNodeWithText("40 g").performScrollTo().performClick()
        compose.onNodeWithText("Other").performScrollTo().performClick()
        compose.onNodeWithText("Slow / fatty").performScrollTo().performClick()
        compose.onNodeWithText("Snack").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(listOf(20, 30, 40), meals)
        assertEquals(1, otherMeals)
        assertEquals(listOf(AddMealKind.SLOW, AddMealKind.SNACK), addMeals)
        assertEquals(1, backs)
    }

    @Test fun `TreatScreen shows supply ages and wires Site, Insulin, Site + Insulin and Sensor buttons`() {
        val changed = mutableListOf<Set<app.rangemo.core.SupplyKind>>()
        val state = Samples.low().copy(
            supplies = app.rangemo.core.SupplyState(
                changedAt = mapOf(
                    app.rangemo.core.SupplyKind.SITE to Samples.NOW - 62 * 3_600_000L,
                    app.rangemo.core.SupplyKind.INSULIN to Samples.NOW - 14 * 3_600_000L,
                ),
            ),
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(
                    state = state,
                    onBack = {},
                    onHypo = {},
                    onOtherMeal = {},
                    onMode = {},
                    onSiteChanged = {},
                    onSupplyChanged = { changed += it },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        compose.onNodeWithText("2.6 d").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("14 h").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Not set").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Site + Insulin").performScrollTo().performClick()
        compose.onNode(
            androidx.compose.ui.test.hasText("Sensor") and androidx.compose.ui.test.hasClickAction(),
        ).performScrollTo().performClick()

        assertEquals(
            listOf(
                setOf(app.rangemo.core.SupplyKind.SITE, app.rangemo.core.SupplyKind.INSULIN),
                setOf(app.rangemo.core.SupplyKind.SENSOR),
            ),
            changed,
        )
    }
}
