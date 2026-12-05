package app.rangemo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.rangemo.core.AlertMessages
import app.rangemo.core.AlertSoundConfig
import app.rangemo.core.AlertSoundTier
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.HighAlertConfig
import app.rangemo.core.KetoneConfig
import app.rangemo.core.Ketones
import app.rangemo.core.LowAlertConfig
import app.rangemo.core.MealPresets
import app.rangemo.core.MealReminder
import app.rangemo.core.MealReminderRule
import app.rangemo.core.RestaurantArrival
import app.rangemo.core.WeeklyReportSchedule
import app.rangemo.core.value
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** ⋮ → Settings: Rangemo's own settings, each opening its dialog. Back, or the arrow, returns home. */
@Composable
fun SettingsScreen(
    unit: GlucoseUnit,
    onSetUnit: (GlucoseUnit) -> Unit,
    onBack: () -> Unit,
    lowAlertConfig: LowAlertConfig = LowAlertConfig(),
    onSetLowAlertConfig: (LowAlertConfig) -> Unit = {},
    highAlertConfig: HighAlertConfig = HighAlertConfig(),
    onSetHighAlertConfig: (HighAlertConfig) -> Unit = {},
    ketoneConfig: KetoneConfig = KetoneConfig(),
    onSetKetoneConfig: (KetoneConfig) -> Unit = {},
    autoReadPumpInfoOnTreat: Boolean = false,
    onSetAutoReadPumpInfoOnTreat: (Boolean) -> Unit = {},
    alertMessages: AlertMessages = AlertMessages(),
    onSetAlertMessages: (AlertMessages) -> Unit = {},
    alertSoundConfig: AlertSoundConfig = AlertSoundConfig(),
    onSetAlertSoundConfig: (AlertSoundConfig) -> Unit = {},
    swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
    onSetSwipeSnoozeMinutes: (Int) -> Unit = {},
    mealPresets: MealPresets = MealPresets(),
    onSetMealPresets: (MealPresets) -> Unit = {},
    mealReminderRules: List<MealReminderRule> = listOf(MealReminder.defaultRule()),
    formatTime: (LocalTime) -> String = { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) },
    onToggleMealRule: (MealReminderRule, Boolean) -> Unit = { _, _ -> },
    onPickMealRuleTime: (MealReminderRule) -> Unit = {},
    onToggleMealRuleDay: (MealReminderRule, DayOfWeek) -> Unit = { _, _ -> },
    onDeleteMealRule: (MealReminderRule) -> Unit = {},
    onAddMealRule: () -> Unit = {},
    calendarMealsOn: Boolean = false,
    onCalendarMealsOn: (Boolean) -> Unit = {},
    restaurantArrivalOn: Boolean = false,
    restaurantSummary: String = "After ${RestaurantArrival.DEFAULT_DWELL_MINUTES} minutes at a restaurant.",
    restaurantDwellMinutes: Int = RestaurantArrival.DEFAULT_DWELL_MINUTES,
    restaurantPromptMessage: String? = null,
    restaurantNeedsBackground: Boolean = false,
    restaurantLocationAllowed: Boolean = false,
    calendarAllowed: Boolean = false,
    restaurantAvailable: Boolean = true,
    ignoredRestaurantCount: Int = 0,
    onRestaurantArrivalOn: (Boolean) -> Unit = {},
    onRestaurantDwellMinutes: (Int) -> Unit = {},
    onRestaurantPromptMessage: (String?) -> Unit = {},
    onAllowRestaurantBackground: () -> Unit = {},
    onClearIgnoredRestaurants: () -> Unit = {},
    remindersOnTime: Boolean = true,
    onAllowRemindersOnTime: () -> Unit = {},
    weeklyReportOn: Boolean = true,
    weeklyReportDay: DayOfWeek = WeeklyReportSchedule.DEFAULT_DAY,
    weeklyReportTime: String = "11:00",
    onWeeklyReportOn: (Boolean) -> Unit = {},
    onPickWeeklyReportDay: (DayOfWeek) -> Unit = {},
    onPickWeeklyReportTime: () -> Unit = {},
    timelyInsightsOn: Boolean = true,
    onTimelyInsightsOn: (Boolean) -> Unit = {},
    shortcutsOn: Boolean = false,
    onOpenShortcutsSettings: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onOpenCamapsNotifications: () -> Unit = {},
    onOpenCamaps: () -> Unit = {},
    onTestAlert: (TestAlert) -> Unit = {},
    sharingState: PrimarySharingUiState = PrimarySharingUiState(),
    onStartSharing: (relayUrl: String, familyPhone: String) -> String? = { _, _ -> null },
    onSetSharingPaused: (Boolean) -> Unit = {},
    onSaveFamilyPhone: (String) -> Unit = {},
    onCopyInviteLink: (String) -> Unit = {},
    onShareInviteLink: (String) -> Unit = {},
    onStopSharing: () -> Unit = {},
    onRetryRevoke: () -> Unit = {},
    followerState: FollowerUiState = FollowerUiState(),
    onSelectPrimaryMode: () -> Unit = {},
    onSelectFollowerMode: () -> Unit = {},
    onPairFollower: (inviteUri: String, name: String, phone: String) -> String? = { _, _, _ -> null },
    onSaveFollowerDetails: (name: String, phone: String) -> Unit = { _, _ -> },
    onStopFollowing: () -> Unit = {},
    onSetFollowerAlertConfig: (app.rangemo.core.FollowerAlertConfig) -> Unit = {},
    followerPromptsDismissed: Boolean = false,
    onResetFollowerPrompts: () -> Unit = {},
    initialInviteUri: String? = null,
    initialDialog: String? = null,
) {
    BackHandler(onBack = onBack)
    // Saved, so a dialog stays open across rotation; back closes it.
    var showing by rememberSaveable { mutableStateOf(initialDialog) }
    var showRestaurantDisclosure by rememberSaveable { mutableStateOf(false) }
    var showCalendarDisclosure by rememberSaveable { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) {
            RangemoAppBar(title = "Settings", onBack = onBack)
            SettingRow("Mode", followerState.modeSummary()) { showing = MODE }
            SettingRow("Units", unit.label) { showing = UNITS }
            SettingRow("Text size", app.rangemo.core.TextScale.label(TextSize.scale)) { showing = TEXT_SIZE }
            if (followerState.isFollower) {
                val connSummary = when {
                    !followerState.paired -> "Not connected"
                    followerState.relayFailing -> "Can't reach relay"
                    followerState.personName.isNotBlank() -> followerState.personName
                    else -> "Connected"
                }
                SettingRow("Follower connection", connSummary) { showing = FOLLOWER_CONNECTION }
                SettingRow("Follower alerts", followerState.alertsSummary()) { showing = FOLLOWER_ALERTS }
                SettingRow("Alert sounds", alertSoundConfig.summary()) { showing = ALERT_SOUNDS }
                if (followerPromptsDismissed) {
                    SettingRow("Permission prompts", "Some skipped · tap to show again") { onResetFollowerPrompts() }
                }
                SettingRow("Test alerts", "Check sounds, vibration and Do Not Disturb") { showing = TEST_ALERTS }
            } else {
                SettingRow("Low alerts", lowAlertConfig.summary(unit)) { showing = LOW_ALERTS }
                SettingRow("High alerts", highAlertConfig.summary(unit)) { showing = HIGH_ALERTS }
                SettingRow("Ketones", ketoneConfig.summary()) { showing = KETONES }
                SettingRow("Pump info on Treat", if (autoReadPumpInfoOnTreat) "Auto-read" else "Manual") { showing = PUMP_INFO_ON_TREAT }
                SettingRow("Alert messages", alertMessages.summary()) { showing = ALERT_MESSAGES }
                SettingRow("Alert sounds", alertSoundConfig.summary()) { showing = ALERT_SOUNDS }
                SettingRow("Swipe to snooze", if (swipeSnoozeMinutes == 0) "Off" else "$swipeSnoozeMinutes min") { showing = SWIPE_SNOOZE }
                SettingRow("Meal bolus presets", mealPresets.summary()) { showing = MEAL_PRESETS }
                val activeRules = mealReminderRules.filter { it.enabled && it.days.isNotEmpty() }
                val scheduledSummary = when (activeRules.size) {
                    0 -> null
                    1 -> {
                        val rule = activeRules.single()
                        val time = formatTime(rule.time)
                        if (rule.days.size == DayOfWeek.entries.size) "At $time" else "At $time, ${MealReminder.formatDays(rule.days)}"
                    }
                    else -> "${activeRules.size} scheduled"
                }
                val mealSummary = listOfNotNull(
                    scheduledSummary,
                    if (calendarMealsOn) "Calendar meals" else null,
                    if (restaurantArrivalOn) "Restaurants" else null,
                ).joinToString(" · ").ifEmpty { "Off" }
                SettingRow("Meal reminder", mealSummary) { showing = MEAL_REMINDER }
                val weeklyPart = if (weeklyReportOn) {
                    "${weeklyReportDay.getDisplayName(TextStyle.SHORT, Locale.US)} at $weeklyReportTime"
                } else {
                    null
                }
                val weeklySummary = listOfNotNull(
                    weeklyPart,
                    if (timelyInsightsOn) "Timely insights" else null,
                ).joinToString(" · ").ifEmpty { "Off" }
                SettingRow("Weekly report", weeklySummary) { showing = WEEKLY_REPORT }
                SettingRow("Share with follower", sharingState.summary()) { showing = SHARING }
                SettingRow("CamAPS FX shortcuts", if (shortcutsOn) "On" else "Off") { showing = SHORTCUTS }
                SettingRow("CamAPS FX alerts", "Keep on, or open CamAPS FX's settings") { showing = CAMAPS_ALERTS }
                SettingRow("Test alerts", "Check sounds, vibration and Do Not Disturb") { showing = TEST_ALERTS }
            }
        }
    }
    val close = { showing = null }
    when (showing) {
        MODE -> AppModeDialog(
            mode = followerState.mode,
            onSelectPrimary = { close(); onSelectPrimaryMode() },
            onSelectFollower = { close(); onSelectFollowerMode() },
            onDismiss = close,
        )
        UNITS -> UnitsDialog(unit = unit, onPick = { close(); onSetUnit(it) }, onDismiss = close)
        TEXT_SIZE -> {
            val context = androidx.compose.ui.platform.LocalContext.current
            TextSizeDialog(scale = TextSize.scale, onPick = { TextSize.set(context, it) }, onDismiss = close)
        }
        FOLLOWER_CONNECTION -> FollowerConnectionDialog(
            state = followerState,
            initialInviteUri = initialInviteUri,
            onPair = onPairFollower,
            onSaveDetails = onSaveFollowerDetails,
            onStopFollowing = onStopFollowing,
            onDismiss = close,
        )
        FOLLOWER_ALERTS -> FollowerAlertsDialog(
            config = followerState.alertConfig,
            onChange = onSetFollowerAlertConfig,
            onDismiss = close,
        )
        LOW_ALERTS -> LowAlertsDialog(
            config = lowAlertConfig,
            unit = unit,
            onChange = onSetLowAlertConfig,
            onDismiss = close,
        )
        HIGH_ALERTS -> HighAlertsDialog(
            config = highAlertConfig,
            unit = unit,
            onChange = onSetHighAlertConfig,
            onDismiss = close,
        )
        KETONES -> KetonesSettingsDialog(
            config = ketoneConfig,
            onChange = onSetKetoneConfig,
            onDismiss = close,
        )
        PUMP_INFO_ON_TREAT -> PumpInfoOnTreatDialog(
            enabled = autoReadPumpInfoOnTreat,
            onToggle = onSetAutoReadPumpInfoOnTreat,
            onDismiss = close,
        )
        ALERT_MESSAGES -> AlertMessagesDialog(
            messages = alertMessages,
            onSave = onSetAlertMessages,
            onDismiss = close,
        )
        ALERT_SOUNDS -> AlertSoundsDialog(
            config = alertSoundConfig,
            isFollower = followerState.isFollower,
            onSave = onSetAlertSoundConfig,
            onDismiss = close,
        )
        SWIPE_SNOOZE -> SwipeSnoozeDialog(
            minutes = swipeSnoozeMinutes,
            onPick = onSetSwipeSnoozeMinutes,
            onDismiss = close,
        )
        MEAL_PRESETS -> MealPresetsDialog(
            presets = mealPresets,
            onSave = onSetMealPresets,
            onDismiss = close,
        )
        MEAL_REMINDER -> MealReminderDialog(
            rules = mealReminderRules,
            formatTime = formatTime,
            onToggleRule = onToggleMealRule,
            onPickRuleTime = onPickMealRuleTime,
            onToggleRuleDay = onToggleMealRuleDay,
            onDeleteRule = onDeleteMealRule,
            onAddRule = onAddMealRule,
            calendarOn = calendarMealsOn,
            onCalendar = { on ->
                if (on && !calendarAllowed) showCalendarDisclosure = true else onCalendarMealsOn(on)
            },
            restaurantAvailable = restaurantAvailable,
            restaurantOn = restaurantArrivalOn,
            restaurantSummary = restaurantSummary,
            restaurantDwellMinutes = restaurantDwellMinutes,
            restaurantPromptMessage = restaurantPromptMessage,
            restaurantNeedsBackground = restaurantNeedsBackground,
            ignoredRestaurantCount = ignoredRestaurantCount,
            onRestaurant = { on ->
                if (on && !restaurantLocationAllowed) {
                    showRestaurantDisclosure = true
                } else {
                    onRestaurantArrivalOn(on)
                }
            },
            onRestaurantDwellMinutes = onRestaurantDwellMinutes,
            onRestaurantPromptMessage = onRestaurantPromptMessage,
            onAllowRestaurantBackground = onAllowRestaurantBackground,
            onClearIgnoredRestaurants = onClearIgnoredRestaurants,
            onTime = remindersOnTime,
            onAllowOnTime = onAllowRemindersOnTime,
            onDismiss = close,
        )
        WEEKLY_REPORT -> WeeklyReportDialog(
            on = weeklyReportOn,
            day = weeklyReportDay,
            time = weeklyReportTime,
            onToggle = onWeeklyReportOn,
            onPickDay = onPickWeeklyReportDay,
            onPickTime = onPickWeeklyReportTime,
            onDismiss = close,
            timelyInsightsOn = timelyInsightsOn,
            onTimelyInsightsOn = onTimelyInsightsOn,
        )
        SHARING -> ShareWithFollowerDialog(
            state = sharingState,
            onStart = onStartSharing,
            onSetPaused = onSetSharingPaused,
            onSavePhone = onSaveFamilyPhone,
            onCopyInvite = onCopyInviteLink,
            onShareInvite = onShareInviteLink,
            onStopAndRevoke = onStopSharing,
            onRetryRevoke = onRetryRevoke,
            onDismiss = close,
        )
        SHORTCUTS -> ShortcutsDialog(
            on = shortcutsOn,
            onOpenSettings = { close(); onOpenShortcutsSettings() },
            onOpenAppInfo = { close(); onOpenAppInfo() },
            onDismiss = close,
        )
        CAMAPS_ALERTS -> CamapsAlertsDialog(
            onOpenNotificationSettings = onOpenCamapsNotifications,
            onOpenCamaps = onOpenCamaps,
            onDismiss = close,
        )
        TEST_ALERTS -> TestAlertsDialog(onTest = onTestAlert, onDismiss = close)
    }
    if (showCalendarDisclosure) {
        CalendarDisclosureDialog(
            onContinue = {
                showCalendarDisclosure = false
                onCalendarMealsOn(true)
            },
            onDismiss = { showCalendarDisclosure = false },
        )
    }
    if (showRestaurantDisclosure) {
        RestaurantDisclosureDialog(
            onContinue = {
                showRestaurantDisclosure = false
                onRestaurantArrivalOn(true)
            },
            onDismiss = { showRestaurantDisclosure = false },
            dwellMinutes = restaurantDwellMinutes,
        )
    }
}

