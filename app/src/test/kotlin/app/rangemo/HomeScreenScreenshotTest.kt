package app.rangemo

import app.rangemo.core.GlucoseUnit
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home screen in each state it can be in, light and dark. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeScreenScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun home(state: GlucoseState, listener: Boolean = true, notifications: Boolean = true, now: Long = Samples.NOW): @Composable () -> Unit = {
        HomeScreen(state, listener, notifications, {}, {}, {}, {}, clock = { now }, ticking = false, zone = java.time.ZoneOffset.UTC, is24Hour = true)
    }

    @Test fun rising() = both("home-rising") { home(Samples.rising()) }
    @Test fun boost() = both("home-boost") {
        home(
            Samples.rising().copy(
                activeMode = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, Samples.NOW + 84 * MINUTE),
            ),
        )
    }
    @Test fun risingMgdl() = both("home-rising-mgdl") { home(Samples.rising().copy(unit = GlucoseUnit.MGDL)) }
    @Test fun fallingFast() = both("home-falling-fast") { home(Samples.fallingFast()) }
    @Test fun stale() = both("home-stale") { home(Samples.rising(), now = Samples.NOW + 20 * MINUTE) }
    @Test fun belowSensor() = both("home-below-sensor") { home(Samples.belowSensor()) }
    @Test fun minimizeCamaps() = both("home-minimize-camaps") {
        home(Samples.rising().copy(camapsChannelId = "info", camapsChannelImportance = android.app.NotificationManager.IMPORTANCE_LOW))
    }
    @Test fun disclaimer() = both("disclaimer") { { DisclaimerScreen(onAccept = {}, onLeave = {}) } }
    @Test fun alertsSilenced() = both("home-alerts-silenced") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, alertsSilenced = true, clock = { Samples.NOW }, ticking = false, zone = java.time.ZoneOffset.UTC, is24Hour = true) }
    }
    @Test fun treated() = both("home-treated") {
        home(Samples.rising().copy(treatments = listOf(Samples.NOW - 60 * MINUTE)))
    }
    @Test fun low() = both("home-low") { home(Samples.low()) }
    @Test fun treatLow() = both("treat-low") {
        { TreatScreen(Samples.low(), onBack = {}, onHypo = {}, onOtherMeal = {}, onMode = {}, onSiteChanged = {}, onWait = {}, clock = { Samples.NOW }, ticking = false) }
    }
    @Test fun treatHigh() = both("treat-high") {
        {
            TreatScreen(
                Samples.rising().copy(readings = listOf(app.rangemo.core.Reading(Samples.NOW - MINUTE, 12.6))),
                onBack = {}, onHypo = {}, onOtherMeal = {}, onMode = {}, onSiteChanged = {}, onWait = {}, waitMinutes = 60,
                clock = { Samples.NOW }, ticking = false,
            )
        }
    }
    @Test fun meal() = both("meal") {
        { MealScreen(Samples.rising(), onBack = {}, onMeal = {}, onOtherMeal = {}, onAddMeal = {}, clock = { Samples.NOW }, ticking = false) }
    }
    @Test fun urgentLow() = both("urgent-low") { { UrgentLowScreen("2.8 mmol/L", "just now", stale = false, onTreated = {}, onOk = {}) } }
    @Test fun urgentLowSoon() = both("urgent-low-soon") {
        { UrgentLowScreen("3.5 mmol/L", "just now", stale = false, onTreated = {}, onOk = {}, minutesUntilUrgent = 8) }
    }
    @Test fun urgentLowStale() = both("urgent-low-stale") { { UrgentLowScreen("2.8 mmol/L", "12 min ago", stale = true, onTreated = {}, onOk = {}) } }
    @Test fun fullScreenCard() = both("home-full-screen") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, fullScreenAllowed = false, clock = { Samples.NOW }, ticking = false, zone = java.time.ZoneOffset.UTC, is24Hour = true) }
    }
    @Test fun reliabilityCards() = both("home-reliability") {
        {
            HomeScreen(
                Samples.rising(), true, true, {}, {}, {}, {},
                urgentLowSilenced = true,
                alarmVolumeMuted = true,
                exactAlarmsAllowed = false,
                batteryUnrestricted = false,
                unusedAppRestrictionsDisabled = false,
                clock = { Samples.NOW },
                ticking = false,
                zone = java.time.ZoneOffset.UTC,
                is24Hour = true,
            )
        }
    }
    @Test fun settings() = both("settings") { { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}) } }
    @Test fun settingsTextSize() = both("settings-text-size") {
        {
            com.mikelward.androidzoom.compose.ProvideFontSize(rememberRangemoFontSize()) {
                SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {})
            }
        }
    }
    @Test fun setup() = both("home-setup") { home(GlucoseState(), listener = false, notifications = false) }

    @Test fun aboutLight() = dialog("about", dark = false) { AboutDialog("48+abc1234", onSourceCode = {}, onDismiss = {}) }
    @Test fun aboutDark() = dialog("about", dark = true) { AboutDialog("48+abc1234", onSourceCode = {}, onDismiss = {}) }
    @Test fun suggestShortcuts() = both("home-suggest-shortcuts") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, suggestShortcuts = true, clock = { Samples.NOW }, ticking = false, zone = java.time.ZoneOffset.UTC, is24Hour = true) }
    }
    @Test fun updateAvailable() = both("home-update-available") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, updateAvailable = true, clock = { Samples.NOW }, ticking = false, zone = java.time.ZoneOffset.UTC, is24Hour = true) }
    }
    private val sampleMealRules = listOf(
        app.rangemo.core.MealReminder.defaultRule(),
        app.rangemo.core.MealReminderRule(
            id = 2L,
            time = java.time.LocalTime.of(12, 30),
            days = setOf(
                java.time.DayOfWeek.MONDAY,
                java.time.DayOfWeek.TUESDAY,
                java.time.DayOfWeek.WEDNESDAY,
                java.time.DayOfWeek.THURSDAY,
                java.time.DayOfWeek.FRIDAY,
            ),
        ),
    )

    @Test fun mealReminderLight() = dialog("meal-reminder", dark = false) {
        MealReminderDialog(
            rules = sampleMealRules,
            onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
            onDeleteRule = {}, onAddRule = {}, onDismiss = {},
        )
    }
    @Test fun mealReminderDark() = dialog("meal-reminder", dark = true) {
        MealReminderDialog(
            rules = sampleMealRules,
            onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
            onDeleteRule = {}, onAddRule = {}, onDismiss = {},
        )
    }
    @Test fun mealReminderRestaurantLight() = dialog("meal-reminder-restaurant", dark = false) {
        MealReminderDialog(
            rules = sampleMealRules,
            onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
            onDeleteRule = {}, onAddRule = {}, onDismiss = {},
            restaurantOn = true,
            restaurantSummary = "42 places cached nearby.",
            restaurantDwellMinutes = 15,
            ignoredRestaurantCount = 1,
        )
    }
    @Test fun mealReminderRestaurantDark() = dialog("meal-reminder-restaurant", dark = true) {
        MealReminderDialog(
            rules = sampleMealRules,
            onToggleRule = { _, _ -> }, onPickRuleTime = {}, onToggleRuleDay = { _, _ -> },
            onDeleteRule = {}, onAddRule = {}, onDismiss = {},
            restaurantOn = true,
            restaurantSummary = "42 places cached nearby.",
            restaurantDwellMinutes = 15,
            ignoredRestaurantCount = 1,
        )
    }
    @Test fun calendarDisclosureLight() = dialog("calendar-disclosure", dark = false) {
        CalendarDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun calendarDisclosureDark() = dialog("calendar-disclosure", dark = true) {
        CalendarDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun restaurantDisclosureLight() = dialog("restaurant-disclosure", dark = false) {
        RestaurantDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun restaurantDisclosureDark() = dialog("restaurant-disclosure", dark = true) {
        RestaurantDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun textSizeLight() = dialog("text-size", dark = false) {
        com.mikelward.androidzoom.compose.ProvideFontSize(rememberRangemoFontSize()) {
            TextSizeDialog(com.mikelward.androidzoom.compose.LocalFontSizeState.current!!, onDismiss = {})
        }
    }
    @Test fun textSizeDark() = dialog("text-size", dark = true) {
        com.mikelward.androidzoom.compose.ProvideFontSize(rememberRangemoFontSize()) {
            TextSizeDialog(com.mikelward.androidzoom.compose.LocalFontSizeState.current!!, onDismiss = {})
        }
    }
    @Test fun unitsLight() = dialog("units", dark = false) {
        UnitsDialog(GlucoseUnit.MMOL, onPick = {}, onDismiss = {})
    }
    @Test fun unitsDark() = dialog("units", dark = true) {
        UnitsDialog(GlucoseUnit.MMOL, onPick = {}, onDismiss = {})
    }
    @Test fun lowAlertsDialogLight() = dialog("low-alerts-dialog", dark = false) {
        LowAlertsDialog(
            config = app.rangemo.core.LowAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun lowAlertsDialogDark() = dialog("low-alerts-dialog", dark = true) {
        LowAlertsDialog(
            config = app.rangemo.core.LowAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun highAlertsDialogLight() = dialog("high-alerts-dialog", dark = false) {
        HighAlertsDialog(
            config = app.rangemo.core.HighAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun highAlertsDialogDark() = dialog("high-alerts-dialog", dark = true) {
        HighAlertsDialog(
            config = app.rangemo.core.HighAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun alertMessagesDialogLight() = dialog("alert-messages-dialog", dark = false) {
        AlertMessagesDialog(
            messages = app.rangemo.core.AlertMessages(
                firstHigh = "Check cannula and adhesive.",
            ),
            onSave = {},
            onDismiss = {},
        )
    }
    @Test fun alertMessagesDialogDark() = dialog("alert-messages-dialog", dark = true) {
        AlertMessagesDialog(
            messages = app.rangemo.core.AlertMessages(
                firstHigh = "Check cannula and adhesive.",
            ),
            onSave = {},
            onDismiss = {},
        )
    }
    @Test fun mealPresetsDialogLight() = dialog("meal-presets-dialog", dark = false) {
        MealPresetsDialog(
            presets = app.rangemo.core.MealPresets(),
            onSave = {},
            onDismiss = {},
        )
    }
    @Test fun mealPresetsDialogDark() = dialog("meal-presets-dialog", dark = true) {
        MealPresetsDialog(
            presets = app.rangemo.core.MealPresets(),
            onSave = {},
            onDismiss = {},
        )
    }
    @Test fun camapsAlertsDialogLight() = dialog("camaps-alerts-dialog", dark = false) {
        CamapsAlertsDialog(onOpenNotificationSettings = {}, onOpenCamaps = {}, onDismiss = {})
    }
    @Test fun camapsAlertsDialogDark() = dialog("camaps-alerts-dialog", dark = true) {
        CamapsAlertsDialog(onOpenNotificationSettings = {}, onOpenCamaps = {}, onDismiss = {})
    }
    @Test fun testAlertsDialogLight() = dialog("test-alerts-dialog", dark = false) {
        TestAlertsDialog(onTest = {}, onDismiss = {})
    }
    @Test fun testAlertsDialogDark() = dialog("test-alerts-dialog", dark = true) {
        TestAlertsDialog(onTest = {}, onDismiss = {})
    }
    private val sampleSharingState = PrimarySharingUiState(
        enabled = true,
        paused = false,
        relayUrl = "https://rangemo-relay.example.workers.dev",
        inviteUri = "rangemo://follow#v=1&url=https%3A%2F%2Frangemo-relay.example.workers.dev&ch=AbCdEfGh&rt=token&k=key",
        familyPhone = "+1 555-0100",
        lastUploadAt = Samples.NOW - 2 * MINUTE,
    )
    @Test fun shareWithFollowerDialogLight() = dialog("share-with-follower-dialog", dark = false) {
        ShareWithFollowerDialog(
            state = sampleSharingState,
            onStart = { _, _ -> null },
            onSetPaused = {},
            onSavePhone = {},
            onCopyInvite = {},
            onShareInvite = {},
            onStopAndRevoke = {},
            onDismiss = {},
            clock = { Samples.NOW },
        )
    }
    @Test fun shareWithFollowerDialogDark() = dialog("share-with-follower-dialog", dark = true) {
        ShareWithFollowerDialog(
            state = sampleSharingState,
            onStart = { _, _ -> null },
            onSetPaused = {},
            onSavePhone = {},
            onCopyInvite = {},
            onShareInvite = {},
            onStopAndRevoke = {},
            onDismiss = {},
            clock = { Samples.NOW },
        )
    }
    private val sampleFollowerState = FollowerUiState(
        mode = AppMode.FOLLOWER,
        paired = true,
        personName = "Alex",
        patientPhone = "+1 555-0100",
        relayUrl = "https://rangemo-relay.example.workers.dev",
        lastSuccessAt = Samples.NOW - 2 * MINUTE,
    )
    @Test fun followerHome() = both("home-follower") {
        {
            HomeScreen(
                state = Samples.rising().copy(
                    followerMode = true,
                    followingName = "Alex",
                    events = listOf(
                        app.rangemo.core.HistoryEvent(
                            Samples.NOW - 140 * MINUTE,
                            app.rangemo.core.EventType.EASE_OFF_STARTED,
                            app.rangemo.core.EventSource.CAMAPS,
                        ),
                        app.rangemo.core.HistoryEvent(
                            Samples.NOW - 85 * MINUTE,
                            app.rangemo.core.EventType.BOLUS_DELIVERED,
                            app.rangemo.core.EventSource.CAMAPS,
                            carbsGrams = 45.0,
                            bolusUnits = 3.6,
                        ),
                        app.rangemo.core.HistoryEvent(
                            Samples.NOW - 30 * MINUTE,
                            app.rangemo.core.EventType.BOOST_STARTED,
                            app.rangemo.core.EventSource.CAMAPS,
                        ),
                    ),
                ),
                listenerAllowed = false,
                notificationsAllowed = true,
                onAllowListener = {},
                onAllowNotifications = {},
                onOpenCamaps = {},
                onMeal = {},
                followerState = sampleFollowerState,
                clock = { Samples.NOW },
                ticking = false,
                zone = java.time.ZoneOffset.UTC,
                is24Hour = true,
            )
        }
    }
    @Test fun followerSettings() = both("settings-follower") {
        { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}, followerState = sampleFollowerState) }
    }
    @Test fun followerConnectionDialogLight() = dialog("follower-connection-dialog", dark = false) {
        FollowerConnectionDialog(
            state = sampleFollowerState,
            onPair = { _, _, _ -> null },
            onSaveDetails = { _, _ -> },
            onStopFollowing = {},
            onDismiss = {},
            clock = { Samples.NOW },
        )
    }
    @Test fun followerConnectionDialogDark() = dialog("follower-connection-dialog", dark = true) {
        FollowerConnectionDialog(
            state = sampleFollowerState,
            onPair = { _, _, _ -> null },
            onSaveDetails = { _, _ -> },
            onStopFollowing = {},
            onDismiss = {},
            clock = { Samples.NOW },
        )
    }
    @Test fun followerAlertsDialogLight() = dialog("follower-alerts-dialog", dark = false) {
        FollowerAlertsDialog(
            config = app.rangemo.core.FollowerAlertConfig(),
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun followerAlertsDialogDark() = dialog("follower-alerts-dialog", dark = true) {
        FollowerAlertsDialog(
            config = app.rangemo.core.FollowerAlertConfig(),
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun followerAlert() = both("follower-alert") {
        {
            FollowerAlertScreen(
                title = "Alex needs help",
                body = "Alex tapped Help. Latest: 2.7 mmol/L (1 min ago).",
                hasPhone = true,
                onCall = {},
                onOpenApp = {},
                onDismiss = {},
            )
        }
    }
    @Test fun weeklyReport() {
        val zone = java.time.ZoneId.of("UTC")
        val summary = Samples.weeklySummary()
        both("weekly-report") {
            { WeeklyReportScreen(summary = summary, unit = GlucoseUnit.MMOL, zone = zone, onShare = {}, onBack = {}) }
        }
    }
    @Test fun weeklyReportEmpty() {
        val zone = java.time.ZoneId.of("UTC")
        val end = java.time.ZonedDateTime.of(2026, 11, 28, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        val summary = app.rangemo.core.WeeklyReport.generate(emptyList(), end, zone)
        both("weekly-report-empty") {
            { WeeklyReportScreen(summary = summary, unit = GlucoseUnit.MMOL, zone = zone, onShare = {}, onBack = {}) }
        }
    }
    @Test fun eventHistory() {
        val zone = java.time.ZoneId.of("UTC")
        val now = Samples.HISTORY_NOW
        val readings = Samples.historyReadings()
        val events = Samples.historyEvents()
        both("event-history") {
            {
                EventHistoryScreen(
                    events = events,
                    readings = readings,
                    unit = GlucoseUnit.MMOL,
                    zone = zone,
                    now = now,
                    onBack = {},
                )
            }
        }
    }
    @Test fun eventHistoryEmpty() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        both("event-history-empty") {
            {
                EventHistoryScreen(
                    events = emptyList(),
                    readings = emptyList(),
                    unit = GlucoseUnit.MMOL,
                    zone = zone,
                    now = now,
                    onBack = {},
                )
            }
        }
    }
    @Test fun homeInsight() {
        val now = Samples.NOW
        val state = Samples.rising().copy(
            activeInsight = app.rangemo.core.TimelyInsight(
                kind = app.rangemo.core.TimelyInsightKind.MORNING_LOWS,
                severity = app.rangemo.core.WeeklyReport.IssueSeverity.MODERATE,
                title = "Morning lows",
                detail = "You had morning lows on Tue and Thu.",
                suggestion = "Discuss using Ease-off before activity or adjusting meal ratios with your diabetes care team.",
                detectedAt = now - 5 * MINUTE,
            ),
        )
        both("home-insight") {
            {
                HomeScreen(
                    state = state,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    clock = { now },
                    ticking = false,
                    zone = java.time.ZoneOffset.UTC,
                    is24Hour = true,
                )
            }
        }
    }
    @Test fun weeklyReportDialogLight() = dialog("weekly-report-dialog", dark = false) {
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
    @Test fun weeklyReportDialogDark() = dialog("weekly-report-dialog", dark = true) {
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

    /** A dialog has its own window, so each theme gets its own activity. */
    private fun dialog(name: String, dark: Boolean, content: @Composable () -> Unit) {
        compose.activity.setContent { RangemoTheme(dark = dark) { content() } }
        compose.onNode(androidx.compose.ui.test.isDialog())
            .captureRoboImage("src/test/snapshots/images/$name-${if (dark) "dark" else "light"}.png")
    }

    @Test fun shortcutsLight() = shortcuts(dark = false)
    @Test fun shortcutsDark() = shortcuts(dark = true)

    /** A dialog has its own window, so each theme gets its own activity. */
    private fun shortcuts(dark: Boolean) {
        compose.activity.setContent {
            RangemoTheme(dark = dark) {
                ShortcutsDialog(on = false, onOpenSettings = {}, onOpenAppInfo = {}, onDismiss = {})
            }
        }
        compose.onNode(androidx.compose.ui.test.isDialog())
            .captureRoboImage("src/test/snapshots/images/camaps-shortcuts-${if (dark) "dark" else "light"}.png")
    }

    private fun both(name: String, content: () -> @Composable () -> Unit) {
        capture(this, compose, "$name-light.png", dark = false, content())
        capture(this, compose, "$name-dark.png", dark = true, content())
    }
}

/** Renders [content] in the activity's window and writes it under src/test/snapshots/images. */
fun capture(
    @Suppress("UNUSED_PARAMETER") test: Any,
    compose: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, out ComponentActivity>,
    name: String,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    // Always drawn, so every test run exercises the drawing code; Roborazzi
    // writes the PNG only with -Proborazzi.test.record=true.
    render(compose, dark, content).captureRoboImage(filePath = "src/test/snapshots/images/$name")
}

/** Draws [content] in the activity's window as a full phone screen, 1080 × 2400 px. */
fun render(
    compose: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, out ComponentActivity>,
    dark: Boolean,
    content: @Composable () -> Unit,
): Bitmap {
    compose.activity.setContent { RangemoTheme(dark = dark) { content() } }
    compose.waitForIdle()
    val root = compose.activity.window.decorView.rootView
    root.measure(
        View.MeasureSpec.makeMeasureSpec(SCREEN_WIDTH, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(SCREEN_HEIGHT, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, SCREEN_WIDTH, SCREEN_HEIGHT)
    val bitmap = Bitmap.createBitmap(SCREEN_WIDTH, SCREEN_HEIGHT, Bitmap.Config.ARGB_8888)
    root.draw(Canvas(bitmap))
    return bitmap
}

const val SCREEN_WIDTH = 1080
const val SCREEN_HEIGHT = 2400
