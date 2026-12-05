package app.rangemo

import android.Manifest
import app.rangemo.core.RangemoLog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** MainActivity's pages, besides first-run's disclaimer. */
enum class Screen { HOME, MEAL, SETTINGS, DISCLAIMER, WEEKLY_REPORT, EVENT_HISTORY }

class MainActivity : ComponentActivity() {
    private var listenerAllowed by mutableStateOf(false)
    private var notificationsAllowed by mutableStateOf(false)
    private var alertsSilenced by mutableStateOf(false)
    private var lowSilenced by mutableStateOf(false)
    private var urgentLowSilenced by mutableStateOf(false)
    private var veryHighSilenced by mutableStateOf(false)
    private var alarmVolumeMuted by mutableStateOf(false)
    private var dndBlocksAlarms by mutableStateOf(false)
    private var fullScreenAllowed by mutableStateOf(true)
    private var batteryUnrestricted by mutableStateOf(true)
    private var unusedAppRestrictionsDisabled by mutableStateOf(true)
    private var liveUpdatesAllowed by mutableStateOf(true)
    private var liveUpdatesDismissed by mutableStateOf(false)
    private var followerDismissed by mutableStateOf(FollowerDismissedPrompts())
    private var mealReminderRules by mutableStateOf(listOf(app.rangemo.core.MealReminder.defaultRule()))
    private var calendarMealsOn by mutableStateOf(false)
    private val requestCalendar =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            RangemoLog.event("ui: calendar access %s", if (granted) "granted" else "refused")
            CalendarMealReminders.set(this, granted)
            calendarMealsOn = granted
        }
    private val createHistoryCsv =
        registerForActivityResult(ActivityResultContracts.CreateDocument(HistoryExporter.MIME_TYPE)) { uri ->
            if (uri == null) return@registerForActivityResult
            val state = repository.state.value
            val zone = java.time.ZoneId.systemDefault()
            Thread {
                val csv = app.rangemo.core.HistoryExport.toCsv(state.readings, state.events, zone)
                val ok = HistoryExporter.writeToUri(this, uri, csv)
                runOnUiThread {
                    val msg = if (ok) {
                        "Saved CSV (${state.readings.size} readings, ${state.events.size} events)"
                    } else {
                        getString(R.string.history_export_failed)
                    }
                    android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    private var restaurantArrivalOn by mutableStateOf(false)
    private var restaurantLocationAllowed by mutableStateOf(false)
    private var restaurantBackgroundAllowed by mutableStateOf(false)
    private var restaurantSummary by mutableStateOf("")
    private var restaurantDwellMinutes by mutableStateOf(app.rangemo.core.RestaurantArrival.DEFAULT_DWELL_MINUTES)
    private var restaurantPromptMessage by mutableStateOf<String?>(null)
    private var ignoredRestaurantCount by mutableStateOf(0)
    private val requestBackgroundLocation =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            RangemoLog.event("ui: background location %s", if (granted) "granted" else "refused")
            refreshRestaurantState()
            if (granted && RestaurantReminders.enabled(this)) {
                RestaurantReminders.restore(this)
            }
        }
    private val requestLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val fine = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                RestaurantReminders.foregroundPermitted(this)
            RangemoLog.event("ui: location access %s", if (fine) "granted" else "refused")
            RestaurantReminders.set(this, fine)
            refreshRestaurantState()
            if (fine && !RestaurantReminders.backgroundPermitted(this)) {
                requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    private var remindersOnTime by mutableStateOf(true)
    private var weeklyReportOn by mutableStateOf(true)
    private var weeklyReportDay by mutableStateOf(app.rangemo.core.WeeklyReportSchedule.DEFAULT_DAY)
    private var weeklyReportTime by mutableStateOf(app.rangemo.core.WeeklyReportSchedule.DEFAULT_TIME)
    private var timelyInsightsOn by mutableStateOf(true)
    private var pendingScreen by mutableStateOf<Screen?>(null)
    private var suggestShortcuts by mutableStateOf(false)
    private var shortcutsOn by mutableStateOf(false)
    private var disclaimerAccepted by mutableStateOf(false)

    private var pendingInviteUri by mutableStateOf<String?>(null)

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationsAllowed = granted
            if (!granted && follower.isFollowerMode()) {
                dismissFollowerPrompt(KEY_FOLLOWER_NOTIFICATIONS_DISMISSED)
            }
        }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedInviteUri(intent)?.let { uri ->
            pendingInviteUri = uri
            pendingScreen = Screen.SETTINGS
            return
        }
        requestedScreen(intent)?.let { pendingScreen = it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        disclaimerAccepted = Disclaimer.accepted(this)
        val initialInvite = requestedInviteUri(intent)
        val initialScreen = if (initialInvite != null) Screen.SETTINGS else (requestedScreen(intent) ?: Screen.HOME)
        setContent {
            // Which page is showing; saved, so rotation keeps it. Back returns home from each.
            var screen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initialScreen) }
            var settingsInitialDialog by androidx.compose.runtime.saveable.rememberSaveable {
                mutableStateOf(if (initialInvite != null) SETTINGS_DIALOG_FOLLOWER_CONNECTION else null)
            }
            var inviteDraft by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initialInvite) }
            androidx.compose.runtime.LaunchedEffect(pendingScreen, pendingInviteUri) {
                pendingInviteUri?.let { uri ->
                    inviteDraft = uri
                    settingsInitialDialog = SETTINGS_DIALOG_FOLLOWER_CONNECTION
                    screen = Screen.SETTINGS
                    pendingInviteUri = null
                    pendingScreen = null
                    return@LaunchedEffect
                }
                pendingScreen?.let {
                    screen = it
                    pendingScreen = null
                }
            }
            RangemoTheme(fontSize = rememberRangemoFontSize()) {
                if (!disclaimerAccepted) {
                    DisclaimerScreen(
                        onAccept = {
                            Disclaimer.accept(this)
                            disclaimerAccepted = true
                            (application as? RangemoApp)?.refreshWidgets()
                            updateChecker.check()
                        },
                        onLeave = {
                            RangemoLog.event("ui: disclaimer declined")
                            finish()
                        },
                    )
                    return@RangemoTheme
                }
                if (screen == Screen.DISCLAIMER) {
                    DisclaimerScreen(onAccept = null, onLeave = { screen = Screen.HOME })
                    return@RangemoTheme
                }
                val state by repository.state.collectAsStateWithLifecycle()
                val sharingState by sharing.uiState.collectAsStateWithLifecycle()
                val followerState by follower.uiState.collectAsStateWithLifecycle()
                val activeFollowerEscalation by follower.activeEscalation.collectAsStateWithLifecycle()
                val updateAvailable by updateChecker.updateAvailable.collectAsStateWithLifecycle()
                if (screen == Screen.MEAL) {
                    MealScreen(
                        state = state,
                        onBack = { screen = Screen.HOME },
                        onMeal = { grams ->
                            repository.onBolusTapped(grams)
                            Camaps.openForMeal(this, state.camapsPackage, grams)
                            screen = Screen.HOME
                        },
                        onOtherMeal = {
                            repository.onBolusTapped()
                            Camaps.openForMealEntry(this, state.camapsPackage)
                            screen = Screen.HOME
                        },
                        onAddMeal = { kind ->
                            Camaps.openForAddMeal(this, state.camapsPackage, kind)
                            screen = Screen.HOME
                        },
                    )
                    return@RangemoTheme
                }
                if (screen == Screen.EVENT_HISTORY) {
                    val zone = java.time.ZoneId.systemDefault()
                    val personName = state.followingName?.takeIf { state.followerMode }
                    EventHistoryScreen(
                        events = state.events,
                        readings = state.readings,
                        unit = state.unit,
                        followerMode = state.followerMode,
                        followingName = personName,
                        zone = zone,
                        onSaveCsv = {
                            val name = app.rangemo.core.HistoryExport.fileName(System.currentTimeMillis(), zone, personName)
                            try {
                                createHistoryCsv.launch(name)
                            } catch (e: android.content.ActivityNotFoundException) {
                                RangemoLog.failure(e, "history: no file picker available; falling back to share")
                                val snapshotReadings = state.readings
                                val snapshotEvents = state.events
                                Thread {
                                    val csv = app.rangemo.core.HistoryExport.toCsv(snapshotReadings, snapshotEvents, zone)
                                    runOnUiThread { HistoryExporter.shareCsv(this, csv, name) }
                                }.start()
                            }
                        },
                        onShareCsv = {
                            val name = app.rangemo.core.HistoryExport.fileName(System.currentTimeMillis(), zone, personName)
                            val snapshotReadings = state.readings
                            val snapshotEvents = state.events
                            Thread {
                                val csv = app.rangemo.core.HistoryExport.toCsv(snapshotReadings, snapshotEvents, zone)
                                runOnUiThread { HistoryExporter.shareCsv(this, csv, name) }
                            }.start()
                        },
                        onBack = { screen = Screen.HOME },
                    )
                    return@RangemoTheme
                }
                if (screen == Screen.WEEKLY_REPORT) {
                    val zone = java.time.ZoneId.systemDefault()
                    val summary = androidx.compose.runtime.remember(state.readings, state.treatments, state.unit) {
                        app.rangemo.core.WeeklyReport.generate(
                            readings = state.readings,
                            now = System.currentTimeMillis(),
                            zone = zone,
                            unit = state.unit,
                            treatments = state.treatments,
                        )
                    }
                    WeeklyReportScreen(
                        summary = summary,
                        unit = state.unit,
                        zone = zone,
                        onShare = {
                            val text = app.rangemo.core.WeeklyReport.formatText(summary, state.unit, zone)
                            WeeklyReports.share(this, text)
                        },
                        onBack = { screen = Screen.HOME },
                    )
                    return@RangemoTheme
                }
                if (screen == Screen.SETTINGS) {
                    SettingsScreen(
                        unit = state.unit,
                        onSetUnit = repository::setUnit,
                        onBack = {
                            settingsInitialDialog = null
                            inviteDraft = null
                            screen = Screen.HOME
                        },
                        lowAlertConfig = state.lowConfig,
                        onSetLowAlertConfig = repository::setLowAlertConfig,
                        highAlertConfig = state.highConfig,
                        onSetHighAlertConfig = repository::setHighAlertConfig,
                        ketoneConfig = state.ketoneConfig,
                        onSetKetoneConfig = repository::setKetoneConfig,
                        autoReadPumpInfoOnTreat = state.autoReadPumpInfoOnTreat,
                        onSetAutoReadPumpInfoOnTreat = repository::setAutoReadPumpInfoOnTreat,
                        alertMessages = state.alertMessages,
                        onSetAlertMessages = repository::setAlertMessages,
                        alertSoundConfig = state.alertSoundConfig,
                        onSetAlertSoundConfig = repository::setAlertSoundConfig,
                        swipeSnoozeMinutes = state.swipeSnoozeMinutes,
                        onSetSwipeSnoozeMinutes = repository::setSwipeSnoozeMinutes,
                        mealPresets = state.mealPresets,
                        onSetMealPresets = repository::setMealPresets,
                        mealReminderRules = mealReminderRules,
                        formatTime = ::formatTime,
                        onToggleMealRule = { rule, on ->
                            mealReminderRules = MealReminders.updateRule(this, rule.copy(enabled = on))
                        },
                        onPickMealRuleTime = ::pickMealRuleTime,
                        onToggleMealRuleDay = { rule, day ->
                            val days = if (day in rule.days) rule.days - day else rule.days + day
                            mealReminderRules = MealReminders.updateRule(this, rule.copy(days = days))
                        },
                        onDeleteMealRule = { rule ->
                            mealReminderRules = MealReminders.deleteRule(this, rule.id)
                        },
                        onAddMealRule = ::addMealRule,
                        calendarMealsOn = calendarMealsOn,
                        onCalendarMealsOn = ::setCalendarMeals,
                        restaurantArrivalOn = restaurantArrivalOn,
                        restaurantSummary = restaurantSummary,
                        restaurantDwellMinutes = restaurantDwellMinutes,
                        restaurantPromptMessage = restaurantPromptMessage,
                        restaurantNeedsBackground = !restaurantBackgroundAllowed,
                        restaurantLocationAllowed = restaurantLocationAllowed,
                        calendarAllowed = CalendarMealReminders.permitted(this),
                        restaurantAvailable = RestaurantReminders.AVAILABLE,
                        ignoredRestaurantCount = ignoredRestaurantCount,
                        onRestaurantArrivalOn = ::setRestaurantArrival,
                        onRestaurantDwellMinutes = { minutes ->
                            RestaurantReminders.setDwellMinutes(this, minutes)
                            refreshRestaurantState()
                        },
                        onRestaurantPromptMessage = { message ->
                            RestaurantReminders.setPromptMessage(this, message)
                            refreshRestaurantState()
                        },
                        onAllowRestaurantBackground = ::requestRestaurantBackground,
                        onClearIgnoredRestaurants = {
                            RestaurantReminders.clearIgnoredPlaces(this)
                            refreshRestaurantState()
                        },
                        remindersOnTime = remindersOnTime,
                        onAllowRemindersOnTime = ::openExactAlarmSettings,
                        weeklyReportOn = weeklyReportOn,
                        weeklyReportDay = weeklyReportDay,
                        weeklyReportTime = formatTime(weeklyReportTime),
                        onWeeklyReportOn = { on ->
                            WeeklyReports.set(this, on, weeklyReportDay, weeklyReportTime)
                            weeklyReportOn = on
                        },
                        onPickWeeklyReportDay = { day ->
                            weeklyReportDay = day
                            WeeklyReports.set(this, weeklyReportOn, day, weeklyReportTime)
                        },
                        onPickWeeklyReportTime = ::pickWeeklyReportTime,
                        timelyInsightsOn = timelyInsightsOn,
                        onTimelyInsightsOn = { on ->
                            repository.setTimelyInsightsEnabled(on)
                            timelyInsightsOn = on
                        },
                        shortcutsOn = shortcutsOn,
                        onOpenShortcutsSettings = ::openAccessibilitySettings,
                        onOpenAppInfo = ::openAppInfo,
                        onOpenCamapsNotifications = { Camaps.openNotificationSettings(this, state.camapsPackage) },
                        onOpenCamaps = { Camaps.open(this, state.camapsPackage) },
                        onTestAlert = ::testAlert,
                        sharingState = sharingState,
                        onStartSharing = { url, phone ->
                            sharing.startSharing(url, phone, state).exceptionOrNull()?.message
                        },
                        onSetSharingPaused = { paused -> sharing.setPaused(paused, state) },
                        onSaveFamilyPhone = sharing::setFamilyPhone,
                        onCopyInviteLink = ::copyInviteLink,
                        onShareInviteLink = ::shareInviteLink,
                        onStopSharing = sharing::stopAndRevoke,
                        onRetryRevoke = sharing::retryPendingRevocation,
                        followerState = followerState,
                        onSelectPrimaryMode = follower::switchToPrimary,
                        onSelectFollowerMode = follower::enterFollowerModeUnpaired,
                        onPairFollower = { uri, name, phone ->
                            val result = follower.pair(uri, name, phone)
                            if (result.isSuccess) inviteDraft = null
                            result.exceptionOrNull()?.message
                        },
                        onSaveFollowerDetails = follower::setPersonDetails,
                        onStopFollowing = follower::stopFollowing,
                        onSetFollowerAlertConfig = follower::setAlertConfig,
                        followerPromptsDismissed = followerDismissed.any || liveUpdatesDismissed,
                        onResetFollowerPrompts = ::resetFollowerDismissedPrompts,
                        initialInviteUri = inviteDraft,
                        initialDialog = settingsInitialDialog,
                    )
                    return@RangemoTheme
                }
                HomeScreen(
                    state = state,
                    listenerAllowed = listenerAllowed,
                    notificationsAllowed = notificationsAllowed,
                    onAllowListener = ::openListenerSettings,
                    onAllowNotifications = { requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    onOpenCamaps = { Camaps.open(this, state.camapsPackage) },
                    onMeal = { grams ->
                        repository.onBolusTapped(grams)
                        Camaps.openForMeal(this, state.camapsPackage, grams)
                    },
                    onMode = { mode ->
                        when (mode) {
                            app.rangemo.core.CamapsGoal.BOOST -> repository.onBoostTapped()
                            app.rangemo.core.CamapsGoal.EASE_OFF -> repository.onEaseOffTapped()
                        }
                        Camaps.openForMode(this, state.camapsPackage, mode)
                    },
                    onOtherMeal = {
                        repository.onBolusTapped()
                        Camaps.openForMealEntry(this, state.camapsPackage)
                    },
                    onTreat = { startActivity(TreatActivity.intent(this)) },
                    onMealScreen = { screen = Screen.MEAL },
                    suggestShortcuts = suggestShortcuts,
                    onDismissShortcuts = ::dismissShortcutsSuggestion,
                    version = BuildConfig.VERSION_NAME,
                    onSourceCode = ::openSourceCode,
                    onPrivacyPolicy = ::openPrivacyPolicy,
                    onReportBug = { Thread { BugReport.share(this) }.start() },
                    onShowDisclaimer = { screen = Screen.DISCLAIMER },
                    onOpenAppInfo = ::openAppInfo,
                    onGetLatest = if (updateChecker.alwaysShowMenuItem || updateAvailable) {
                        { updateChecker.openUpdate(this) }
                    } else {
                        null
                    },
                    updateAvailable = updateAvailable,
                    onKnownIssues = ::openKnownIssues,
                    shortcutsOn = shortcutsOn,
                    onOpenShortcutsSettings = ::openAccessibilitySettings,
                    onWeeklyReport = { screen = Screen.WEEKLY_REPORT },
                    onDismissInsight = { repository.dismissActiveInsight() },
                    onEventHistory = { screen = Screen.EVENT_HISTORY },
                    onSettings = { settingsInitialDialog = null; screen = Screen.SETTINGS },
                    alertsSilenced = alertsSilenced,
                    lowSilenced = lowSilenced,
                    urgentLowSilenced = urgentLowSilenced,
                    veryHighSilenced = veryHighSilenced,
                    alarmVolumeMuted = alarmVolumeMuted,
                    dndBlocksAlarms = dndBlocksAlarms,
                    fullScreenAllowed = fullScreenAllowed,
                    exactAlarmsAllowed = remindersOnTime,
                    batteryUnrestricted = batteryUnrestricted,
                    unusedAppRestrictionsDisabled = unusedAppRestrictionsDisabled,
                    liveUpdatesAllowed = liveUpdatesAllowed || liveUpdatesDismissed,
                    onAllowFullScreen = ::openFullScreenSettings,
                    onOpenAlertSettings = ::openAlertSettings,
                    onOpenLowSettings = ::openLowSettings,
                    onOpenUrgentLowSettings = ::openUrgentLowSettings,
                    onOpenVeryHighSettings = ::openVeryHighSettings,
                    onOpenSoundSettings = ::openSoundSettings,
                    onOpenDndSettings = ::openDndSettings,
                    onAllowExactAlarms = ::openExactAlarmSettings,
                    onOpenBatterySettings = ::openBatterySettings,
                    onOpenUnusedAppSettings = ::openUnusedAppSettings,
                    onOpenLiveUpdatesSettings = ::openLiveUpdatesSettings,
                    onDismissLiveUpdates = ::dismissLiveUpdatesSuggestion,
                    onReconnectListener = ::reconnectListener,
                    onMinimizeCamaps = { Camaps.openChannelSettings(this, state.camapsPackage, state.camapsChannelId) },
                    onTreated = { repository.recordTreatment(System.currentTimeMillis()) },
                    sharingFailing = sharingState.failing,
                    onOpenSharingSettings = {
                        settingsInitialDialog = SETTINGS_DIALOG_SHARING
                        screen = Screen.SETTINGS
                    },
                    followerState = followerState,
                    followerDismissed = followerDismissed,
                    onFollowSomeone = {
                        follower.enterFollowerModeUnpaired()
                        settingsInitialDialog = SETTINGS_DIALOG_FOLLOWER_CONNECTION
                        screen = Screen.SETTINGS
                    },
                    onRefreshFollower = { follower.pollNow() },
                    onOpenFollowerSettings = {
                        settingsInitialDialog = SETTINGS_DIALOG_FOLLOWER_CONNECTION
                        screen = Screen.SETTINGS
                    },
                    onDismissFollowerNotifications = { dismissFollowerPrompt(KEY_FOLLOWER_NOTIFICATIONS_DISMISSED) },
                    onDismissFollowerAlertsSilenced = { dismissFollowerPrompt(KEY_FOLLOWER_ALERTS_SILENCED_DISMISSED) },
                    onDismissFollowerFullScreen = { dismissFollowerPrompt(KEY_FOLLOWER_FULL_SCREEN_DISMISSED) },
                    onDismissFollowerReliability = { dismissFollowerPrompt(KEY_FOLLOWER_RELIABILITY_DISMISSED) },
                    activeFollowerAlertTitle = activeFollowerEscalation?.let { esc ->
                        app.rangemo.core.FollowerEscalationPolicy.message(
                            personName = followerState.personName,
                            decision = esc,
                            latest = state.latest,
                            unit = state.unit,
                            now = follower.nowMillis(),
                        ).title
                    },
                    onDismissFollowerAlert = activeFollowerEscalation?.let { esc ->
                        { follower.dismissEscalation(esc.tier, esc.alertSince) }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (disclaimerAccepted) {
            updateChecker.onAppOpen()
            if (follower.isFollowerMode()) {
                follower.pollNow()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (disclaimerAccepted && isChangingConfigurations) {
            updateChecker.skipNextOpen()
        }
    }

    override fun onResume() {
        super.onResume()
        listenerAllowed = packageName in NotificationManagerCompat.getEnabledListenerPackages(this)
        notificationsAllowed =
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        shortcutsOn = CamapsShortcuts.enabled(this)
        alertsSilenced = StatusNotifier.alertsSilenced(this)
        lowSilenced = StatusNotifier.lowSilenced(this)
        urgentLowSilenced = StatusNotifier.urgentLowSilenced(this)
        veryHighSilenced = StatusNotifier.veryHighSilenced(this)
        alarmVolumeMuted = Reliability.alarmVolumeMuted(this)
        dndBlocksAlarms = Reliability.dndBlocksAlarms(this)
        mealReminderRules = MealReminders.rules(this)
        calendarMealsOn = CalendarMealReminders.enabled(this) && CalendarMealReminders.permitted(this)
        refreshRestaurantState()
        weeklyReportOn = WeeklyReports.enabled(this)
        weeklyReportDay = WeeklyReports.day(this)
        weeklyReportTime = WeeklyReports.time(this)
        timelyInsightsOn = TimelyInsightsStore.enabled(this)
        repository.pruneActiveInsight()
        remindersOnTime = Alarms.exactAllowed(this)
        fullScreenAllowed = getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()
        batteryUnrestricted = Reliability.batteryUnrestricted(this)
        unusedAppRestrictionsDisabled = Reliability.unusedAppRestrictionsDisabled(this)
        liveUpdatesAllowed = Reliability.liveUpdatesAllowed(this)
        val uiPrefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        liveUpdatesDismissed = uiPrefs.getBoolean(KEY_LIVE_UPDATES_DISMISSED, false)
        followerDismissed = loadFollowerDismissed(uiPrefs)
        suggestShortcuts = !shortcutsOn && !uiPrefs.getBoolean(KEY_SHORTCUTS_DISMISSED, false)
        RangemoLog.event(
            "ui: resumed; notification access %s, notifications %s, CamAPS FX shortcuts %s, alerts silenced %s, " +
                "low silenced %s, urgent low silenced %s, very high silenced %s, alarm muted %s, DND blocks alarms %s, " +
                "exact alarms %s, battery unrestricted %s, unused restrictions off %s, live updates %s",
            listenerAllowed, notificationsAllowed, shortcutsOn, alertsSilenced,
            lowSilenced, urgentLowSilenced, veryHighSilenced, alarmVolumeMuted, dndBlocksAlarms,
            remindersOnTime, batteryUnrestricted, unusedAppRestrictionsDisabled, liveUpdatesAllowed,
        )
    }

    /** "Not now" on the CamAPS FX shortcuts card: don't suggest it again (Settings still has it). */
    private fun dismissShortcutsSuggestion() {
        RangemoLog.event("ui: CamAPS FX shortcuts suggestion dismissed")
        getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit().putBoolean(KEY_SHORTCUTS_DISMISSED, true).apply()
        suggestShortcuts = false
    }

    /** "Not now" on the Live Updates card: don't suggest it again (it's optional, and some OEMs lack the toggle). */
    private fun dismissLiveUpdatesSuggestion() {
        RangemoLog.event("ui: Live Updates suggestion dismissed")
        getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit().putBoolean(KEY_LIVE_UPDATES_DISMISSED, true).apply()
        liveUpdatesDismissed = true
    }

    private fun loadFollowerDismissed(prefs: android.content.SharedPreferences) = FollowerDismissedPrompts(
        notifications = prefs.getBoolean(KEY_FOLLOWER_NOTIFICATIONS_DISMISSED, false),
        alertsSilenced = prefs.getBoolean(KEY_FOLLOWER_ALERTS_SILENCED_DISMISSED, false),
        fullScreen = prefs.getBoolean(KEY_FOLLOWER_FULL_SCREEN_DISMISSED, false),
        reliability = prefs.getBoolean(KEY_FOLLOWER_RELIABILITY_DISMISSED, false),
    )

    /** "Not now" on an optional Follower permission prompt: hide it persistently without nagging. */
    private fun dismissFollowerPrompt(key: String) {
        RangemoLog.event("ui: follower permission prompt dismissed (%s)", key)
        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        prefs.edit().putBoolean(key, true).apply()
        followerDismissed = loadFollowerDismissed(prefs)
    }

    /** Restores skipped Follower permission prompts from Settings if the user changes their mind. */
    private fun resetFollowerDismissedPrompts() {
        RangemoLog.event("ui: follower permission prompts restored")
        getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit()
            .remove(KEY_FOLLOWER_NOTIFICATIONS_DISMISSED)
            .remove(KEY_FOLLOWER_ALERTS_SILENCED_DISMISSED)
            .remove(KEY_FOLLOWER_FULL_SCREEN_DISMISSED)
            .remove(KEY_FOLLOWER_RELIABILITY_DISMISSED)
            .remove(KEY_LIVE_UPDATES_DISMISSED)
            .apply()
        followerDismissed = FollowerDismissedPrompts()
        liveUpdatesDismissed = false
        android.widget.Toast.makeText(this, "Permission prompts restored", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun openSourceCode() {
        RangemoLog.event("ui: opening the source code")
        launch("the source code", Intent(Intent.ACTION_VIEW, android.net.Uri.parse(SOURCE_URL)))
    }

    private fun openPrivacyPolicy() {
        RangemoLog.event("ui: opening the privacy policy")
        launch("the privacy policy", Intent(Intent.ACTION_VIEW, android.net.Uri.parse(PRIVACY_URL)))
    }

    /** Open issues on GitHub: what's known to be wrong, and whether a report is already filed. */
    private fun openKnownIssues() {
        RangemoLog.event("ui: opening known issues")
        launch("known issues", Intent(Intent.ACTION_VIEW, android.net.Uri.parse(KNOWN_ISSUES_URL)))
    }

    companion object {
        const val EXTRA_SCREEN = "app.rangemo.screen"
        const val KNOWN_ISSUES_URL = "https://github.com/mikelward/rangemo/issues"
        const val SOURCE_URL = "https://github.com/mikelward/rangemo"
        /** docs/PRIVACY.md on GitHub, the privacy policy the Play listing links to too. */
        const val PRIVACY_URL = "https://github.com/mikelward/rangemo/blob/main/docs/PRIVACY.md"
        private const val PREFS_UI = "ui"
        private const val KEY_SHORTCUTS_DISMISSED = "shortcuts_suggestion_dismissed"
        private const val KEY_LIVE_UPDATES_DISMISSED = "live_updates_suggestion_dismissed"
        private const val KEY_FOLLOWER_NOTIFICATIONS_DISMISSED = "follower_notifications_dismissed"
        private const val KEY_FOLLOWER_ALERTS_SILENCED_DISMISSED = "follower_alerts_silenced_dismissed"
        private const val KEY_FOLLOWER_FULL_SCREEN_DISMISSED = "follower_full_screen_dismissed"
        private const val KEY_FOLLOWER_RELIABILITY_DISMISSED = "follower_reliability_dismissed"
    }

    private fun requestedScreen(intent: Intent?): Screen? =
        intent?.getStringExtra(EXTRA_SCREEN)?.let { name -> Screen.entries.firstOrNull { it.name == name } }

    private fun requestedInviteUri(intent: Intent?): String? {
        val data = intent?.data ?: return null
        return if (data.scheme == "rangemo" && data.host == "follow") data.toString() else null
    }

    /** Turning calendar meals on asks for calendar access first, if needed. */
    private fun setCalendarMeals(on: Boolean) {
        if (on && !CalendarMealReminders.permitted(this)) {
            requestCalendar.launch(Manifest.permission.READ_CALENDAR)
            return
        }
        CalendarMealReminders.set(this, on)
        calendarMealsOn = on
    }

    /** Turning restaurant arrival on asks for fine then background location after disclosure. */
    private fun setRestaurantArrival(on: Boolean) {
        if (on && !RestaurantReminders.foregroundPermitted(this)) {
            requestLocation.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
            return
        }
        RestaurantReminders.set(this, on)
        refreshRestaurantState()
        if (on && !RestaurantReminders.backgroundPermitted(this)) {
            requestRestaurantBackground()
        }
    }

    private fun requestRestaurantBackground() {
        requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    private fun refreshRestaurantState() {
        restaurantLocationAllowed = RestaurantReminders.foregroundPermitted(this)
        restaurantArrivalOn = RestaurantReminders.enabled(this) && restaurantLocationAllowed
        restaurantBackgroundAllowed = RestaurantReminders.backgroundPermitted(this)
        restaurantSummary = RestaurantReminders.statusSummary(this)
        restaurantDwellMinutes = RestaurantReminders.dwellMinutes(this)
        restaurantPromptMessage = RestaurantReminders.promptMessage(this)
        ignoredRestaurantCount = RestaurantReminders.ignoredCount(this)
    }

    /** A local time in the phone's 12- or 24-hour format. */
    private fun formatTime(time: java.time.LocalTime): String = android.text.format.DateFormat.getTimeFormat(this).format(
        java.util.Date.from(time.atDate(java.time.LocalDate.now()).atZone(java.time.ZoneId.systemDefault()).toInstant()),
    )

    private fun pickMealRuleTime(rule: app.rangemo.core.MealReminderRule) {
        android.app.TimePickerDialog(
            this,
            { _, hour, minute ->
                mealReminderRules = MealReminders.updateRule(this, rule.copy(time = java.time.LocalTime.of(hour, minute)))
            },
            rule.time.hour,
            rule.time.minute,
            android.text.format.DateFormat.is24HourFormat(this),
        ).show()
    }

    private fun addMealRule() {
        val suggested = if (mealReminderRules.any { it.time == app.rangemo.core.MealReminder.DEFAULT_TIME }) {
            java.time.LocalTime.of(12, 0)
        } else {
            app.rangemo.core.MealReminder.DEFAULT_TIME
        }
        android.app.TimePickerDialog(
            this,
            { _, hour, minute ->
                mealReminderRules = MealReminders.addRule(this, java.time.LocalTime.of(hour, minute))
            },
            suggested.hour,
            suggested.minute,
            android.text.format.DateFormat.is24HourFormat(this),
        ).show()
    }

    private fun pickWeeklyReportTime() {
        android.app.TimePickerDialog(
            this,
            { _, hour, minute ->
                weeklyReportTime = java.time.LocalTime.of(hour, minute)
                WeeklyReports.set(this, weeklyReportOn, weeklyReportDay, weeklyReportTime)
            },
            weeklyReportTime.hour,
            weeklyReportTime.minute,
            android.text.format.DateFormat.is24HourFormat(this),
        ).show()
    }

    /** "Alarms & reminders" for Rangemo, so reminders go off on time. */
    private fun openExactAlarmSettings() {
        RangemoLog.event("ui: opening alarms and reminders settings")
        launch(
            "Alarms & reminders",
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.fromParts("package", packageName, null)),
        )
    }

    /** Android 14+'s "Full screen intents" page for Rangemo. */
    private fun openFullScreenSettings() {
        RangemoLog.event("ui: opening full screen intent settings")
        launch(
            "full screen settings",
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.fromParts("package", packageName, null)),
        )
    }

    /** Rangemo's alerts channel, where the user can raise its importance again. */
    private fun openAlertSettings() {
        RangemoLog.event("ui: opening alert channel settings")
        launch(
            "alert settings",
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, StatusNotifier.CHANNEL_ALERTS),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }

    /** Rangemo's low channel, where the user can raise its importance again. */
    private fun openLowSettings() {
        RangemoLog.event("ui: opening low channel settings")
        launch(
            "low settings",
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, StatusNotifier.CHANNEL_LOW),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }

    /** Rangemo's urgent low channel, where the user can raise its importance again. */
    private fun openUrgentLowSettings() {
        RangemoLog.event("ui: opening urgent low channel settings")
        launch(
            "urgent low settings",
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, StatusNotifier.CHANNEL_URGENT),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }

    /** Rangemo's very high channel, where the user can raise its importance again. */
    private fun openVeryHighSettings() {
        RangemoLog.event("ui: opening very high channel settings")
        launch(
            "very high settings",
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, StatusNotifier.CHANNEL_VERY_HIGH),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        )
    }

    /** Sound settings, so the user can turn the alarm volume back up. */
    private fun openSoundSettings() {
        RangemoLog.event("ui: opening sound settings")
        launch("sound settings", Intent(Settings.ACTION_SOUND_SETTINGS))
    }

    /** Battery optimization settings (no Play-restricted permission), falling back to App info. */
    private fun openBatterySettings() {
        RangemoLog.event("ui: opening battery settings")
        launch(
            "battery settings",
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)),
        )
    }

    /** Unused-app restrictions ("Pause app activity if unused"), falling back to App info. */
    private fun openUnusedAppSettings() {
        RangemoLog.event("ui: opening unused app restrictions settings")
        launch(
            "app settings",
            Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, android.net.Uri.fromParts("package", packageName, null)),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)),
        )
    }

    /** Do Not Disturb settings, so the user can allow alarms through DND. */
    private fun openDndSettings() {
        RangemoLog.event("ui: opening Do Not Disturb settings")
        launch(
            "Do Not Disturb settings",
            Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS),
            Intent(Settings.ACTION_SOUND_SETTINGS),
        )
    }

    /** Android 16+ Live Update (promoted notifications) settings, falling back to app notifications. */
    private fun openLiveUpdatesSettings() {
        RangemoLog.event("ui: opening Live Update settings")
        val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA) {
            launch(
                "Live Update settings",
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                fallback,
            )
        } else {
            launch("Live Update settings", fallback)
        }
    }

    /** Asks Android to rebind the notification listener when access is on but it is disconnected. */
    private fun reconnectListener() {
        RangemoLog.event("ui: requesting notification listener rebind")
        Reliability.requestListenerRebind(this)
        android.widget.Toast.makeText(this, "Reconnecting to CamAPS FX…", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Fires a test notification for [kind] from Settings → Test alerts (SPEC.md §4.17). */
    private fun testAlert(kind: TestAlert) {
        RangemoLog.event("ui: testing alert %s", kind)
        if (!notificationsAllowed) {
            android.widget.Toast.makeText(this, "Allow notifications first to test alerts.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        StatusNotifier(this).showTestAlert(kind)
    }

    /** Copies the E2EE follower invite URI with Android's sensitive-content flag so clipboard overlays hide it. */
    private fun copyInviteLink(uri: String) {
        val clip = android.content.ClipData.newPlainText("Rangemo invite link", uri).apply {
            description.extras = android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
        RangemoLog.event("sharing: invite link copied")
        android.widget.Toast.makeText(this, "Invite link copied. Send it privately.", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Opens Android's share sheet to send the E2EE follower invite URI privately. */
    private fun shareInviteLink(uri: String) {
        RangemoLog.event("sharing: sharing invite link")
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Rangemo follower invite")
            .putExtra(Intent.EXTRA_TEXT, uri)
        launch("the share sheet", Intent.createChooser(send, "Share follower invite"))
    }

    /** Accessibility settings, where the user turns CamAPS FX shortcuts on or off. */
    private fun openAccessibilitySettings() {
        RangemoLog.event("ui: opening accessibility settings for CamAPS FX shortcuts")
        launch("Accessibility settings", Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /** App info, where Android 13+ hides "Allow restricted settings" for sideloaded apps. */
    private fun openAppInfo() {
        RangemoLog.event("ui: opening app info for restricted settings")
        launch(
            "App info",
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)),
        )
    }

    private fun openListenerSettings() {
        RangemoLog.event("ui: opening notification access settings")
        val component = ComponentName(this, CamapsListener::class.java).flattenToString()
        launch(
            "notification access settings",
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component),
            // Some phones have no page for one app: the list of all.
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
        )
    }

    /**
     * Opens the first of [intents] the phone can, e.g. a settings page, then a
     * broader one. With none (no browser, a missing settings page), says so
     * instead of crashing.
     */
    private fun launch(what: String, vararg intents: Intent) {
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (e: android.content.ActivityNotFoundException) {
                RangemoLog.failure(e, "ui: nothing opens %s", intent.action)
            }
        }
        android.widget.Toast.makeText(this, "Couldn't open $what on this phone.", android.widget.Toast.LENGTH_LONG).show()
    }
}