/** Configures Low and Urgent low thresholds (SPEC.md §4.8). */
@Composable
internal fun LowAlertsDialog(
    config: LowAlertConfig,
    unit: GlucoseUnit,
    onChange: (LowAlertConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val defaults = LowAlertConfig()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Low alerts") },
        text = {
            DialogBody(spacing = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Low", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Loops on the alarm volume below this level (and warns when heading there within 20 min).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = "${unit.value(config.lowMmol)} ${unit.label}",
                        decreaseLabel = "Lower low threshold",
                        increaseLabel = "Raise low threshold",
                        canDecrease = config.canDecreaseLow(),
                        canIncrease = config.canIncreaseLow(),
                        onDecrease = { onChange(config.stepLow(-1)) },
                        onIncrease = { onChange(config.stepLow(1)) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Urgent low", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Loops on the alarm volume below this level, or when low and heading below it within 20 min.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = "${unit.value(config.urgentLowMmol)} ${unit.label}",
                        decreaseLabel = "Lower urgent low threshold",
                        increaseLabel = "Raise urgent low threshold",
                        canDecrease = config.canDecreaseUrgent(),
                        canIncrease = config.canIncreaseUrgent(),
                        onDecrease = { onChange(config.stepUrgent(-1)) },
                        onIncrease = { onChange(config.stepUrgent(1)) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Snooze after acting", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Quiet low alerts after Treated or Ease-off while carbs take effect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MinuteChips(
                        options = LowAlertConfig.SNOOZE_OPTIONS,
                        selected = config.snoozeMinutes,
                        onSelect = { onChange(config.copy(snoozeMinutes = it)) },
                    )
                }
            }
        },
        dismissButton = {
            if (config != defaults) {
                TextButton(onClick = { onChange(defaults) }) { Text("Reset") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Configures Stuck high and Very high thresholds, duration and snooze (SPEC.md §4.18). */
@Composable
internal fun HighAlertsDialog(
    config: HighAlertConfig,
    unit: GlucoseUnit,
    onChange: (HighAlertConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val defaults = HighAlertConfig()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("High alerts") },
        text = {
            DialogBody(spacing = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Stuck high", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "A looping alarm when glucose stays high without falling.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = "${unit.value(config.stuckHighMmol)} ${unit.label}",
                        decreaseLabel = "Lower stuck high threshold",
                        increaseLabel = "Raise stuck high threshold",
                        canDecrease = config.canDecreaseStuck(),
                        canIncrease = config.canIncreaseStuck(),
                        onDecrease = { onChange(config.stepStuck(-1)) },
                        onIncrease = { onChange(config.stepStuck(1)) },
                    )
                    Text("After", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    MinuteChips(
                        options = HighAlertConfig.DURATION_OPTIONS,
                        selected = config.stuckHighMinutes,
                        onSelect = { onChange(config.copy(stuckHighMinutes = it).normalized()) },
                    )
                    Text("Help only after", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Past this, all buttons open Help.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MinuteChips(
                        options = HighAlertConfig.HELP_AFTER_OPTIONS.filter { it >= config.stuckHighMinutes },
                        selected = config.helpAfterMinutes,
                        onSelect = { onChange(config.copy(helpAfterMinutes = it).normalized()) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Very high", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Loops on the alarm volume and bypasses Do Not Disturb when not falling.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = "${unit.value(config.veryHighMmol)} ${unit.label}",
                        decreaseLabel = "Lower very high threshold",
                        increaseLabel = "Raise very high threshold",
                        canDecrease = config.canDecreaseVeryHigh(),
                        canIncrease = config.canIncreaseVeryHigh(),
                        onDecrease = { onChange(config.stepVeryHigh(-1)) },
                        onIncrease = { onChange(config.stepVeryHigh(1)) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Snooze after acting", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Quiet high alerts after Boost while insulin takes effect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MinuteChips(
                        options = HighAlertConfig.SNOOZE_OPTIONS,
                        selected = config.snoozeMinutes,
                        onSelect = { onChange(config.copy(snoozeMinutes = it)) },
                    )
                }
            }
        },
        dismissButton = {
            if (config != defaults) {
                TextButton(onClick = { onChange(defaults) }) { Text("Reset") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Configures custom prompt text for the five main glucose alarms (SPEC.md §4.8, §4.18). */
@Composable
internal fun AlertMessagesDialog(
    messages: AlertMessages,
    onSave: (AlertMessages) -> Unit,
    onDismiss: () -> Unit,
) {
    var firstHigh by rememberSaveable(messages) { mutableStateOf(messages.firstHigh.orEmpty()) }
    var secondHigh by rememberSaveable(messages) { mutableStateOf(messages.secondHigh.orEmpty()) }
    var veryHigh by rememberSaveable(messages) { mutableStateOf(messages.veryHigh.orEmpty()) }
    var low by rememberSaveable(messages) { mutableStateOf(messages.low.orEmpty()) }
    var urgentLow by rememberSaveable(messages) { mutableStateOf(messages.urgentLow.orEmpty()) }
    val hasCustom = listOf(firstHigh, secondHigh, veryHigh, low, urgentLow).any { it.isNotBlank() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Alert messages") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Leave blank to use Rangemo's default wording.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AlertMessageField(
                    label = "1st high alert",
                    placeholder = AlertMessages.DEFAULT_FIRST_HIGH,
                    value = firstHigh,
                    onValueChange = { firstHigh = it },
                )
                AlertMessageField(
                    label = "2nd high alert",
                    placeholder = AlertMessages.DEFAULT_SECOND_HIGH,
                    value = secondHigh,
                    onValueChange = { secondHigh = it },
                )
                AlertMessageField(
                    label = "Very high",
                    placeholder = AlertMessages.DEFAULT_VERY_HIGH,
                    value = veryHigh,
                    onValueChange = { veryHigh = it },
                )
                AlertMessageField(
                    label = "Low",
                    placeholder = AlertMessages.DEFAULT_LOW,
                    value = low,
                    onValueChange = { low = it },
                )
                AlertMessageField(
                    label = "Urgent low",
                    placeholder = AlertMessages.DEFAULT_URGENT_LOW,
                    value = urgentLow,
                    onValueChange = { urgentLow = it },
                )
                if (hasCustom) {
                    OutlinedButton(
                        onClick = {
                            firstHigh = ""
                            secondHigh = ""
                            veryHigh = ""
                            low = ""
                            urgentLow = ""
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Reset to defaults") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        AlertMessages(
                            firstHigh = firstHigh,
                            secondHigh = secondHigh,
                            veryHigh = veryHigh,
                            low = low,
                            urgentLow = urgentLow,
                        ).normalized(),
                    )
                    onDismiss()
                },
            ) { Text("Save") }
        },
    )
}

@Composable
internal fun AlertMessageField(
    label: String,
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.take(AlertMessages.MAX_LENGTH)) },
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        supportingText = if (value.isBlank()) {
            { Text("Default: $placeholder") }
        } else {
            null
        },
        maxLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun MinuteChips(
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { minutes ->
            val isSelected = minutes == selected
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .defaultMinSize(minHeight = 32.dp)
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(minutes) }),
            ) {
                Text(
                    if (minutes == 0) "Off" else "$minutes min",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ThresholdStepper(
    valueText: String,
    decreaseLabel: String,
    increaseLabel: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = onDecrease,
            enabled = canDecrease,
            modifier = Modifier.semantics { contentDescription = decreaseLabel },
        ) { Text("−", maxLines = 1, softWrap = false) }
        Text(
            valueText,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        OutlinedButton(
            onClick = onIncrease,
            enabled = canIncrease,
            modifier = Modifier.semantics { contentDescription = increaseLabel },
        ) { Text("+", maxLines = 1, softWrap = false) }
    }
}

/**
 * Explicit safety warning and direct links to CamAPS FX's notification and app
 * settings, so adjusting or re-enabling CamAPS FX alerts happens in the same
 * place (SPEC.md §1).
 */
@Composable
internal fun CamapsAlertsDialog(
    onOpenNotificationSettings: () -> Unit,
    onOpenCamaps: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("CamAPS FX alerts") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Keep CamAPS FX and sensor alarms on — they are your authoritative alarms.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Silencing any CamAPS FX alert is potentially unsafe. Do not change CamAPS FX's alerts unless " +
                        "you have confirmed Rangemo's thresholds fit you, tested CamAPS FX and Rangemo side by side, " +
                        "and verified all low and high alerts work in Rangemo alone (including in Do Not Disturb).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "It is your responsibility to regularly retest alerts and update thresholds and settings as your " +
                        "needs, treatment, or body change, and to report any bugs or issues to the developer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Remember to restore settings and turn CamAPS FX's alerts back on before disabling or uninstalling " +
                        "Rangemo — Android cannot remind you on uninstall. Leave \"My diabetes info\" enabled so " +
                        "Rangemo can still read glucose.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DialogActionButton(
                    "CamAPS FX notification settings",
                    "Review or re-enable Android notification channels",
                    onOpenNotificationSettings,
                )
                DialogActionButton(
                    "Open CamAPS FX",
                    "Review or restore CamAPS FX's in-app alert settings",
                    onOpenCamaps,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Fires a test notification for each alert tier without touching real alarm state (SPEC.md §4.17). */
@Composable
internal fun TestAlertsDialog(
    onTest: (TestAlert) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Test alerts") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Try each alert tone without changing real alarms. Test with Do Not Disturb on and off, and keep CamAPS FX and sensor alarms on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DialogActionButton("Urgent low", "Looping alarm · bypasses Do Not Disturb") { onTest(TestAlert.URGENT_LOW) }
                DialogActionButton("Low", "Looping alarm · bypasses Do Not Disturb") { onTest(TestAlert.LOW) }
                DialogActionButton("Very high", "Looping alarm · bypasses Do Not Disturb") { onTest(TestAlert.VERY_HIGH) }
                DialogActionButton("Stuck high", "Looping alarm · bypasses Do Not Disturb") { onTest(TestAlert.HIGH) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun DialogActionButton(title: String, detail: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SwipeSnoozeDialog(
    minutes: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Swipe to snooze") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Swiping an alert notification away snoozes only that alert. Off keeps alerts active until you act.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MinuteChips(
                    options = app.rangemo.core.SWIPE_SNOOZE_OPTIONS,
                    selected = minutes,
                    onSelect = onPick,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Configures end-to-end encrypted follower sharing and optional Help phone number (`docs/SHARING.md`). */
@Composable
internal fun ShareWithFollowerDialog(
    state: PrimarySharingUiState,
    onStart: (relayUrl: String, familyPhone: String) -> String?,
    onSetPaused: (Boolean) -> Unit,
    onSavePhone: (String) -> Unit,
    onCopyInvite: (String) -> Unit,
    onShareInvite: (String) -> Unit,
    onStopAndRevoke: () -> Unit,
    onRetryRevoke: () -> Unit = {},
    onDismiss: () -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) {
    var relayUrl by rememberSaveable(state.relayUrl) { mutableStateOf(state.relayUrl) }
    var familyPhone by rememberSaveable(state.familyPhone) { mutableStateOf(state.familyPhone) }
    var editingPhone by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share with follower") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Sends encrypted glucose, events and unanswered urgent alerts through your own HTTPS relay. Plaintext stays on your phones.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.revokingPending) {
                    val detail = state.revocationError?.let { ": $it" } ?: "."
                    Text(
                        "Previous channel revoke pending$detail Retries automatically; cached snapshots expire after 48h.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = onRetryRevoke,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Retry revoke") }
                }
                if (!state.enabled) {
                    OutlinedTextField(
                        value = relayUrl,
                        onValueChange = { relayUrl = it; error = null },
                        label = { Text("Relay URL") },
                        placeholder = { Text("https://rangemo-relay.example.workers.dev") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = familyPhone,
                        onValueChange = { familyPhone = it },
                        label = { Text("Family phone (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Opened by Help on low alerts. Stays on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (familyPhone.trim() != state.familyPhone) {
                        OutlinedButton(
                            onClick = { onSavePhone(familyPhone) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save phone number") }
                    }
                    error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Button(
                        onClick = { error = onStart(relayUrl, familyPhone) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Start sharing") }
                } else {
                    Text(
                        "Relay: ${state.relayUrl}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val statusLine = when {
                        state.paused -> "Paused. No readings are being uploaded."
                        state.lastError != null -> "Upload error: ${state.lastError}"
                        state.lastUploadAt != null -> {
                            val mins = maxOf(0L, (clock() - state.lastUploadAt) / 60_000L)
                            if (mins == 0L) "Last uploaded just now." else "Last uploaded $mins min ago."
                        }
                        else -> "Waiting for first upload."
                    }
                    Text(
                        statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.lastError != null && !state.paused) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    state.inviteUri?.let { uri ->
                        Text(
                            "Keep the invite link private — anyone with it can read your glucose.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { onShareInvite(uri) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Share invite link") }
                        OutlinedButton(
                            onClick = { onCopyInvite(uri) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Copy invite link") }
                    }
                    val phoneLabel = state.familyPhone.ifBlank { "Not set" }
                    Text(
                        "Help phone: $phoneLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (editingPhone) {
                        OutlinedTextField(
                            value = familyPhone,
                            onValueChange = { familyPhone = it },
                            label = { Text("Family phone") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                onSavePhone(familyPhone)
                                editingPhone = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save phone number") }
                    } else {
                        OutlinedButton(
                            onClick = { editingPhone = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (state.familyPhone.isBlank()) "Set Help phone" else "Edit Help phone") }
                    }
                    OutlinedButton(
                        onClick = { onSetPaused(!state.paused) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (state.paused) "Resume sharing" else "Pause sharing") }
                    Text(
                        "Stopping deletes your data from the relay, and followers delete your history from their phones when they next check.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onStopAndRevoke,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Stop & revoke") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Switches between Primary (reads local CamAPS FX) and Follower (read-only relay view). */
@Composable
internal fun AppModeDialog(
    mode: AppMode,
    onSelectPrimary: () -> Unit,
    onSelectFollower: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mode") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Switching clears cached readings on this phone so two people's data never mix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModeOptionRow(
                    title = "My own CamAPS FX",
                    subtitle = "Reads CamAPS FX on this phone.",
                    selected = mode == AppMode.PRIMARY,
                    onClick = if (mode == AppMode.PRIMARY) onDismiss else onSelectPrimary,
                )
                ModeOptionRow(
                    title = "Follow someone",
                    subtitle = "Read-only glucose and unanswered urgent alerts via invite link.",
                    selected = mode == AppMode.FOLLOWER,
                    onClick = if (mode == AppMode.FOLLOWER) onDismiss else onSelectFollower,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ModeOptionRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = null)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Pairs or manages a Follower connection via an end-to-end encrypted invite link. */
@Composable
internal fun FollowerConnectionDialog(
    state: FollowerUiState,
    initialInviteUri: String? = null,
    onPair: (inviteUri: String, name: String, phone: String) -> String?,
    onSaveDetails: (name: String, phone: String) -> Unit,
    onStopFollowing: () -> Unit,
    onDismiss: () -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) {
    var inviteUri by rememberSaveable(initialInviteUri) { mutableStateOf(initialInviteUri.orEmpty()) }
    var personName by rememberSaveable(state.personName) { mutableStateOf(state.personName) }
    var patientPhone by rememberSaveable(state.patientPhone) { mutableStateOf(state.patientPhone) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Follower connection") },
        text = {
            DialogBody(spacing = 12.dp) {
                if (!state.paired) {
                    Text(
                        "Paste the invite link shared from their phone. Rangemo decrypts readings on this phone only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = inviteUri,
                        onValueChange = { inviteUri = it; error = null },
                        label = { Text("Invite link") },
                        placeholder = { Text("rangemo://follow#...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = personName,
                        onValueChange = { personName = it },
                        label = { Text("Person's name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = patientPhone,
                        onValueChange = { patientPhone = it },
                        label = { Text("Their phone (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Button(
                        onClick = { error = onPair(inviteUri, personName, patientPhone) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Connect") }
                } else {
                    Text(
                        "Following: ${state.personName.ifBlank { "Unnamed" }}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Relay: ${state.relayUrl}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val statusLine = when {
                        state.lastError != null -> "Check error: ${state.lastError}"
                        state.lastSuccessAt != null -> {
                            val mins = maxOf(0L, (clock() - state.lastSuccessAt) / 60_000L)
                            if (mins == 0L) "Last checked just now." else "Last checked $mins min ago."
                        }
                        else -> "Waiting for first check."
                    }
                    Text(
                        statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Call button phone: ${state.patientPhone.ifBlank { "Not set" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (editing) {
                        OutlinedTextField(
                            value = personName,
                            onValueChange = { personName = it },
                            label = { Text("Person's name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = patientPhone,
                            onValueChange = { patientPhone = it },
                            label = { Text("Their phone (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            onClick = {
                                onSaveDetails(personName, patientPhone)
                                editing = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save details") }
                    } else {
                        OutlinedButton(
                            onClick = { editing = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Edit details") }
                    }
                    OutlinedButton(
                        onClick = onStopFollowing,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Stop following") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Configures unanswered-alert escalation delays on the Follower phone (`docs/SHARING.md` §6). */
@Composable
internal fun FollowerAlertsDialog(
    config: app.rangemo.core.FollowerAlertConfig,
    onChange: (app.rangemo.core.FollowerAlertConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Follower alerts") },
        text = {
            DialogBody(spacing = 14.dp) {
                Text(
                    "Help taps always alert immediately. Choose how long unanswered alerts wait before alerting you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                EscalationDelayRow(
                    label = "Urgent low",
                    selected = config.urgentLowDelayMinutes,
                    options = listOf(null, 0, 5, 10, 15),
                    onPick = { onChange(config.copy(urgentLowDelayMinutes = it)) },
                )
                EscalationDelayRow(
                    label = "Low",
                    selected = config.lowDelayMinutes,
                    options = listOf(null, 0, 5, 10, 15),
                    onPick = { onChange(config.copy(lowDelayMinutes = it)) },
                )
                EscalationDelayRow(
                    label = "Very high",
                    selected = config.veryHighDelayMinutes,
                    options = listOf(null, 0, 10, 15, 30),
                    onPick = { onChange(config.copy(veryHighDelayMinutes = it)) },
                )
                EscalationDelayRow(
                    label = "Stuck high",
                    selected = config.stuckHighDelayMinutes,
                    options = listOf(null, 0, 15, 30),
                    onPick = { onChange(config.copy(stuckHighDelayMinutes = it)) },
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun EscalationDelayRow(
    label: String,
    selected: Int?,
    options: List<Int?>,
    onPick: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                val active = option == selected
                val text = when (option) {
                    null -> "Off"
                    0 -> "Now"
                    else -> "${option}m"
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
                        .selectable(selected = active, role = Role.RadioButton) { onPick(option) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

internal const val SETTINGS_DIALOG_SHARING = "sharing"
internal const val SETTINGS_DIALOG_FOLLOWER_CONNECTION = "follower_connection"
private const val MODE = "mode"
private const val UNITS = "units"
private const val TEXT_SIZE = "text_size"
private const val FOLLOWER_CONNECTION = SETTINGS_DIALOG_FOLLOWER_CONNECTION
private const val FOLLOWER_ALERTS = "follower_alerts"
private const val LOW_ALERTS = "low_alerts"
private const val HIGH_ALERTS = "high_alerts"
private const val KETONES = "ketones"
private const val PUMP_INFO_ON_TREAT = "pump_info_on_treat"
private const val ALERT_MESSAGES = "alert_messages"
private const val ALERT_SOUNDS = "alert_sounds"
private const val SWIPE_SNOOZE = "swipe_snooze"
private const val MEAL_PRESETS = "meal_presets"
private const val MEAL_REMINDER = "meal_reminder"
private const val WEEKLY_REPORT = "weekly_report"
private const val SHARING = SETTINGS_DIALOG_SHARING
private const val SHORTCUTS = "shortcuts"
private const val CAMAPS_ALERTS = "camaps_alerts"
private const val TEST_ALERTS = "test_alerts"

/** Configures the three quick-pick carb amounts (grams) for meal boluses (SPEC.md §4.5, §4.9, §4.15). */
@Composable
internal fun MealPresetsDialog(
    presets: MealPresets,
    onSave: (MealPresets) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = presets.normalized().grams
    val defaults = MealPresets.DEFAULT_GRAMS
    var first by rememberSaveable(presets) { mutableStateOf(current[0].toString()) }
    var second by rememberSaveable(presets) { mutableStateOf(current[1].toString()) }
    var third by rememberSaveable(presets) { mutableStateOf(current[2].toString()) }
    val result = MealPresets.parse(listOf(first, second, third))
    val matchesDefault = first.trim() == defaults[0].toString() &&
        second.trim() == defaults[1].toString() &&
        third.trim() == defaults[2].toString()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Meal bolus presets") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Carb amounts shown on Meal, the widget, and app shortcuts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MealPresetField("Preset 1 (g)", first) { first = it }
                MealPresetField("Preset 2 (g)", second) { second = it }
                MealPresetField("Preset 3 (g)", third) { third = it }
                if (result is MealPresets.ParseResult.Invalid) {
                    Text(
                        result.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (!matchesDefault) {
                    OutlinedButton(
                        onClick = {
                            first = defaults[0].toString()
                            second = defaults[1].toString()
                            third = defaults[2].toString()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Reset to defaults") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                enabled = result is MealPresets.ParseResult.Valid,
                onClick = {
                    if (result is MealPresets.ParseResult.Valid) {
                        onSave(result.presets)
                        onDismiss()
                    }
                },
            ) { Text("Save") }
        },
    )
}

@Composable
private fun MealPresetField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Configures blood ketone caution and urgent thresholds (mmol/L). */
@Composable
internal fun KetonesSettingsDialog(
    config: KetoneConfig,
    onChange: (KetoneConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val defaults = KetoneConfig()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ketones") },
        text = {
            DialogBody(spacing = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Caution", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Shows sick-day caution guidance when a recorded reading is at or above this value.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = Ketones.format(config.cautionMmol),
                        decreaseLabel = "Lower ketone caution threshold",
                        increaseLabel = "Raise ketone caution threshold",
                        canDecrease = config.canDecreaseCaution(),
                        canIncrease = config.canIncreaseCaution(),
                        onDecrease = { onChange(config.stepCaution(-1)) },
                        onIncrease = { onChange(config.stepCaution(1)) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Urgent", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Prompts to seek urgent medical help and offers a one-tap Help button.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ThresholdStepper(
                        valueText = Ketones.format(config.urgentMmol),
                        decreaseLabel = "Lower ketone urgent threshold",
                        increaseLabel = "Raise ketone urgent threshold",
                        canDecrease = config.canDecreaseUrgent(),
                        canIncrease = config.canIncreaseUrgent(),
                        onDecrease = { onChange(config.stepUrgent(-1)) },
                        onIncrease = { onChange(config.stepUrgent(1)) },
                    )
                }
            }
        },
        dismissButton = {
            if (config != defaults) {
                TextButton(onClick = { onChange(defaults) }) { Text("Reset") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PumpInfoOnTreatDialog(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pump info on Treat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "When on (with CamAPS FX shortcuts enabled), opening Treat briefly opens CamAPS FX's Information screen to read active insulin, infusion rate, reservoir and battery, then returns to Treat. Prompts to unlock if the phone is locked.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onToggle(!enabled) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Auto-read when opening Treat", style = MaterialTheme.typography.bodyLarge)
                    androidx.compose.material3.Switch(
                        checked = enabled,
                        onCheckedChange = onToggle,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
internal fun AlertSoundsDialog(
    config: AlertSoundConfig,
    isFollower: Boolean,
    onSave: (AlertSoundConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var soundsEnabled by rememberSaveable { mutableStateOf(config.soundsEnabled) }
    var loopingEncoded by rememberSaveable { mutableStateOf(config.encodeLooping()) }
    val looping = AlertSoundConfig.decodeLooping(loopingEncoded)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Alert sounds") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { soundsEnabled = !soundsEnabled }
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Alert sounds", style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = soundsEnabled,
                        onCheckedChange = { soundsEnabled = it },
                    )
                }
                Text(
                    "Loop until dismissed",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (soundsEnabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(top = 4.dp),
                )
                AlertSoundTier.entries.forEach { tier ->
                    val checked = tier in looping
                    val label = if (tier == AlertSoundTier.HIGH && !isFollower) {
                        "High (after 3 h)"
                    } else {
                        tier.label
                    }
                    val toggle = {
                        val next = if (checked) looping - tier else looping + tier
                        loopingEncoded = AlertSoundConfig(soundsEnabled, next).encodeLooping()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = soundsEnabled) { toggle() }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { toggle() },
                            enabled = soundsEnabled,
                        )
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (soundsEnabled) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = {
                        val defaults = AlertSoundConfig()
                        soundsEnabled = defaults.soundsEnabled
                        loopingEncoded = defaults.encodeLooping()
                    },
                ) { Text("Reset") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(AlertSoundConfig(soundsEnabled, looping))
                    onDismiss()
                },
            ) { Text("Save") }
        },
    )
}

/** A setting's name and its current value; tapping opens its dialog. */
@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
