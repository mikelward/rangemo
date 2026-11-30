package app.steadmo

import app.steadmo.core.GlucoseUnit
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
        HomeScreen(state, listener, notifications, {}, {}, {}, {}, clock = { now }, ticking = false)
    }

    @Test fun rising() = both("home-rising") { home(Samples.rising()) }
    @Test fun boost() = both("home-boost") {
        home(
            Samples.rising().copy(
                activeMode = app.steadmo.core.ActiveCamapsMode(app.steadmo.core.CamapsMode.BOOST, Samples.NOW + 84 * MINUTE),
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
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, alertsSilenced = true, clock = { Samples.NOW }, ticking = false) }
    }
    @Test fun treated() = both("home-treated") {
        home(Samples.rising().copy(treatments = listOf(Samples.NOW - 60 * MINUTE)))
    }
    @Test fun low() = both("home-low") { home(Samples.low()) }
    @Test fun urgentLow() = both("urgent-low") { { UrgentLowScreen("2.8 mmol/L", "just now", stale = false, onTreated = {}, onOk = {}) } }
    @Test fun urgentLowSoon() = both("urgent-low-soon") {
        { UrgentLowScreen("3.5 mmol/L", "just now", stale = false, onTreated = {}, onOk = {}, minutesUntilUrgent = 8) }
    }
    @Test fun urgentLowStale() = both("urgent-low-stale") { { UrgentLowScreen("2.8 mmol/L", "12 min ago", stale = true, onTreated = {}, onOk = {}) } }
    @Test fun fullScreenCard() = both("home-full-screen") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, fullScreenAllowed = false, clock = { Samples.NOW }, ticking = false) }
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
            )
        }
    }
    @Test fun settings() = both("settings") { { SettingsScreen(GlucoseUnit.MMOL, onSetUnit = {}, onBack = {}) } }
    @Test fun setup() = both("home-setup") { home(GlucoseState(), listener = false, notifications = false) }

    @Test fun aboutLight() = dialog("about", dark = false) { AboutDialog("48+abc1234", onSourceCode = {}, onDismiss = {}) }
    @Test fun aboutDark() = dialog("about", dark = true) { AboutDialog("48+abc1234", onSourceCode = {}, onDismiss = {}) }
    @Test fun suggestShortcuts() = both("home-suggest-shortcuts") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, suggestShortcuts = true, clock = { Samples.NOW }, ticking = false) }
    }
    @Test fun updateAvailable() = both("home-update-available") {
        { HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, updateAvailable = true, clock = { Samples.NOW }, ticking = false) }
    }
    private val sampleMealRules = listOf(
        app.steadmo.core.MealReminder.defaultRule(),
        app.steadmo.core.MealReminderRule(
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
    @Test fun restaurantDisclosureLight() = dialog("restaurant-disclosure", dark = false) {
        RestaurantDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun restaurantDisclosureDark() = dialog("restaurant-disclosure", dark = true) {
        RestaurantDisclosureDialog(onContinue = {}, onDismiss = {})
    }
    @Test fun unitsLight() = dialog("units", dark = false) {
        UnitsDialog(GlucoseUnit.MMOL, onPick = {}, onDismiss = {})
    }
    @Test fun unitsDark() = dialog("units", dark = true) {
        UnitsDialog(GlucoseUnit.MMOL, onPick = {}, onDismiss = {})
    }
    @Test fun lowAlertsDialogLight() = dialog("low-alerts-dialog", dark = false) {
        LowAlertsDialog(
            config = app.steadmo.core.LowAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun lowAlertsDialogDark() = dialog("low-alerts-dialog", dark = true) {
        LowAlertsDialog(
            config = app.steadmo.core.LowAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun highAlertsDialogLight() = dialog("high-alerts-dialog", dark = false) {
        HighAlertsDialog(
            config = app.steadmo.core.HighAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun highAlertsDialogDark() = dialog("high-alerts-dialog", dark = true) {
        HighAlertsDialog(
            config = app.steadmo.core.HighAlertConfig(),
            unit = GlucoseUnit.MMOL,
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun alertMessagesDialogLight() = dialog("alert-messages-dialog", dark = false) {
        AlertMessagesDialog(
            messages = app.steadmo.core.AlertMessages(
                firstHigh = "Check cannula and adhesive.",
            ),
            onSave = {},
            onDismiss = {},
        )
    }
    @Test fun alertMessagesDialogDark() = dialog("alert-messages-dialog", dark = true) {
        AlertMessagesDialog(
            messages = app.steadmo.core.AlertMessages(
                firstHigh = "Check cannula and adhesive.",
            ),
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
        relayUrl = "https://steadmo-relay.example.workers.dev",
        inviteUri = "steadmo://follow#v=1&url=https%3A%2F%2Fsteadmo-relay.example.workers.dev&ch=AbCdEfGh&rt=token&k=key",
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
        relayUrl = "https://steadmo-relay.example.workers.dev",
        lastSuccessAt = Samples.NOW - 2 * MINUTE,
    )
    @Test fun followerHome() = both("home-follower") {
        {
            HomeScreen(
                state = Samples.rising().copy(
                    followerMode = true,
                    followingName = "Alex",
                    events = listOf(
                        app.steadmo.core.HistoryEvent(
                            Samples.NOW - 140 * MINUTE,
                            app.steadmo.core.EventType.EASE_OFF_STARTED,
                            app.steadmo.core.EventSource.CAMAPS,
                        ),
                        app.steadmo.core.HistoryEvent(
                            Samples.NOW - 85 * MINUTE,
                            app.steadmo.core.EventType.BOLUS_DELIVERED,
                            app.steadmo.core.EventSource.CAMAPS,
                            carbsGrams = 45.0,
                            bolusUnits = 3.6,
                        ),
                        app.steadmo.core.HistoryEvent(
                            Samples.NOW - 30 * MINUTE,
                            app.steadmo.core.EventType.BOOST_STARTED,
                            app.steadmo.core.EventSource.CAMAPS,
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
            config = app.steadmo.core.FollowerAlertConfig(),
            onChange = {},
            onDismiss = {},
        )
    }
    @Test fun followerAlertsDialogDark() = dialog("follower-alerts-dialog", dark = true) {
        FollowerAlertsDialog(
            config = app.steadmo.core.FollowerAlertConfig(),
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
        val end = java.time.ZonedDateTime.of(2026, 11, 28, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        val summary = app.steadmo.core.WeeklyReport.Summary(
            periodStart = end - app.steadmo.core.WeeklyReport.WINDOW_MILLIS,
            periodEnd = end,
            readingCount = 1940,
            coveragePercent = 96,
            averageMmol = 7.4,
            lowPercent = 6,
            veryLowPercent = 1,
            inRangePercent = 74,
            highPercent = 20,
            cvPercent = 33,
            treatmentCount = 2,
            comparison = app.steadmo.core.WeeklyReport.WeekComparison(
                priorInRangePercent = 69,
                inRangeDeltaPercent = 5,
                averageDeltaMmol = -0.3,
                lowDeltaPercent = 1,
                highDeltaPercent = -6,
            ),
            issues = listOf(
                app.steadmo.core.WeeklyReport.ReportIssue(
                    app.steadmo.core.WeeklyReport.IssueSeverity.HIGH,
                    "Overnight lows",
                    "You had overnight lows on Tue, Thu and Fri.",
                    "Discuss a higher overnight target with your diabetes care team.",
                ),
                app.steadmo.core.WeeklyReport.ReportIssue(
                    app.steadmo.core.WeeklyReport.IssueSeverity.MODERATE,
                    "Highs after treating lows",
                    "You had highs after treating lows on Tue and Fri.",
                    "Discuss smaller hypo treatments with your diabetes care team.",
                ),
                app.steadmo.core.WeeklyReport.ReportIssue(
                    app.steadmo.core.WeeklyReport.IssueSeverity.INFO,
                    "Time in range up 5%",
                    "Up from 69% last week.",
                ),
            ),
        )
        both("weekly-report") {
            { WeeklyReportScreen(summary = summary, unit = GlucoseUnit.MMOL, zone = zone, onShare = {}, onBack = {}) }
        }
    }
    @Test fun weeklyReportEmpty() {
        val zone = java.time.ZoneId.of("UTC")
        val end = java.time.ZonedDateTime.of(2026, 11, 28, 11, 0, 0, 0, zone).toInstant().toEpochMilli()
        val summary = app.steadmo.core.WeeklyReport.generate(emptyList(), end, zone)
        both("weekly-report-empty") {
            { WeeklyReportScreen(summary = summary, unit = GlucoseUnit.MMOL, zone = zone, onShare = {}, onBack = {}) }
        }
    }
    @Test fun eventHistory() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val readings = listOf(
            app.steadmo.core.Reading(now - 24 * 60 * MINUTE, 7.2),
            app.steadmo.core.Reading(now - 120 * MINUTE, 3.1),
            app.steadmo.core.Reading(now - 95 * MINUTE, 4.6),
            app.steadmo.core.Reading(now - 45 * MINUTE, 6.8),
            app.steadmo.core.Reading(now - 15 * MINUTE, 11.4),
        )
        val events = listOf(
            app.steadmo.core.HistoryEvent(now - 24 * 60 * MINUTE, app.steadmo.core.EventType.AUTO_MODE_CHANGED, app.steadmo.core.EventSource.PRIMARY, detail = "On"),
            app.steadmo.core.HistoryEvent(now - 120 * MINUTE, app.steadmo.core.EventType.LOW, app.steadmo.core.EventSource.PRIMARY),
            app.steadmo.core.HistoryEvent(now - 118 * MINUTE, app.steadmo.core.EventType.TREATED, app.steadmo.core.EventSource.PRIMARY),
            app.steadmo.core.HistoryEvent(now - 95 * MINUTE, app.steadmo.core.EventType.BACK_IN_RANGE, app.steadmo.core.EventSource.PRIMARY),
            app.steadmo.core.HistoryEvent(now - 46 * MINUTE, app.steadmo.core.EventType.MEAL_TAPPED, app.steadmo.core.EventSource.PRIMARY, carbsGrams = 45.0),
            app.steadmo.core.HistoryEvent(now - 45 * MINUTE, app.steadmo.core.EventType.BOLUS_DELIVERED, app.steadmo.core.EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6),
            app.steadmo.core.HistoryEvent(now - 15 * MINUTE, app.steadmo.core.EventType.BOOST_STARTED, app.steadmo.core.EventSource.CAMAPS, detail = "1 h 30 min"),
        )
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
            activeInsight = app.steadmo.core.TimelyInsight(
                kind = app.steadmo.core.TimelyInsightKind.MORNING_LOWS,
                severity = app.steadmo.core.WeeklyReport.IssueSeverity.MODERATE,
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
        compose.activity.setContent { SteadmoTheme(dark = dark) { content() } }
        compose.onNode(androidx.compose.ui.test.isDialog())
            .captureRoboImage("src/test/snapshots/images/$name-${if (dark) "dark" else "light"}.png")
    }

    @Test fun shortcutsLight() = shortcuts(dark = false)
    @Test fun shortcutsDark() = shortcuts(dark = true)

    /** A dialog has its own window, so each theme gets its own activity. */
    private fun shortcuts(dark: Boolean) {
        compose.activity.setContent {
            SteadmoTheme(dark = dark) {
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
    compose.activity.setContent { SteadmoTheme(dark = dark) { content() } }
    compose.waitForIdle()
    // Always drawn, so every test run exercises the drawing code; Roborazzi
    // writes the PNG only with -Proborazzi.test.record=true.
    val root = compose.activity.window.decorView.rootView
    root.measure(
        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, 1080, 2400)
    val bitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
    root.draw(Canvas(bitmap))
    bitmap.captureRoboImage(filePath = "src/test/snapshots/images/$name")
}
