package app.rangemo

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import app.rangemo.core.GlucoseUnit
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On a short screen (a small phone in landscape), every dialog's last line can be scrolled to. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w640dp-h240dp-land")
class DialogScrollTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun scrollsTo(text: String, dialog: @Composable () -> Unit) {
        compose.setContent { RangemoTheme(dark = false) { dialog() } }
        compose.onNodeWithText(text, substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun shortcuts() = scrollsTo("allow restricted settings") {
        ShortcutsDialog(on = false, onOpenSettings = {}, onOpenAppInfo = {}, onDismiss = {})
    }

    @Test fun about() = scrollsTo("kotlinx.coroutines") {
        AboutDialog(version = "1.0", onSourceCode = {}, onDismiss = {})
    }

    @Test fun mealReminder() = scrollsTo("Restaurant arrival") {
        MealReminderDialog(
            rules = listOf(app.rangemo.core.MealReminder.defaultRule()),
            onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
            onDeleteRule = {}, onAddRule = {}, onDismiss = {},
        )
    }

    @Test fun calendarDisclosure() = scrollsTo("never sends them anywhere") {
        CalendarDisclosureDialog(onContinue = {}, onDismiss = {})
    }

    @Test fun restaurantDisclosure() = scrollsTo("never sent") {
        RestaurantDisclosureDialog(onContinue = {}, onDismiss = {})
    }

    @Test fun units() = scrollsTo(GlucoseUnit.entries.last().label) {
        UnitsDialog(unit = GlucoseUnit.MMOL, onPick = {}, onDismiss = {})
    }

    @Test fun weeklyReport() = scrollsTo("Change") {
        WeeklyReportDialog(
            on = true,
            day = java.time.DayOfWeek.SATURDAY,
            time = "11:00",
            onToggle = {},
            onPickDay = {},
            onPickTime = {},
            onDismiss = {},
        )
    }

    @Test fun shareWithFollower() = scrollsTo("Stop & revoke") {
        ShareWithFollowerDialog(
            state = PrimarySharingUiState(
                enabled = true,
                relayUrl = "https://rangemo-relay.example.workers.dev",
                inviteUri = "rangemo://follow#v=1&url=https%3A%2F%2Frelay.example&ch=abc&rt=def&k=ghi",
                familyPhone = "+1 555-0100",
                lastUploadAt = 1_700_000_000_000L,
            ),
            onStart = { _, _ -> null },
            onSetPaused = {},
            onSavePhone = {},
            onCopyInvite = {},
            onShareInvite = {},
            onStopAndRevoke = {},
            onDismiss = {},
            clock = { 1_700_000_060_000L },
        )
    }

    @Test fun appMode() = scrollsTo("Follow someone") {
        AppModeDialog(mode = AppMode.PRIMARY, onSelectPrimary = {}, onSelectFollower = {}, onDismiss = {})
    }

    @Test fun followerConnection() = scrollsTo("Stop following") {
        FollowerConnectionDialog(
            state = FollowerUiState(
                mode = AppMode.FOLLOWER,
                paired = true,
                personName = "Alex",
                patientPhone = "+1 555-0100",
                relayUrl = "https://rangemo-relay.example.workers.dev",
                lastSuccessAt = 1_700_000_000_000L,
            ),
            onPair = { _, _, _ -> null },
            onSaveDetails = { _, _ -> },
            onStopFollowing = {},
            onDismiss = {},
            clock = { 1_700_000_060_000L },
        )
    }

    @Test fun followerAlerts() = scrollsTo("Stuck high") {
        FollowerAlertsDialog(
            config = app.rangemo.core.FollowerAlertConfig(),
            onChange = {},
            onDismiss = {},
        )
    }
}
