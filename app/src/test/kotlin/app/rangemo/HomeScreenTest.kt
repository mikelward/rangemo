package app.rangemo

import app.rangemo.core.CamapsGoal
import app.rangemo.core.GlucoseUnit
import android.app.NotificationManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HomeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val meals = mutableListOf<Int>()
    private var opened = 0
    private var listenerAsked = 0
    private var notificationsAsked = 0

    private var minimizeAsked = 0
    private var bugReports = 0
    private var latestAsked = 0
    private var issuesAsked = 0
    private var disclaimerShown = 0
    private var shortcutsSettings = 0
    private var appInfo = 0

    private fun show(
        state: GlucoseState,
        listener: Boolean = true,
        notifications: Boolean = true,
        now: Long = Samples.NOW,
        shortcuts: Boolean = false,
    ) {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = state,
                    listenerAllowed = listener,
                    notificationsAllowed = notifications,
                    onAllowListener = { listenerAsked++ },
                    onAllowNotifications = { notificationsAsked++ },
                    onOpenCamaps = { opened++ },
                    onMeal = { meals += it },
                    onMinimizeCamaps = { minimizeAsked++ },
                    onReportBug = { bugReports++ },
                    onGetLatest = { latestAsked++ },
                    onKnownIssues = { issuesAsked++ },
                    onShowDisclaimer = { disclaimerShown++ },
                    onOpenAppInfo = { appInfo++ },
                    shortcutsOn = shortcuts,
                    onOpenShortcutsSettings = { shortcutsSettings++ },
                    clock = { now },
                    ticking = false,
                )
            }
        }
    }

    @Test fun `Treat and Meal buttons invoke their callbacks`() {
        var treats = 0
        var mealScreens = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    onTreat = { treats++ },
                    onMealScreen = { mealScreens++ },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Treat").performScrollTo().performClick()
        compose.onNodeWithText("Meal").performScrollTo().performClick()
        assertEquals(1, treats)
        assertEquals(1, mealScreens)
    }

    @Test fun `Treat opens CamAPS FX by default`() {
        show(Samples.rising())
        compose.onNodeWithText("Treat").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test fun `shows value, arrow and rate`() {
        show(Samples.rising())
        compose.onNodeWithText("9.4").assertIsDisplayed()
        compose.onNodeWithContentDescription("Rising").assertIsDisplayed()
        compose.onNodeWithText("Rising · +0.12 mmol/L/min").assertIsDisplayed()
        compose.onNodeWithText("Auto mode on").assertIsDisplayed()
    }

    @Test fun `shows active Boost chip with remaining time`() {
        val active = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, Samples.NOW + 84 * MINUTE)
        show(Samples.rising().copy(activeMode = active))
        compose.onNodeWithText("Auto mode on").assertIsDisplayed()
        compose.onNodeWithText("Boost · 1 h 24 min left").assertIsDisplayed()
    }

    @Test fun `hides Boost chip once expired`() {
        val expired = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, Samples.NOW)
        show(Samples.rising().copy(activeMode = expired), now = Samples.NOW)
        compose.onNodeWithText("Auto mode on").assertIsDisplayed()
        compose.onNodeWithText("Boost ·", substring = true).assertDoesNotExist()
    }

    @Test fun `asks for access it lacks`() {
        show(GlucoseState(), listener = false, notifications = false)
        compose.onNodeWithText("Following someone instead?").assertIsDisplayed()
        compose.onNodeWithText("Allow notification access").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Allow notifications").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Waiting for CamAPS FX. In CamAPS FX's notification settings, turn on My diabetes info.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun `old readings say so`() {
        show(Samples.rising(), now = Samples.NOW + 20 * MINUTE)
        compose.onNodeWithText("No new reading from CamAPS FX for over 10 minutes.").performScrollTo().assertIsDisplayed()
    }

    @Test fun `an old Auto mode report says how old it is`() {
        show(Samples.rising(), now = Samples.NOW + 20 * MINUTE)
        compose.onNodeWithText("Auto mode on, 20 minutes ago").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test fun `suggests minimizing CamAPS FX until it is`() {
        show(Samples.rising().copy(camapsChannelId = "info", camapsChannelImportance = NotificationManager.IMPORTANCE_LOW))
        compose.onNodeWithText("Open settings").performClick()
        assertEquals(1, minimizeAsked)
    }

    @Test fun `no suggestion once CamAPS FX is minimized`() {
        show(Samples.rising().copy(camapsChannelId = "info", camapsChannelImportance = NotificationManager.IMPORTANCE_MIN))
        compose.onNodeWithText("Open settings").assertDoesNotExist()
    }

    @Test fun `the menu offers the latest version and the disclaimer`() {
        show(Samples.rising())
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Get latest version").performClick()
        assertEquals(1, latestAsked)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Known issues").performClick()
        assertEquals(1, issuesAsked)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Disclaimer").performClick()
        assertEquals(1, disclaimerShown)
    }

    @Test fun `an available update badges the overflow button and Get latest version`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    onGetLatest = { latestAsked++ },
                    updateAvailable = true,
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithContentDescription("More options, update available").performClick()
        compose.onNodeWithContentDescription("Update available").assertIsDisplayed()
        compose.onNodeWithText("Get latest version").performClick()
        assertEquals(1, latestAsked)
    }

    @Test fun `Get latest version is hidden when onGetLatest is null`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    onGetLatest = null,
                    updateAvailable = false,
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Get latest version").assertDoesNotExist()
        compose.onNodeWithText("Settings").assertIsDisplayed()
    }

    private fun settings(shortcuts: Boolean = false) = compose.setContent {
        RangemoTheme(dark = false) {
            SettingsScreen(
                GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}, shortcutsOn = shortcuts,
                onOpenShortcutsSettings = { shortcutsSettings++ }, onOpenAppInfo = { appInfo++ },
            )
        }
    }

    @Test fun `CamAPS FX shortcuts explains itself before opening settings`() {
        settings()
        compose.onNode(
            androidx.compose.ui.test.hasText("CamAPS FX shortcuts") and androidx.compose.ui.test.hasText("Off"),
        ).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("CamAPS FX shortcuts").performScrollTo().performClick()
        compose.onNodeWithText("Rangemo never delivers insulin", substring = true).assertIsDisplayed()
        compose.onNodeWithText("They're off", substring = true).assertIsDisplayed()
        // Play's Accessibility API policy: say what it reads and where that goes, then ask.
        compose.onNodeWithText("Boost and Ease-off timers, confirmed bolus amounts, and pump info", substring = true).assertIsDisplayed()
        compose.onNodeWithText("stay on your phone unless you share them with a follower or export them", substring = true).assertIsDisplayed()
        compose.onNodeWithText("App info").performClick()
        assertEquals(1, appInfo)

        compose.onNodeWithText("CamAPS FX shortcuts").performScrollTo().performClick()
        compose.onNodeWithText("No thanks").performClick()
        assertEquals(0, shortcutsSettings)
        compose.onNodeWithText("Agree").assertDoesNotExist()

        compose.onNodeWithText("CamAPS FX shortcuts").performScrollTo().performClick()
        compose.onNodeWithText("Agree").performClick()
        assertEquals(1, shortcutsSettings)
        compose.onNodeWithText("Agree").assertDoesNotExist()
    }

    @Test fun `CamAPS FX shortcuts says when it's on`() {
        settings(shortcuts = true)
        compose.onNodeWithText("On").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("CamAPS FX shortcuts").performScrollTo().performClick()
        compose.onNodeWithText("They're on.").assertIsDisplayed()
        compose.onNodeWithText("App info").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("They're on.").assertDoesNotExist()
    }

    @Test fun `silenced alerts say so and open their settings`() {
        var opened = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    alertsSilenced = true, onOpenAlertSettings = { opened++ }, ticking = false,
                )
            }
        }
        compose.onNodeWithText("Alerts are silenced").assertIsDisplayed()
        compose.onNodeWithText("Open settings").performClick()
        assertEquals(1, opened)
    }

    @Test fun `About shows the version and the licence`() {
        var source = 0
        var privacy = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {}, version = "48+abc", onSourceCode = { source++ },
                    onPrivacyPolicy = { privacy++ }, ticking = false,
                )
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("About").performClick()
        compose.onNodeWithText("Version 48+abc").assertIsDisplayed()
        compose.onNodeWithText("Source code").performClick()
        assertEquals(1, source)
        compose.onNodeWithText("Privacy policy").performClick()
        assertEquals(1, privacy)
        compose.onNodeWithText("Licence").performClick()
        compose.onNodeWithText("Apache License 2.0").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Version 48+abc").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Version 48+abc").assertDoesNotExist()
    }

    @Test fun `suggests CamAPS FX shortcuts until set up or dismissed`() {
        var dismissed = 0
        var other = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    suggestShortcuts = true, onDismissShortcuts = { dismissed++ }, onOtherMeal = { other++ }, ticking = false,
                )
            }
        }
        compose.onNodeWithText("Go straight to CamAPS FX's screens").assertIsDisplayed()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, dismissed)
        // The home screen shows the disclosure, not just Settings (Play's Accessibility API policy).
        compose.onNodeWithText("Set up").performClick()
        compose.onNodeWithText("Agree").assertIsDisplayed()
        compose.onNodeWithText("No thanks").performClick()
        compose.onNodeWithText("Meal").performScrollTo().performClick()
        assertEquals(1, other)
    }

    @Test fun `asks to let urgent lows fill the screen`() {
        var asked = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, fullScreenAllowed = false, onAllowFullScreen = { asked++ }, ticking = false)
            }
        }
        compose.onNodeWithText("Let urgent lows fill the screen").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        assertEquals(1, asked)
    }

    @Test fun `Meal reminder edits rules, days of week, adds and deletes`() {
        val rule = app.rangemo.core.MealReminder.defaultRule()
        val toggles = mutableListOf<Boolean>()
        val daysToggled = mutableListOf<java.time.DayOfWeek>()
        val deleted = mutableListOf<Long>()
        val calendar = mutableListOf<Boolean>()
        var picks = 0
        var added = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL, onSetUnit = {}, onBack = {},
                    mealReminderRules = listOf(rule),
                    onToggleMealRule = { _, on -> toggles += on },
                    onPickMealRuleTime = { picks++ },
                    onToggleMealRuleDay = { _, day -> daysToggled += day },
                    onDeleteMealRule = { deleted += it.id },
                    onAddMealRule = { added++ },
                    onCalendarMealsOn = { calendar += it },
                )
            }
        }
        compose.onNodeWithText("At 18:00").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Meal reminder").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remind at 18:00").performClick()
        assertEquals(listOf(false), toggles)
        compose.onNodeWithText("18:00").performClick()
        assertEquals(1, picks)
        compose.onNodeWithContentDescription("Monday").performClick()
        assertEquals(listOf(java.time.DayOfWeek.MONDAY), daysToggled)
        compose.onNodeWithContentDescription("Remove reminder 18:00").performClick()
        assertEquals(listOf(rule.id), deleted)
        compose.onNodeWithText("Add reminder").performScrollTo().performClick()
        assertEquals(1, added)
        // Calendar access is asked for only after saying why (Play's Health apps policy).
        compose.onNodeWithText("Calendar meals").performScrollTo().performClick()
        compose.onNodeWithText("never sends them anywhere", substring = true).assertIsDisplayed()
        assertEquals(emptyList<Boolean>(), calendar)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<Boolean>(), calendar)
        compose.onNodeWithText("Calendar meals").performScrollTo().performClick()
        compose.onNodeWithText("Continue").performClick()
        assertEquals(listOf(true), calendar)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Add reminder").assertDoesNotExist()
    }

    @Test fun `the Play build's Meal reminder has no restaurant arrival`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}, restaurantAvailable = false)
            }
        }
        compose.onNodeWithText("Meal reminder").performScrollTo().performClick()
        compose.onNodeWithText("Calendar meals").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Restaurant arrival").assertDoesNotExist()
    }

    @Test fun `Calendar meals skips the disclosure once calendar access is allowed`() {
        val calendar = mutableListOf<Boolean>()
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL, onSetUnit = {}, onBack = {},
                    calendarAllowed = true,
                    onCalendarMealsOn = { calendar += it },
                )
            }
        }
        compose.onNodeWithText("Meal reminder").performScrollTo().performClick()
        compose.onNodeWithText("Calendar meals").performScrollTo().performClick()
        assertEquals(listOf(true), calendar)
        compose.onNodeWithText("Calendar for meals").assertDoesNotExist()
    }

    @Test fun `Meal reminder offers on-time reminders until they're allowed`() {
        var allowed = 0
        val onTime = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            RangemoTheme(dark = false) {
                MealReminderDialog(
                    rules = listOf(app.rangemo.core.MealReminder.defaultRule()),
                    onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
                    onDeleteRule = {}, onAddRule = {}, onDismiss = {},
                    onTime = onTime.value, onAllowOnTime = { allowed++ },
                )
            }
        }
        compose.onNodeWithText("up to an hour late", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Allow").performScrollTo().performClick()
        assertEquals(1, allowed)
        onTime.value = true
        compose.onNodeWithText("On time").assertDoesNotExist()
    }

    @Test fun `Settings summarizes meal reminder rules and calendar meals`() {
        val rules = androidx.compose.runtime.mutableStateOf<List<app.rangemo.core.MealReminderRule>>(emptyList())
        val calendar = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL, onSetUnit = {}, onBack = {},
                    mealReminderRules = rules.value, calendarMealsOn = calendar.value,
                )
            }
        }
        compose.onNodeWithText("Calendar meals").performScrollTo().assertIsDisplayed()

        rules.value = listOf(
            app.rangemo.core.MealReminderRule(
                1L,
                java.time.LocalTime.of(12, 30),
                setOf(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.WEDNESDAY),
            ),
        )
        calendar.value = false
        compose.onNodeWithText("At 12:30, Mon, Wed").performScrollTo().assertIsDisplayed()

        rules.value = listOf(
            app.rangemo.core.MealReminder.defaultRule(),
            app.rangemo.core.MealReminderRule(2L, java.time.LocalTime.of(12, 30)),
        )
        calendar.value = true
        compose.onNodeWithText("2 scheduled · Calendar meals").performScrollTo().assertIsDisplayed()
    }

    @Test fun `Settings picks mmol per L or mg per dL, and Back returns`() {
        val picked = mutableListOf<GlucoseUnit>()
        var back = 0
        compose.setContent {
            RangemoTheme(dark = false) { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = { picked += it }, onBack = { back++ }) }
        }
        compose.onNodeWithText("Units").performClick()
        compose.onNodeWithText("mg/dL").performClick()
        assertEquals(listOf(GlucoseUnit.MGDL), picked)
        compose.onNodeWithText("mg/dL").assertDoesNotExist()
        compose.onNodeWithText("Units").performClick()
        compose.onNodeWithText("Close").performClick()
        assertEquals(listOf(GlucoseUnit.MGDL), picked)
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }

    @Test fun `the menu opens Settings`() {
        var settings = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, onSettings = { settings++ }, ticking = false)
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        listOf("Units", "Meal reminder", "CamAPS FX shortcuts").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Settings").performClick()
        assertEquals(1, settings)
    }

    @Test fun `mg per dL shows on the home screen`() {
        show(Samples.rising().copy(unit = GlucoseUnit.MGDL))
        compose.onNodeWithText("169").assertIsDisplayed()
        compose.onNodeWithText("+2.2 mg/dL/min", substring = true).assertIsDisplayed()
        compose.onNodeWithText("mg/dL · ", substring = true).assertIsDisplayed()
    }

    @Test fun `Report a bug asks for a report`() {
        show(Samples.rising())
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Report a bug").performClick()
        assertEquals(1, bugReports)
    }

    @Test fun `a bound shows its sign`() {
        show(Samples.belowSensor())
        compose.onNodeWithText("<2.2").assertIsDisplayed()
    }

    @Test fun `a reading under a minute old is just now`() {
        show(Samples.rising())
        compose.onNodeWithText("mmol/L · just now").assertIsDisplayed()
    }

    @Test fun `no trend until enough readings`() {
        show(Samples.single())
        compose.onNodeWithContentDescription("No trend yet").assertIsDisplayed()
        compose.onNodeWithText("Trend after 5 min of readings").assertIsDisplayed()
    }

    @Test fun `notification details open and copy`() {
        show(Samples.rising())
        compose.onNodeWithText("Show CamAPS FX notification").performScrollTo().performClick()
        compose.onNodeWithContentDescription("CamAPS FX notification contents").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Copy").performScrollTo().performClick()
        val clip = compose.activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals(Samples.dump.describe(), clip.getItemAt(0).text)
        compose.onNodeWithText("Hide CamAPS FX notification").performScrollTo().performClick()
        compose.onNodeWithText("Show CamAPS FX notification").assertIsDisplayed()
    }

    @Test fun `multiple reliability issues collapse at the top without hiding the reading`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    urgentLowSilenced = true,
                    alarmVolumeMuted = true,
                    exactAlarmsAllowed = false,
                    batteryUnrestricted = false,
                    unusedAppRestrictionsDisabled = false,
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("5 alert & reliability issues").assertIsDisplayed()
        compose.onNodeWithText("9.4").assertIsDisplayed()
        compose.onNodeWithText("Urgent low settings").assertDoesNotExist()
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Urgent low settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("App settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Hide").performScrollTo().performClick()
        compose.onNodeWithText("Urgent low settings").assertDoesNotExist()
    }

    @Test fun `a single reliability issue shows directly at the top`() {
        var opened = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    batteryUnrestricted = false,
                    onOpenBatterySettings = { opened++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Keep Rangemo running").assertIsDisplayed()
        compose.onNodeWithText("9.4").assertIsDisplayed()
        compose.onNodeWithText("Battery settings").performClick()
        assertEquals(1, opened)
    }

    @Test fun `two non-urgent reliability issues show their titles without a more suffix`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    exactAlarmsAllowed = false,
                    batteryUnrestricted = false,
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("2 reliability settings to check").assertIsDisplayed()
        compose.onNodeWithText("Allow exact alarms · Keep Rangemo running").assertIsDisplayed()
    }

    @Test fun `silenced low channel shows in reliability banner and opens settings`() {
        var opened = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    lowSilenced = true,
                    onOpenLowSettings = { opened++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Low alarm is silenced").assertIsDisplayed()
        compose.onNodeWithText("Low settings").performClick()
        assertEquals(1, opened)
    }

    @Test fun `low reading offers Treated and shows snooze note after tapping`() {
        var treated = 0
        val treatments = androidx.compose.runtime.mutableStateOf<List<Long>>(emptyList())
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.low().copy(treatments = treatments.value), true, true, {}, {}, {}, {},
                    onTreated = {
                        treated++
                        treatments.value = listOf(Samples.NOW)
                    },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Treated low").assertIsDisplayed().performClick()
        assertEquals(1, treated)
        compose.onNodeWithText("Treated just now · alerts snoozed for 15 min").assertIsDisplayed()
        compose.onNodeWithText("Treated again").performClick()
        assertEquals(2, treated)
        treatments.value = listOf(Samples.NOW - 3 * MINUTE)
        compose.onNodeWithText("Treated 3 min ago · alerts snoozed for 15 min").assertIsDisplayed()
    }

    @Test fun `treated says the configured low snooze`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.low().copy(treatments = listOf(Samples.NOW), lowConfig = app.rangemo.core.LowAlertConfig(snoozeMinutes = 10)),
                    true, true, {}, {}, {}, {},
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Treated just now · alerts snoozed for 10 min").assertIsDisplayed()
    }

    @Test fun `silenced very high channel shows in reliability banner and opens settings`() {
        var opened = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    Samples.rising(), true, true, {}, {}, {}, {},
                    veryHighSilenced = true,
                    onOpenVeryHighSettings = { opened++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Very high alarm is silenced").assertIsDisplayed()
        compose.onNodeWithText("Very high settings").performClick()
        assertEquals(1, opened)
    }

    @Test fun `High alerts dialog adjusts thresholds, duration and resets to defaults`() {
        val config = androidx.compose.runtime.mutableStateOf(app.rangemo.core.HighAlertConfig())
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    highAlertConfig = config.value,
                    onSetHighAlertConfig = { config.value = it },
                )
            }
        }
        compose.onNodeWithText("Above 11.1 for 60 min · Very high 15.0+").assertIsDisplayed()
        compose.onNodeWithText("High alerts").performClick()
        compose.onNodeWithText("Reset").assertDoesNotExist()

        compose.onNodeWithContentDescription("Raise stuck high threshold").performScrollTo().performClick()
        assertEquals(11.6, config.value.stuckHighMmol, 1e-6)
        compose.onNodeWithContentDescription("Lower stuck high threshold").performScrollTo().performClick()
        assertEquals(11.1, config.value.stuckHighMmol, 1e-6)

        compose.onAllNodesWithText("90 min")[0].performScrollTo().performClick()
        assertEquals(90, config.value.stuckHighMinutes)
        compose.onNodeWithText("180 min").performScrollTo().performClick()
        assertEquals(180, config.value.helpAfterMinutes)
        compose.onAllNodesWithText("30 min")[1].performScrollTo().performClick()
        assertEquals(30, config.value.snoozeMinutes)

        compose.onNodeWithContentDescription("Raise very high threshold").performScrollTo().performClick()
        assertEquals(15.5, config.value.veryHighMmol, 1e-6)
        compose.onNodeWithContentDescription("Lower very high threshold").performScrollTo().performClick()
        assertEquals(15.0, config.value.veryHighMmol, 1e-6)

        compose.onNodeWithText("Reset").assertIsDisplayed().performClick()
        assertEquals(app.rangemo.core.HighAlertConfig(), config.value)
        compose.onNodeWithText("Reset").assertDoesNotExist()

        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Stuck high").assertDoesNotExist()
    }

    @Test fun `Low alerts dialog adjusts thresholds and resets to defaults`() {
        val config = androidx.compose.runtime.mutableStateOf(app.rangemo.core.LowAlertConfig())
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    lowAlertConfig = config.value,
                    onSetLowAlertConfig = { config.value = it },
                )
            }
        }
        compose.onNodeWithText("Below 3.9 · Urgent below 3.0").assertIsDisplayed()
        compose.onNodeWithText("Low alerts").performClick()
        compose.onNodeWithText("Reset").assertDoesNotExist()

        compose.onNodeWithContentDescription("Raise low threshold").performScrollTo().performClick()
        assertEquals(4.0, config.value.lowMmol, 1e-6)
        compose.onNodeWithContentDescription("Lower low threshold").performScrollTo().performClick()
        assertEquals(3.9, config.value.lowMmol, 1e-6)

        compose.onNodeWithContentDescription("Raise urgent low threshold").performScrollTo().performClick()
        assertEquals(3.1, config.value.urgentLowMmol, 1e-6)
        compose.onNodeWithContentDescription("Lower urgent low threshold").performScrollTo().performClick()
        assertEquals(3.0, config.value.urgentLowMmol, 1e-6)
        compose.onNodeWithContentDescription("Lower urgent low threshold").performScrollTo().performClick()
        assertEquals(2.9, config.value.urgentLowMmol, 1e-6)
        compose.onNodeWithText("20 min").performScrollTo().performClick()
        assertEquals(20, config.value.snoozeMinutes)

        compose.onNodeWithText("Reset").assertIsDisplayed().performClick()
        assertEquals(app.rangemo.core.LowAlertConfig(), config.value)
        compose.onNodeWithText("Reset").assertDoesNotExist()

        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Urgent low").assertDoesNotExist()
    }

    @Test fun `Swipe to snooze dialog picks 0 (Off) through 5 min`() {
        val minutes = androidx.compose.runtime.mutableIntStateOf(app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES)
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    swipeSnoozeMinutes = minutes.intValue,
                    onSetSwipeSnoozeMinutes = { minutes.intValue = it },
                )
            }
        }
        compose.onNodeWithText("Swipe to snooze").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("5 min").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Swipe to snooze").performClick()
        compose.onAllNodesWithText("Off").onLast().performScrollTo().performClick()
        assertEquals(0, minutes.intValue)
        compose.onNodeWithText("3 min").performScrollTo().performClick()
        assertEquals(3, minutes.intValue)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("3 min").performScrollTo().assertIsDisplayed()
    }

    @Test fun `Alert messages dialog edits, saves, and resets custom notification prompts`() {
        val saved = androidx.compose.runtime.mutableStateOf(app.rangemo.core.AlertMessages())
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    alertMessages = saved.value,
                    onSetAlertMessages = { saved.value = it },
                )
            }
        }
        compose.onNodeWithText("Alert messages").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Default").assertIsDisplayed()
        compose.onNodeWithText("Alert messages").performClick()

        compose.onNodeWithText("1st high alert").performScrollTo().performTextInput("Check cannula")
        compose.onNodeWithText("2nd high alert").performScrollTo().performTextInput("Change tubing and insulin")
        compose.onNodeWithText("Very high").performScrollTo().performTextInput("Check ketones now!")
        compose.onNodeWithText("Low").performScrollTo().performTextInput("Eat 4 tabs")
        compose.onNodeWithText("Urgent low").performScrollTo().performTextInput("Juice box now")
        compose.onNodeWithText("Save").performClick()

        assertEquals(
            app.rangemo.core.AlertMessages(
                firstHigh = "Check cannula",
                secondHigh = "Change tubing and insulin",
                veryHigh = "Check ketones now!",
                low = "Eat 4 tabs",
                urgentLow = "Juice box now",
            ),
            saved.value,
        )
        compose.onNodeWithText("5 custom").assertIsDisplayed()

        // Reopen and reset to defaults.
        compose.onNodeWithText("Alert messages").performScrollTo().performClick()
        compose.onNodeWithText("Reset to defaults").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(app.rangemo.core.AlertMessages(), saved.value)
        compose.onNodeWithText("Default").assertIsDisplayed()
    }

    @Test fun `custom low threshold offers Treated on HomeScreen above 3_9`() {
        val readings = listOf(app.rangemo.core.Reading(Samples.NOW, 4.2))
        show(GlucoseState(readings = readings, lowConfig = app.rangemo.core.LowAlertConfig(lowMmol = 4.5, urgentLowMmol = 3.0)))
        compose.onNodeWithText("Treated low").assertIsDisplayed()
    }

    @Test fun `CamAPS FX alerts dialog shows explicit safety warning and opens notification or app settings`() {
        var notifications = 0
        var appOpened = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    onOpenCamapsNotifications = { notifications++ },
                    onOpenCamaps = { appOpened++ },
                )
            }
        }
        compose.onNodeWithText("CamAPS FX alerts").performScrollTo().performClick()
        compose.onNodeWithText("Keep CamAPS FX and sensor alarms on", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Remember to restore settings", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("CamAPS FX notification settings").performScrollTo().performClick()
        assertEquals(1, notifications)
        compose.onNodeWithText("Open CamAPS FX").performScrollTo().performClick()
        assertEquals(1, appOpened)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("CamAPS FX notification settings").assertDoesNotExist()
    }

    @Test fun `Follower HomeScreen allows dismissing single reliability and full-screen prompts while keeping relay failures`() {
        var dismissedFullScreen = 0
        var dismissedReliability = 0
        val failingFollower = FollowerUiState(
            mode = AppMode.FOLLOWER,
            paired = true,
            personName = "Alex",
            consecutiveNetworkFailures = FollowerUiState.FAILURE_WARNING_THRESHOLD,
            lastError = "offline",
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = Samples.rising().copy(followerMode = true, followingName = "Alex"),
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    fullScreenAllowed = false,
                    batteryUnrestricted = false,
                    followerState = failingFollower,
                    onDismissFollowerFullScreen = { dismissedFullScreen++ },
                    onDismissFollowerReliability = { dismissedReliability++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Can't reach sharing relay").assertExists()
        compose.onNodeWithText("Let urgent lows fill the screen").assertExists()
        compose.onNodeWithText("Keep Rangemo running").assertExists()
        // Dismiss both full-screen and single-issue reliability card; relay failure stays.
        compose.onAllNodesWithText("Not now")[0].performScrollTo().performClick()
        compose.onAllNodesWithText("Not now")[1].performScrollTo().performClick()
        assertEquals(1, dismissedFullScreen)
        assertEquals(1, dismissedReliability)
    }
}
