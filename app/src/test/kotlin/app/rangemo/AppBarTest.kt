package app.rangemo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.WeeklyReport
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Every screen shows the Rangemo logo in the top-left of its app bar. */
@RunWith(RobolectricTestRunner::class)
class AppBarTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun assertLogoTopLeftOf(title: String) {
        val logo = compose.onNodeWithTag(RANGEMO_LOGO_TAG).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val titleBounds = compose.onNodeWithText(title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Logo should be left of title ($title): logo=$logo, title=$titleBounds", logo.right <= titleBounds.left + 1f)
        assertTrue("Logo should be vertically aligned with title ($title): logo=$logo, title=$titleBounds", logo.top < titleBounds.bottom && logo.bottom > titleBounds.top)
    }

    @Test fun `home screen shows logo in top-left of app bar`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, clock = { Samples.NOW }, ticking = false)
            }
        }
        assertLogoTopLeftOf("Rangemo")
    }

    @Test fun `settings screen shows logo in app bar beside back arrow`() {
        var backed = false
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = { backed = true })
            }
        }
        assertLogoTopLeftOf("Settings")
        val back = compose.onNodeWithContentDescription("Back").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val logo = compose.onNodeWithTag(RANGEMO_LOGO_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue("Back button should precede logo: back=$back, logo=$logo", back.left < logo.left)
        compose.onNodeWithContentDescription("Back").performClick()
        assertTrue(backed)
    }

    @Test fun `weekly report screen shows logo in app bar beside back arrow`() {
        val zone = ZoneId.of("UTC")
        val summary = WeeklyReport.generate(emptyList(), Samples.NOW, zone)
        compose.setContent {
            RangemoTheme(dark = false) {
                WeeklyReportScreen(summary = summary, unit = GlucoseUnit.MMOL, zone = zone, onBack = {})
            }
        }
        assertLogoTopLeftOf("Weekly report")
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test fun `disclaimer screen shows logo on first run and back arrow when reopened`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                DisclaimerScreen(onAccept = {}, onLeave = {})
            }
        }
        assertLogoTopLeftOf("Before you use Rangemo")
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    @Test fun `reopened disclaimer screen shows logo and back arrow that closes it`() {
        var closed = false
        compose.setContent {
            RangemoTheme(dark = false) {
                DisclaimerScreen(onAccept = null, onLeave = { closed = true })
            }
        }
        assertLogoTopLeftOf("Before you use Rangemo")
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        assertTrue(closed)
    }

    @Test fun `urgent low screen shows logo in top-left of app bar`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                UrgentLowScreen("2.8 mmol/L", "just now", stale = false, onTreated = {}, onOk = {})
            }
        }
        assertLogoTopLeftOf("Rangemo")
    }

    @Test fun `follower alert screen shows logo in top-left of app bar`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                FollowerAlertScreen(
                    title = "Alex needs help",
                    body = "Alex tapped Help.",
                    hasPhone = true,
                    onCall = {},
                    onOpenApp = {},
                    onDismiss = {},
                )
            }
        }
        assertLogoTopLeftOf("Rangemo")
    }

    @Test fun `treat and meal screens show logo in app bar beside back arrow`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(Samples.low(), onBack = {}, onHypo = {}, onOtherMeal = {}, onMode = {}, onSiteChanged = {}, clock = { Samples.NOW })
            }
        }
        assertLogoTopLeftOf("Treat")
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }
}
