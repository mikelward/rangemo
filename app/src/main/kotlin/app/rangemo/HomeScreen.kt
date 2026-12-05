package app.rangemo

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import app.rangemo.core.AlertPolicy
import app.rangemo.core.AutoModeIssue
import app.rangemo.core.CamapsGoal
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.MealReminder
import app.rangemo.core.MealReminderRule
import app.rangemo.core.RangeSide
import app.rangemo.core.SupplyTracker
import app.rangemo.core.Treatment
import app.rangemo.core.belowThreshold
import app.rangemo.core.rate
import app.rangemo.core.rateLabel
import app.rangemo.core.reading
import app.rangemo.core.side
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** Readings older than this are shown greyed out (SPEC.md §4.1). */
private const val STALE_MILLIS = 10 * 60_000L

@Composable
fun HomeScreen(
    state: GlucoseState,
    listenerAllowed: Boolean,
    notificationsAllowed: Boolean,
    onAllowListener: () -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenCamaps: () -> Unit,
    onMeal: (Int) -> Unit,
    onMode: (CamapsGoal.Mode) -> Unit = { onOpenCamaps() },
    onOtherMeal: () -> Unit = onOpenCamaps,
    onTreat: () -> Unit = onOpenCamaps,
    onMealScreen: () -> Unit = onOtherMeal,
    suggestShortcuts: Boolean = false,
    onDismissShortcuts: () -> Unit = {},
    version: String = "",
    onSourceCode: () -> Unit = {},
    onPrivacyPolicy: () -> Unit = {},
    onMinimizeCamaps: () -> Unit = {},
    onReportBug: () -> Unit = {},
    onShowDisclaimer: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onGetLatest: (() -> Unit)? = {},
    updateAvailable: Boolean = false,
    onKnownIssues: () -> Unit = {},
    shortcutsOn: Boolean = false,
    onOpenShortcutsSettings: () -> Unit = {},
    onWeeklyReport: () -> Unit = {},
    onDismissInsight: () -> Unit = {},
    onEventHistory: () -> Unit = {},
    onSettings: () -> Unit = {},
    alertsSilenced: Boolean = false,
    lowSilenced: Boolean = false,
    urgentLowSilenced: Boolean = false,
    veryHighSilenced: Boolean = false,
    alarmVolumeMuted: Boolean = false,
    dndBlocksAlarms: Boolean = false,
    fullScreenAllowed: Boolean = true,
    exactAlarmsAllowed: Boolean = true,
    batteryUnrestricted: Boolean = true,
    unusedAppRestrictionsDisabled: Boolean = true,
    liveUpdatesAllowed: Boolean = true,
    onAllowFullScreen: () -> Unit = {},
    onOpenAlertSettings: () -> Unit = {},
    onOpenLowSettings: () -> Unit = {},
    onOpenUrgentLowSettings: () -> Unit = {},
    onOpenVeryHighSettings: () -> Unit = {},
    onOpenSoundSettings: () -> Unit = {},
    onOpenDndSettings: () -> Unit = {},
    onAllowExactAlarms: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onOpenUnusedAppSettings: () -> Unit = {},
    onOpenLiveUpdatesSettings: () -> Unit = {},
    onDismissLiveUpdates: () -> Unit = {},
    onReconnectListener: () -> Unit = {},
    onTreated: () -> Unit = {},
    sharingFailing: Boolean = false,
    onOpenSharingSettings: () -> Unit = {},
    followerState: FollowerUiState = FollowerUiState(),
    followerDismissed: FollowerDismissedPrompts = FollowerDismissedPrompts(),
    onFollowSomeone: () -> Unit = {},
    onRefreshFollower: () -> Unit = {},
    onOpenFollowerSettings: () -> Unit = {},
    onDismissFollowerNotifications: () -> Unit = {},
    onDismissFollowerAlertsSilenced: () -> Unit = {},
    onDismissFollowerFullScreen: () -> Unit = {},
    onDismissFollowerReliability: () -> Unit = {},
    activeFollowerAlertTitle: String? = null,
    onDismissFollowerAlert: (() -> Unit)? = null,
    clock: () -> Long = System::currentTimeMillis,
    ticking: Boolean = true,
    zone: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean? = null,
) {
    val isFollower = followerState.isFollower || state.followerMode
    var now by remember { mutableLongStateOf(clock()) }
    if (ticking) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(30_000)
                now = clock()
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            // Saved, so a dialog stays open across rotation; back closes it.
            var showingShortcuts by rememberSaveable { mutableStateOf(false) }
            var showingAbout by rememberSaveable { mutableStateOf(false) }
            TopBar(
                onWeeklyReport = onWeeklyReport,
                onEventHistory = onEventHistory,
                onGetLatest = onGetLatest,
                updateAvailable = updateAvailable,
                onKnownIssues = onKnownIssues,
                onReportBug = onReportBug,
                onShowDisclaimer = onShowDisclaimer,
                onSettings = onSettings,
                onAbout = { showingAbout = true },
            )
            if (showingAbout) {
                AboutDialog(version = version, onSourceCode = onSourceCode, onDismiss = { showingAbout = false }, onPrivacyPolicy = onPrivacyPolicy)
            }
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            if (isFollower && activeFollowerAlertTitle != null && onDismissFollowerAlert != null) {
                SetupCard(
                    title = activeFollowerAlertTitle,
                    text = "Tap Dismiss to stop this alert on your phone.",
                    action = "Dismiss",
                    onClick = onDismissFollowerAlert,
                )
            }
            if (!isFollower && !listenerAllowed && state.latest == null) {
                SetupCard(
                    "Following someone instead?",
                    "Follow a family member's glucose and unanswered urgent alerts without CamAPS FX on this phone.",
                    "Follow someone",
                    onFollowSomeone,
                )
            }
            if (!isFollower && suggestShortcuts) {
                SetupCard(
                    "Go straight to CamAPS FX's screens",
                    "Rangemo's meal, Boost and Ease-off buttons can open the right screen in CamAPS FX " +
                        "and enter the grams for you to check.",
                    "Set up",
                    { showingShortcuts = true },
                    secondaryAction = "Not now",
                    onSecondary = onDismissShortcuts,
                )
            }
            if (showingShortcuts) {
                ShortcutsDialog(
                    on = shortcutsOn,
                    onOpenSettings = { showingShortcuts = false; onOpenShortcutsSettings() },
                    onOpenAppInfo = { showingShortcuts = false; onOpenAppInfo() },
                    onDismiss = { showingShortcuts = false },
                )
            }
            if (!isFollower && !listenerAllowed) {
                SetupCard(
                    "Allow notification access",
                    "Rangemo reads your glucose from CamAPS FX's notification.",
                    "Allow",
                    onAllowListener,
                    note = "If Android says it's controlled by a restricted setting: open App info, " +
                        "tap ⋮, choose Allow restricted settings, then come back and tap Allow.",
                    secondaryAction = "Open App info",
                    onSecondary = onOpenAppInfo,
                )
            }
            if (!notificationsAllowed && (!isFollower || !followerDismissed.notifications)) {
                SetupCard(
                    "Allow notifications",
                    if (isFollower) {
                        "For the trend arrow in the status bar and escalated alerts."
                    } else {
                        "For the trend arrow in the status bar and fast rise and fall alerts."
                    },
                    "Allow",
                    onAllowNotifications,
                    secondaryAction = if (isFollower) "Not now" else null,
                    onSecondary = onDismissFollowerNotifications,
                )
            } else if (notificationsAllowed && alertsSilenced && (!isFollower || !followerDismissed.alertsSilenced)) {
                SetupCard(
                    "Alerts are silenced",
                    "Rangemo's alerts won't sound, including when glucose stops coming. Set Alerts to Default.",
                    "Open settings",
                    onOpenAlertSettings,
                    secondaryAction = if (isFollower) "Not now" else null,
                    onSecondary = onDismissFollowerAlertsSilenced,
                )
            }
            val showFollowerOptionalChecks = !isFollower || followerState.paired
            if (notificationsAllowed && !fullScreenAllowed && showFollowerOptionalChecks && (!isFollower || !followerDismissed.fullScreen)) {
                SetupCard(
                    "Let urgent lows fill the screen",
                    if (isFollower) {
                        "So Help and escalated urgent low alerts can appear over the lock screen."
                    } else {
                        "If an urgent low alarm goes unanswered for 5 minutes, Rangemo shows it full screen, even on the lock screen."
                    },
                    "Allow",
                    onAllowFullScreen,
                    secondaryAction = if (isFollower) "Not now" else null,
                    onSecondary = onDismissFollowerFullScreen,
                )
            }
            if (isFollower && followerState.relayFailing) {
                ReliabilityBanner(
                    listOf(
                        ReliabilityIssue(
                            title = "Can't reach sharing relay",
                            body = "Recent checks failed${followerState.lastError?.let { " ($it)" } ?: ""}. Readings and alerts may be out of date.",
                            action = "Connection settings",
                            onAction = onOpenFollowerSettings,
                        ),
                    ),
                )
            }
            val includeReliabilityChecks = !isFollower || (followerState.paired && !followerDismissed.reliability)
            val includeFollowerBackgroundChecks = !isFollower || notificationsAllowed || !followerDismissed.notifications
            val reliabilityIssues = if (!includeReliabilityChecks) {
                emptyList()
            } else {
                buildList {
                    if (!isFollower && listenerAllowed && !state.listenerConnected) {
                        add(
                            ReliabilityIssue(
                                title = "Disconnected from CamAPS FX",
                                body = "Notification access is on, but Android isn't connected to CamAPS FX's notification.",
                                action = "Reconnect",
                                onAction = onReconnectListener,
                                urgent = true,
                            ),
                        )
                    }
                    if (notificationsAllowed && urgentLowSilenced) {
                        add(
                            ReliabilityIssue(
                                title = "Urgent low alarm is silenced",
                                body = "Rangemo's urgent low alarm won't sound. Set Urgent low to High.",
                                action = "Urgent low settings",
                                onAction = onOpenUrgentLowSettings,
                                urgent = true,
                            ),
                        )
                    }
                    if (notificationsAllowed && lowSilenced && (!isFollower || followerState.alertConfig.lowDelayMinutes != null)) {
                        add(
                            ReliabilityIssue(
                                title = "Low alarm is silenced",
                                body = "Rangemo's low alarm won't sound. Set Low to High.",
                                action = "Low settings",
                                onAction = onOpenLowSettings,
                                urgent = true,
                            ),
                        )
                    }
                    if (notificationsAllowed && veryHighSilenced && (!isFollower || followerState.alertConfig.veryHighDelayMinutes != null)) {
                        add(
                            ReliabilityIssue(
                                title = "Very high alarm is silenced",
                                body = "Rangemo's very high alarm won't sound. Set Very high to High.",
                                action = "Very high settings",
                                onAction = onOpenVeryHighSettings,
                                urgent = true,
                            ),
                        )
                    }
                    if (notificationsAllowed && alarmVolumeMuted) {
                        add(
                            ReliabilityIssue(
                                title = "Alarm volume is muted",
                                body = "Low, urgent low and very high alarms use the alarm volume and won't be heard while it's at zero.",
                                action = "Sound settings",
                                onAction = onOpenSoundSettings,
                                urgent = true,
                            ),
                        )
                    }
                    if (notificationsAllowed && dndBlocksAlarms) {
                        add(
                            ReliabilityIssue(
                                title = "Do Not Disturb blocks alarms",
                                body = "Urgent low alarms won't sound while Do Not Disturb blocks alarms. Allow alarms in Do Not Disturb.",
                                action = "Do Not Disturb",
                                onAction = onOpenDndSettings,
                                urgent = true,
                            ),
                        )
                    }
                    if (includeFollowerBackgroundChecks && !exactAlarmsAllowed) {
                        add(
                            ReliabilityIssue(
                                title = "Allow exact alarms",
                                body = if (isFollower) {
                                    "Without Alarms & reminders, background checks and escalated alerts can be delayed."
                                } else {
                                    "Without Alarms & reminders, signal-loss alerts, hypo rechecks and meal reminders can be up to an hour late."
                                },
                                action = "Allow alarms",
                                onAction = onAllowExactAlarms,
                            ),
                        )
                    }
                    if (includeFollowerBackgroundChecks && !batteryUnrestricted) {
                        add(
                            ReliabilityIssue(
                                title = "Keep Rangemo running",
                                body = if (isFollower) {
                                    "Battery optimization limits background checks to every 9 minutes in Doze. Set Battery to Unrestricted."
                                } else {
                                    "Battery optimization can delay alerts and reminders. Set Battery to Unrestricted."
                                },
                                action = "Battery settings",
                                onAction = onOpenBatterySettings,
                            ),
                        )
                    }
                    if (includeFollowerBackgroundChecks && !unusedAppRestrictionsDisabled) {
                        add(
                            ReliabilityIssue(
                                title = "Keep Rangemo active when unused",
                                body = "Android pauses apps you rarely open and revokes their permissions. Turn off Pause app activity if unused.",
                                action = "App settings",
                                onAction = onOpenUnusedAppSettings,
                            ),
                        )
                    }
                    if (!isFollower && sharingFailing) {
                        add(
                            ReliabilityIssue(
                                title = "Follower sharing can't reach relay",
                                body = "Recent uploads failed. Followers may not get live readings or alerts.",
                                action = "Sharing settings",
                                onAction = onOpenSharingSettings,
                            ),
                        )
                    }
                }
            }
            if (reliabilityIssues.isNotEmpty()) {
                ReliabilityBanner(
                    reliabilityIssues,
                    onDismiss = if (isFollower) onDismissFollowerReliability else null,
                )
            }
            if (notificationsAllowed && !liveUpdatesAllowed && showFollowerOptionalChecks) {
                SetupCard(
                    "Allow Live Updates",
                    "Out-of-range glucose won't show in the status bar chip until Live Updates are allowed.",
                    "Live Update settings",
                    onOpenLiveUpdatesSettings,
                    secondaryAction = "Not now",
                    onSecondary = onDismissLiveUpdates,
                )
            }

            if (isFollower) {
                val who = (followerState.personName.ifBlank { state.followingName.orEmpty() }).ifBlank { "someone" }
                if (followerState.paired || state.latest != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Following $who", style = MaterialTheme.typography.titleMedium)
                            followerState.lastSuccessAt?.let { checkedAt ->
                                val mins = maxOf(0L, (now - checkedAt) / 60_000L)
                                val whenChecked = if (mins < 1L) "just now" else "$mins min ago"
                                Text(
                                    "Checked $whenChecked · read-only",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (followerState.paired) {
                            OutlinedButton(onClick = onRefreshFollower) { Text("Refresh") }
                        }
                    }
                } else {
                    val endedBy = followerState.sharingEndedBy
                    SetupCard(
                        if (endedBy == null) "Follow someone" else "${endedBy.ifBlank { "They" }} stopped sharing",
                        if (endedBy == null) {
                            "Paste an invite link from the person you're following to see their glucose and unanswered urgent alerts."
                        } else {
                            "Their readings and events are deleted from this phone. Paste a new invite link to follow again."
                        },
                        "Paste invite link",
                        onOpenFollowerSettings,
                    )
                }
            }

            val importance = state.camapsChannelImportance
            if (!isFollower && state.camapsChannelId != null && importance != null && importance > NotificationManager.IMPORTANCE_MIN) {
                SetupCard(
                    "Minimize CamAPS FX's notification",
                    "Rangemo now shows your glucose. Set CamAPS FX's My diabetes info to Silent, " +
                        "then Minimize. Leave it on: Rangemo reads it.",
                    "Open settings",
                    onMinimizeCamaps,
                )
            }

            val autoModeStatusTime = state.autoModeTime
            if (!isFollower && state.autoModeIssue != null && autoModeStatusTime != null && now - autoModeStatusTime in 0..STALE_MILLIS) {
                AutoModeWarningCard(
                    issue = state.autoModeIssue,
                    statusTime = autoModeStatusTime,
                    now = now,
                    onOpenCamaps = onOpenCamaps,
                )
            }

            val latest = state.latest
            if (latest == null) {
                if (isFollower) {
                    if (followerState.paired) {
                        val who = followerState.personName.ifBlank { "their" }
                        Text(
                            "Waiting for $who's first reading from the relay.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                } else {
                    Text(
                        "Waiting for CamAPS FX. In CamAPS FX's notification settings, turn on My diabetes info.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                val stale = now - latest.timeMillis > STALE_MILLIS
                Reading(state, now, stale)
                if (!stale && latest.belowThreshold(state.lowConfig.lowMmol)) {
                    val recentTreatment = state.treatments.lastOrNull()?.takeIf { now - it in 0 until Treatment.RECHECK_MILLIS }
                    if (isFollower) {
                        if (recentTreatment != null) {
                            val minsAgo = ((now - recentTreatment) / 60_000).toInt()
                            val whenText = if (minsAgo < 1) "just now" else "$minsAgo min ago"
                            Text(
                                "Treated $whenText",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (recentTreatment == null) {
                        Button(
                            onClick = onTreated,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = LowColor,
                                contentColor = androidx.compose.ui.graphics.Color.White,
                            ),
                        ) {
                            Text("Treated low", maxLines = 1, softWrap = false)
                        }
                    } else {
                        val minsAgo = ((now - recentTreatment) / 60_000).toInt()
                        val whenText = if (minsAgo < 1) "just now" else "$minsAgo min ago"
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Treated $whenText · alerts snoozed for ${state.lowConfig.snoozeMinutes} min",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(onClick = onTreated) {
                                Text("Treated again", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    GlucoseGraph(
                        readings = state.readings,
                        now = now,
                        unit = state.unit,
                        treatments = state.treatments,
                        events = state.events,
                        zone = zone,
                        is24Hour = is24Hour,
                        modifier = Modifier.fillMaxWidth().height(180.dp).padding(8.dp),
                    )
                }
            }

            if (isFollower && state.pumpInfo?.isFresh(now) == true) {
                PumpInfoCard(
                    state = state,
                    now = now,
                    readOnly = true,
                    onReadPumpInfo = {},
                )
            }

            if (!isFollower) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onTreat,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Treat", maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(
                        onClick = onMealScreen,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Meal", maxLines = 1, softWrap = false)
                    }
                }
                Text(
                    "Doses are checked and confirmed in CamAPS FX.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val dueSupplies = SupplyTracker.dueKinds(state.supplies, now)
                if (dueSupplies.isNotEmpty()) {
                    SuppliesDueCard(
                        supplies = state.supplies,
                        due = dueSupplies,
                        now = now,
                        onLogChange = onTreat,
                    )
                }

                val insight = state.activeInsight?.takeIf { app.rangemo.core.TimelyInsights.isActiveCard(it, now) }
                val currentlyLow = latest != null && now - latest.timeMillis <= STALE_MILLIS &&
                    latest.belowThreshold(state.lowConfig.lowMmol)
                if (insight != null && !currentlyLow) {
                    TimelyInsightCard(
                        insight = insight,
                        onViewReport = onWeeklyReport,
                        onDismiss = onDismissInsight,
                    )
                }

                state.lastDump?.let { NotificationDetails(it) }
            }
            Text(
                "Not a medical device. Use at your own risk.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            }
        }
    }
}

@Composable
private fun AutoModeWarningCard(
    issue: AutoModeIssue,
    statusTime: Long,
    now: Long,
    onOpenCamaps: () -> Unit,
) {
    val age = DateUtils.getRelativeTimeSpanString(
        statusTime,
        now,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    val title = when (issue) {
        AutoModeIssue.OFF -> "Auto mode is off"
        AutoModeIssue.ATTEMPTING -> "Auto mode attempting"
    }
    val body = when (issue) {
        AutoModeIssue.OFF -> "CamAPS FX isn't adjusting insulin automatically ($age)."
        AutoModeIssue.ATTEMPTING -> "CamAPS FX has been attempting Auto mode for over 15 minutes ($age)."
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = HighColor,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onOpenCamaps) {
                Text("Open CamAPS FX", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun SuppliesDueCard(
    supplies: app.rangemo.core.SupplyState,
    due: List<app.rangemo.core.SupplyKind>,
    now: Long,
    onLogChange: () -> Unit,
) {
    val summary = due.joinToString(" · ") { kind ->
        val age = SupplyTracker.ageMillis(supplies, kind, now)?.let { SupplyTracker.formatAge(it) } ?: ""
        "${kind.label} is $age old"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Time to change?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = HighColor,
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onLogChange) {
                Text("Log change", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun TimelyInsightCard(
    insight: app.rangemo.core.TimelyInsight,
    onViewReport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val titleColor = when (insight.severity) {
        app.rangemo.core.WeeklyReport.IssueSeverity.HIGH -> LowColor
        app.rangemo.core.WeeklyReport.IssueSeverity.MODERATE -> HighColor
        app.rangemo.core.WeeklyReport.IssueSeverity.INFO -> MaterialTheme.colorScheme.onSurface
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Insight",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                insight.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
            )
            Text(
                insight.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            insight.suggestion?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(onClick = onViewReport) { Text("View report") }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun Reading(state: GlucoseState, now: Long, stale: Boolean) {
    val latest = state.latest ?: return
    val trend = state.trend
    val color = if (stale) MaterialTheme.colorScheme.outline else rangeColor(latest.mmol)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            state.unit.reading(latest),
            fontSize = 72.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = color,
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 32.sp, maxFontSize = 72.sp),
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            painter = painterResource(trend?.arrow.drawable()),
            contentDescription = trend?.arrow?.label ?: "No trend yet",
            tint = color,
            modifier = Modifier.size(64.dp),
        )
    }
    val rate = trend?.mmolPerMinute?.let { "${state.unit.rate(it)} ${state.unit.rateLabel}" }
    Text(
        listOfNotNull(trend?.arrow?.label ?: "Trend after 5 min of readings", rate).joinToString(" · "),
        style = MaterialTheme.typography.titleMedium,
        // An old trend greys out with its value: it's not how glucose is moving now.
        color = if (stale) MaterialTheme.colorScheme.outline else androidx.compose.ui.graphics.Color.Unspecified,
    )
    Text(
        "${state.unit.label} · " + if (now - latest.timeMillis < DateUtils.MINUTE_IN_MILLIS) {
            "just now"
        } else {
            DateUtils.getRelativeTimeSpanString(latest.timeMillis, now, DateUtils.MINUTE_IN_MILLIS)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val autoModeLabel = state.status?.autoMode?.let { mode ->
        val statusTime = state.statusTime ?: latest.timeMillis
        val modeStale = now - statusTime > STALE_MILLIS
        // An old Auto mode report must not look like confirmation the loop is running.
        val label = if (modeStale) {
            "Auto mode ${mode.lowercase()}, " +
                DateUtils.getRelativeTimeSpanString(statusTime, now, DateUtils.MINUTE_IN_MILLIS)
        } else {
            "Auto mode ${mode.lowercase()}"
        }
        label to modeStale
    }
    val activeModeLabel = state.activeMode?.chipText(now)
    if (autoModeLabel != null || activeModeLabel != null) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            autoModeLabel?.let { (label, modeStale) ->
                AssistChip(onClick = {}, enabled = !modeStale, label = { Text(label) })
            }
            activeModeLabel?.let { label ->
                AssistChip(
                    onClick = {},
                    label = { Text(label) },
                    colors = androidx.compose.material3.AssistChipDefaults.assistChipColors(
                        labelColor = MaterialTheme.colorScheme.primary,
                    ),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
    if (stale) {
        Text("No new reading from CamAPS FX for over 10 minutes.", color = MaterialTheme.colorScheme.error)
    }
}

/** The logo, app name, and a ⋮ menu for the things used rarely. */
@Composable
private fun TopBar(
    onWeeklyReport: () -> Unit,
    onEventHistory: () -> Unit,
    onGetLatest: (() -> Unit)?,
    onKnownIssues: () -> Unit,
    onReportBug: () -> Unit,
    onShowDisclaimer: () -> Unit,
    onSettings: () -> Unit,
    onAbout: () -> Unit,
    updateAvailable: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    RangemoAppBar(
        title = "Rangemo",
        actions = {
            Box {
                IconButton(onClick = { open = true }) {
                    if (updateAvailable) {
                        BadgedBox(badge = { Badge(containerColor = LowColor) }) {
                            Icon(
                                painterResource(R.drawable.ic_more_vert),
                                contentDescription = "More options, update available",
                            )
                        }
                    } else {
                        Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "More options")
                    }
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text("Weekly report") }, onClick = { open = false; onWeeklyReport() })
                    DropdownMenuItem(text = { Text("Event history") }, onClick = { open = false; onEventHistory() })
                    if (onGetLatest != null) {
                        DropdownMenuItem(
                            text = { Text("Get latest version") },
                            trailingIcon = if (updateAvailable) {
                                {
                                    Badge(
                                        containerColor = LowColor,
                                        modifier = Modifier.semantics { contentDescription = "Update available" },
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = { open = false; onGetLatest() },
                        )
                    }
                    DropdownMenuItem(text = { Text("Known issues") }, onClick = { open = false; onKnownIssues() })
                    DropdownMenuItem(text = { Text("Report a bug") }, onClick = { open = false; onReportBug() })
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { open = false; onSettings() })
                    DropdownMenuItem(text = { Text("Disclaimer") }, onClick = { open = false; onShowDisclaimer() })
                    DropdownMenuItem(text = { Text("About") }, onClick = { open = false; onAbout() })
                }
            }
        },
    )
}

/**
 * What CamAPS FX shortcuts do and risk, shown before the user turns it on in
 * Android's Accessibility settings (SPEC.md §4.6).
 */
@Composable
internal fun ShortcutsDialog(on: Boolean, onOpenSettings: () -> Unit, onOpenAppInfo: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("CamAPS FX shortcuts") },
        text = {
            DialogBody {
                Text(
                    "Rangemo's meal, Boost and Ease-off buttons go straight to that screen in CamAPS FX. " +
                        "Meal buttons type the carbs in. You confirm them, check the bolus and deliver it in " +
                        "CamAPS FX, and confirm Boost and Ease-off there. Rangemo never delivers insulin.",
                )
                Text(
                    "It uses Android accessibility to see and tap CamAPS FX's screens, and no other app's. " +
                        "It also reads Boost and Ease-off timers, confirmed bolus amounts, and pump info " +
                        "(active insulin, infusion rate, reservoir and battery) there, which stay on your phone " +
                        "unless you share them with a follower or export them.",
                )
                Text(
                    "A CamAPS FX update can stop it working, or make it tap or type in the wrong place, so " +
                        "check every time. Meal grams are copied too, to paste instead.",
                )
                Text(
                    if (on) "They're on." else "They're off. Turn on Rangemo CamAPS FX shortcuts in Accessibility. If it's " +
                        "greyed out, allow restricted settings in App info first.",
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        // Off, it asks for consent (Play's Accessibility API policy): Agree opens Accessibility settings.
        confirmButton = { TextButton(onClick = onOpenSettings) { Text(if (on) "Open settings" else "Agree") } },
        dismissButton = {
            FlowRow {
                if (!on) TextButton(onClick = onOpenAppInfo) { Text("App info") }
                TextButton(onClick = onDismiss) { Text(if (on) "Close" else "No thanks") }
            }
        },
    )
}

/**
 * The version, and the licences: Rangemo's and its libraries' (all Apache 2.0),
 * with the licence text itself one tap away.
 */
@Composable
internal fun AboutDialog(version: String, onSourceCode: () -> Unit, onDismiss: () -> Unit, onPrivacyPolicy: () -> Unit = {}) {
    var showingLicence by rememberSaveable { mutableStateOf(false) }
    if (showingLicence) {
        val context = LocalContext.current
        val text = remember { context.resources.openRawResource(R.raw.license).bufferedReader().use { it.readText() } }
        AlertDialog(
            onDismissRequest = { showingLicence = false },
            title = { Text("Apache License 2.0") },
            text = { DialogBody { Text(text, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton(onClick = { showingLicence = false }) { Text("Close") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rangemo") },
        text = {
            DialogBody {
                Text("Version $version", fontWeight = FontWeight.Bold)
                Text("A companion display for CamAPS FX. Not a medical device.")
                Text(
                    "Rangemo is licensed under the Apache License 2.0, as are the libraries it uses: " +
                        "AndroidX, Jetpack Compose and Glance, Kotlin, kotlinx.coroutines and androidlog.",
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            FlowRow {
                TextButton(onClick = { showingLicence = true }) { Text("Licence") }
                TextButton(onClick = onSourceCode) { Text("Source code") }
                TextButton(onClick = onPrivacyPolicy) { Text("Privacy policy") }
            }
        },
    )
}

/**
 * A dialog's content, scrolling when it's taller than the dialog can be (a
 * small phone, landscape, or large text), so nothing is cut off. Every
 * dialog's `text` uses it.
 */
@Composable
internal fun DialogBody(spacing: androidx.compose.ui.unit.Dp = 8.dp, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/** Scheduled meal reminders (each with time and days of the week) and calendar meals (SPEC.md §4.13). */
@Composable
internal fun MealReminderDialog(
    rules: List<MealReminderRule>,
    onToggleRule: (MealReminderRule, Boolean) -> Unit,
    onPickRuleTime: (MealReminderRule) -> Unit,
    onToggleRuleDay: (MealReminderRule, DayOfWeek) -> Unit,
    onDeleteRule: (MealReminderRule) -> Unit,
    onAddRule: () -> Unit,
    onDismiss: () -> Unit,
    formatTime: (LocalTime) -> String = { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) },
    calendarOn: Boolean = false,
    onCalendar: (Boolean) -> Unit = {},
    restaurantAvailable: Boolean = true,
    restaurantOn: Boolean = false,
    restaurantSummary: String = "After ${app.rangemo.core.RestaurantArrival.DEFAULT_DWELL_MINUTES} minutes at a restaurant.",
    restaurantDwellMinutes: Int = app.rangemo.core.RestaurantArrival.DEFAULT_DWELL_MINUTES,
    restaurantPromptMessage: String? = null,
    restaurantNeedsBackground: Boolean = false,
    ignoredRestaurantCount: Int = 0,
    onRestaurant: (Boolean) -> Unit = {},
    onRestaurantDwellMinutes: (Int) -> Unit = {},
    onRestaurantPromptMessage: (String?) -> Unit = {},
    onAllowRestaurantBackground: () -> Unit = {},
    onClearIgnoredRestaurants: () -> Unit = {},
    onTime: Boolean = true,
    onAllowOnTime: () -> Unit = {},
) {
    var messageDraft by rememberSaveable(restaurantPromptMessage) {
        mutableStateOf(restaurantPromptMessage.orEmpty())
    }
    fun commitAndDismiss() {
        val normalizedDraft = app.rangemo.core.RestaurantArrival.normalizePromptMessage(messageDraft)
        val normalizedCurrent = app.rangemo.core.RestaurantArrival.normalizePromptMessage(restaurantPromptMessage)
        if (normalizedDraft != normalizedCurrent) {
            onRestaurantPromptMessage(normalizedDraft)
        }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = ::commitAndDismiss,
        title = { Text("Meal reminder") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text("Reminders to bolus before meals, with Bolus and remind me in 30 or 60 minutes.")
                rules.forEach { rule ->
                    val timeText = formatTime(rule.time)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(onClick = { onPickRuleTime(rule) }) {
                                Text(timeText, maxLines = 1, softWrap = false)
                            }
                            Text(
                                MealReminder.formatDays(rule.days),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { onToggleRule(rule, it) },
                                    modifier = Modifier.semantics { contentDescription = "Remind at $timeText" },
                                )
                                IconButton(onClick = { onDeleteRule(rule) }) {
                                    Icon(
                                        painterResource(R.drawable.ic_delete),
                                        contentDescription = "Remove reminder $timeText",
                                    )
                                }
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            DayOfWeek.entries.forEach { day ->
                                val selected = day in rule.days
                                Surface(
                                    shape = CircleShape,
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 34.dp, minHeight = 32.dp)
                                        .toggleable(
                                            value = selected,
                                            role = Role.Checkbox,
                                            onValueChange = { onToggleRuleDay(rule, day) },
                                        )
                                        .semantics {
                                            contentDescription = day.getDisplayName(TextStyle.FULL, Locale.US)
                                        },
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            day.getDisplayName(TextStyle.NARROW, Locale.US),
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedButton(onClick = onAddRule) { Text("Add reminder") }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(value = calendarOn, role = Role.Switch, onValueChange = onCalendar)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Calendar meals", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "When events like \"Dinner with Sam\" or a restaurant booking start.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = calendarOn, onCheckedChange = null)
                }
                // The Play build leaves restaurant arrival out until Play allows its background location.
                if (restaurantAvailable) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(value = restaurantOn, role = Role.Switch, onValueChange = onRestaurant)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Restaurant arrival", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                restaurantSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = restaurantOn, onCheckedChange = null)
                    }
                    if (restaurantOn) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Remind after",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MinuteChips(
                                options = app.rangemo.core.RestaurantArrival.DWELL_MINUTE_OPTIONS,
                                selected = restaurantDwellMinutes,
                                onSelect = onRestaurantDwellMinutes,
                            )
                            AlertMessageField(
                                label = "Reminder message",
                                placeholder = app.rangemo.core.RestaurantArrival.DEFAULT_PROMPT_MESSAGE,
                                value = messageDraft,
                                onValueChange = { messageDraft = it },
                            )
                        }
                    }
                    if (restaurantOn && restaurantNeedsBackground) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Background location", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Allow location all the time so restaurant reminders work when Rangemo is closed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = onAllowRestaurantBackground) { Text("Allow") }
                        }
                    }
                    if (ignoredRestaurantCount > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Ignored places ($ignoredRestaurantCount)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onClearIgnoredRestaurants) { Text("Clear") }
                        }
                    }
                }
                if (!onTime && (rules.any { it.enabled && it.days.isNotEmpty() } || calendarOn)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("On time", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Without Alarms & reminders, Android may remind you up to an hour late.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onAllowOnTime) { Text("Allow") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::commitAndDismiss) { Text("Close") } },
    )
}

/** Prominent disclosure shown before requesting calendar access for calendar meals (SPEC.md §4.14). */
@Composable
internal fun CalendarDisclosureDialog(onContinue: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Calendar for meals") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Rangemo reads your calendar for meals and restaurant bookings, so it can remind you " +
                        "to bolus when they start.",
                )
                Text(
                    "It reads events on your phone and never sends them anywhere.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onContinue) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Prominent disclosure shown before requesting background location for restaurant arrival (SPEC.md §4.22). */
@Composable
internal fun RestaurantDisclosureDialog(
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    dwellMinutes: Int = app.rangemo.core.RestaurantArrival.DEFAULT_DWELL_MINUTES,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Location for restaurant arrival") },
        text = {
            DialogBody(spacing = 12.dp) {
                Text(
                    "Rangemo checks your location in the background so it can suggest bolusing after " +
                        "you've been at a restaurant for $dwellMinutes minutes, even when the app is closed.",
                )
                Text(
                    "Nearby restaurants (~10 km around a rounded area) are downloaded from OpenStreetMap " +
                        "when you stop somewhere new and cached for your last 3 areas. Your exact spot and glucose are never sent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onContinue) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Picks mmol/L or mg/dL for every value Rangemo shows. */
@Composable
internal fun UnitsDialog(unit: GlucoseUnit, onPick: (GlucoseUnit) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Units") },
        text = {
            DialogBody(spacing = 0.dp) {
                GlucoseUnit.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = option == unit, role = Role.RadioButton, onClick = { onPick(option) })
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(selected = option == unit, onClick = null)
                        Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/**
 * Rangemo's own text size, on top of Android's font size (SPEC.md §1). Picking one applies
 * it at once, so the dialog shows the result; pinching any screen does the same.
 */
@Composable
internal fun TextSizeDialog(scale: Float, onPick: (Float) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Text size") },
        text = {
            DialogBody(spacing = 0.dp) {
                Text(
                    "Or pinch any screen with two fingers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                app.rangemo.core.TextScale.STEPS.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = option == scale, role = Role.RadioButton, onClick = { onPick(option) })
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(selected = option == scale, onClick = null)
                        Text(app.rangemo.core.TextScale.label(option), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SetupCard(
    title: String,
    text: String,
    action: String,
    onClick: () -> Unit,
    note: String? = null,
    secondaryAction: String? = null,
    onSecondary: () -> Unit = {},
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onClick) { Text(action) }
                secondaryAction?.let { OutlinedButton(onClick = onSecondary) { Text(it) } }
            }
        }
    }
}

/** Optional Follower mode permission prompts the user chose to skip ("Not now"). */
data class FollowerDismissedPrompts(
    val notifications: Boolean = false,
    val alertsSilenced: Boolean = false,
    val fullScreen: Boolean = false,
    val reliability: Boolean = false,
) {
    val any: Boolean get() = notifications || alertsSilenced || fullScreen || reliability
}

private data class ReliabilityIssue(
    val title: String,
    val body: String,
    val action: String,
    val onAction: () -> Unit,
    val urgent: Boolean = false,
)

/**
 * Surfaces reliability issues at the top of the home screen with a warning border
 * and icon. One issue shows directly; two or more collapse into an expandable
 * banner so warnings stay first without pushing the glucose reading below the fold
 * (SPEC.md §4.17). In Follower mode, [onDismiss] lets the user skip optional
 * permission prompts cleanly.
 */
@Composable
private fun ReliabilityBanner(issues: List<ReliabilityIssue>, onDismiss: (() -> Unit)? = null) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, HighColor),
    ) {
        if (issues.size == 1) {
            val issue = issues.single()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_warning),
                        contentDescription = "Warning",
                        tint = HighColor,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(issue.title, style = MaterialTheme.typography.titleMedium)
                }
                Text(issue.body, style = MaterialTheme.typography.bodyMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = issue.onAction) { Text(issue.action) }
                    onDismiss?.let { OutlinedButton(onClick = it) { Text("Not now") } }
                }
            }
            return@Card
        }
        val heading = if (issues.any { it.urgent }) {
            "${issues.size} alert & reliability issues"
        } else {
            "${issues.size} reliability settings to check"
        }
        val preview = issues.take(2).joinToString(" · ") { it.title } +
            if (issues.size > 2) " +${issues.size - 2} more" else ""
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_warning),
                            contentDescription = "Warning",
                            tint = HighColor,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(heading, style = MaterialTheme.typography.titleMedium)
                    }
                    Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onDismiss == null) {
                    Button(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Review") }
                }
            }
            if (onDismiss != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Review") }
                    OutlinedButton(onClick = onDismiss) { Text("Not now") }
                }
            }
            if (expanded) {
                androidx.compose.material3.HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    issues.forEach { issue ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(issue.title, style = MaterialTheme.typography.titleSmall)
                            Text(issue.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = issue.onAction) { Text(issue.action) }
                        }
                    }
                }
            }
        }
    }
}

/** What Rangemo read from CamAPS FX, to check the parsing on a new phone or CamAPS version. */
@Composable
private fun NotificationDetails(dump: NotificationDump) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { open = !open }) {
        Text(if (open) "Hide CamAPS FX notification" else "Show CamAPS FX notification")
    }
    if (open) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    dump.describe(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { contentDescription = "CamAPS FX notification contents" },
                )
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("CamAPS FX notification", dump.describe()))
                }) { Text("Copy") }
            }
        }
    }
}
