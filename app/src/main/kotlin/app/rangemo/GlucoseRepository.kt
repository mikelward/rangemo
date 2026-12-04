package app.rangemo

import app.rangemo.core.RangemoLog
import android.content.Context
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.AlertKind
import app.rangemo.core.AlertMessages
import app.rangemo.core.AlertPolicy
import app.rangemo.core.CamapsMode
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.RangeSide
import app.rangemo.core.side
import app.rangemo.core.CamapsStatus
import app.rangemo.core.EventLog
import app.rangemo.core.EventSource
import app.rangemo.core.EventType
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.HistoryEvent
import app.rangemo.core.ModeObservation
import app.rangemo.core.ObservedBolus
import app.rangemo.core.Reading
import app.rangemo.core.ReadingLog
import app.rangemo.core.HighAlert
import app.rangemo.core.HighAlertConfig
import app.rangemo.core.BackInRange
import app.rangemo.core.LowAlert
import app.rangemo.core.LowAlertConfig
import app.rangemo.core.Trend
import app.rangemo.core.TrendCalculator
import app.rangemo.core.UrgentLow
import app.rangemo.core.Treatment
import app.rangemo.core.VeryHigh
import app.rangemo.core.aboveThreshold
import app.rangemo.core.aboveThresholdSince
import app.rangemo.core.minutesText
import app.rangemo.core.belowThreshold
import app.rangemo.core.isLow
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class GlucoseState(
    val readings: List<Reading> = emptyList(),
    val trend: Trend? = null,
    val status: CamapsStatus? = null,
    val statusTime: Long? = null,
    val camapsPackage: String? = null,
    val lastDump: NotificationDump? = null,
    /** The channel of CamAPS FX's "My diabetes info", once a reading has come from it. */
    val camapsChannelId: String? = null,
    val camapsChannelImportance: Int? = null,
    val listenerConnected: Boolean = false,
    /** "Treated" times, oldest first, for the last 90 days (SPEC.md §4.10). */
    val treatments: List<Long> = emptyList(),
    /** Alerts, actions, and loop state changes, oldest first, for the last 90 days (SPEC.md §4.21). */
    val events: List<HistoryEvent> = emptyList(),
    /** How glucose is shown; readings are kept in mmol/L whatever this is. */
    val unit: GlucoseUnit = GlucoseUnit.MMOL,
    /** User-configurable low alert thresholds (SPEC.md §4.8). */
    val lowConfig: LowAlertConfig = LowAlertConfig(),
    /** User-configurable high alert thresholds (SPEC.md §4.18). */
    val highConfig: HighAlertConfig = HighAlertConfig(),
    /** User-customizable prompt text for main glucose alarms (SPEC.md §4.8, §4.18). */
    val alertMessages: AlertMessages = AlertMessages(),
    /** User-configurable alert sound and looping settings (SPEC.md §4.15). */
    val alertSoundConfig: app.rangemo.core.AlertSoundConfig = app.rangemo.core.AlertSoundConfig(),
    /** Minutes an alert snoozes when swiped away without acting (SPEC.md §4.8, §4.18). */
    val swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
    /** Active Boost or Ease-off countdown observed on CamAPS FX's home screen (SPEC.md §4.6). */
    val activeMode: ActiveCamapsMode? = null,
    /** Currently active recurring-pattern insight card shown on the home screen (SPEC.md §4.16). */
    val activeInsight: app.rangemo.core.TimelyInsight? = null,
    /** True when Rangemo is following someone via relay instead of reading local CamAPS FX notifications. */
    val followerMode: Boolean = false,
    /** Display name of the person being followed in Follower mode. */
    val followingName: String? = null,
    /** On-device last-changed timestamps for infusion site, insulin, and sensor. */
    val supplies: app.rangemo.core.SupplyState = app.rangemo.core.SupplyState(),
    /** Active CamAPS FX Auto mode issue (Off, or Attempting for 15+ min), if any. */
    val autoModeIssue: app.rangemo.core.AutoModeIssue? = null,
    /** Timestamp of the last CamAPS FX notification that actually included an Auto mode state. */
    val autoModeTime: Long? = null,
    /** Configurable blood ketone caution and urgent thresholds (mmol/L). */
    val ketoneConfig: app.rangemo.core.KetoneConfig = app.rangemo.core.KetoneConfig(),
    /** User-configurable quick-pick meal bolus carb amounts (SPEC.md §4.5, §4.9, §4.15). */
    val mealPresets: app.rangemo.core.MealPresets = app.rangemo.core.MealPresets(),
    /** Most recent CamAPS FX Information (`i`) snapshot (always aged/expired after 10 min). */
    val pumpInfo: app.rangemo.core.PumpInfoSnapshot? = null,
    /** Opt-in: automatically read CamAPS FX's Information dialog when opening Treat. */
    val autoReadPumpInfoOnTreat: Boolean = false,
) {
    val latest: Reading? get() = readings.lastOrNull()
}

/**
 * The readings, events and CamAPS status, on the device only: 90 days of readings in
 * `files/readings.csv` and events in `files/events.csv`, nothing sent anywhere unless
 * follower sharing is turned on (SPEC.md §5).
 */
class GlucoseRepository(
    context: Context,
    private val notifier: StatusNotifier,
    private val writer: Executor = Executors.newSingleThreadExecutor(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sharing: PrimarySyncManager? = null,
    initialFollowerMode: Boolean = false,
    initialFollowingName: String? = null,
    private val zone: () -> java.time.ZoneId = java.time.ZoneId::systemDefault,
) {
    private val appContext = context.applicationContext
    private val file = File(context.filesDir, "readings.csv")
    private val eventFile = File(context.filesDir, "events.csv")
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var log = load()
    private var eventLog = loadEvents()
    private val alertPrefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    /** When each kind last alerted, kept across restarts so a restart can't repeat one early. */
    private val lastAlerted: MutableMap<AlertKind, Long> = AlertKind.entries
        .mapNotNull { kind -> alertPrefs.getLong(kind.name, 0L).takeIf { it > 0 }?.let { kind to it } }
        .toMap(mutableMapOf())
    private val alerts = AlertPolicy(lastAlerted)
    private var shownAlert: AlertKind? = null
    /** When the reading behind [shownAlert] was taken, so it can be redrawn with the same expiry. */
    private var shownAlertTime: Long? = null
    private var modeExpiredDuringInit: Boolean = false
    private var attemptingSince: Long? = alertPrefs.getLong(KEY_AUTO_MODE_ATTEMPTING_SINCE, 0L).takeIf { it > 0L }
    private var lastAutoModeAlertAt: Long? = alertPrefs.getLong(KEY_AUTO_MODE_LAST_ALERT_AT, 0L).takeIf { it > 0L }

    private val _state: MutableStateFlow<GlucoseState> = run {
        val initialActiveMode = loadActiveMode(initialFollowerMode)
        val initialInsight = if (initialFollowerMode) null else TimelyInsightsStore.activeCard(appContext, clock())
        MutableStateFlow(
            GlucoseState(
                readings = log.all,
                trend = TrendCalculator.trend(log.all),
                unit = loadUnit(),
                treatments = loadTreatments(),
                events = eventLog.all,
                lowConfig = loadLowConfig(),
                highConfig = loadHighConfig(),
                alertMessages = loadAlertMessages(),
                alertSoundConfig = AlertSoundPrefs.load(appContext),
                swipeSnoozeMinutes = loadSwipeSnoozeMinutes(),
                activeMode = initialActiveMode,
                activeInsight = initialInsight,
                followerMode = initialFollowerMode,
                followingName = initialFollowingName,
                supplies = if (initialFollowerMode) app.rangemo.core.SupplyState() else loadSupplies(),
                ketoneConfig = loadKetoneConfig(),
                mealPresets = loadMealPresets(),
                autoReadPumpInfoOnTreat = settings.getBoolean(KEY_AUTO_READ_PUMP_INFO_ON_TREAT, false),
            ),
        )
    }
    val state: StateFlow<GlucoseState> = _state

    /** Switches between Primary and Follower mode, optionally clearing cached readings and events to avoid mixing people. */
    @Synchronized
    fun setFollowerMode(follower: Boolean, personName: String?, clearReadings: Boolean) {
        modeExpiredDuringInit = false
        if (follower || clearReadings) {
            TimelyInsightsStore.suspend(appContext)
            SwipeSnooze.cancelAll(appContext)
            if (follower) notifier.cancelAutoMode()
        }
        if (clearReadings) {
            log = ReadingLog()
            eventLog = EventLog()
            writer.execute {
                try {
                    if (file.exists() && !file.delete()) {
                        RangemoLog.warning("readings: couldn't delete readings file during mode switch")
                    }
                    if (eventFile.exists() && !eventFile.delete()) {
                        RangemoLog.warning("events: couldn't delete events file during mode switch")
                    }
                } catch (e: SecurityException) {
                    RangemoLog.failure(e, "readings: couldn't clear history files during mode switch")
                }
            }
            settings.edit()
                .remove(KEY_TREATMENTS)
                .remove(KEY_ACTIVE_MODE)
                .remove(KEY_ACTIVE_MODE_ENDS_AT)
                .apply()
            ActiveModeExpiry.schedule(appContext, null)
            notifier.cancelStatus()
        }
        _state.update { current ->
            if (clearReadings) {
                current.copy(
                    readings = emptyList(),
                    trend = null,
                    status = null,
                    statusTime = null,
                    camapsPackage = null,
                    lastDump = null,
                    camapsChannelId = null,
                    camapsChannelImportance = null,
                    treatments = emptyList(),
                    events = emptyList(),
                    activeMode = null,
                    activeInsight = null,
                    pumpInfo = null,
                    supplies = if (follower) app.rangemo.core.SupplyState() else loadSupplies(),
                    followerMode = follower,
                    followingName = personName,
                )
            } else {
                current.copy(
                    activeInsight = if (follower) null else current.activeInsight,
                    supplies = when {
                        !follower -> loadSupplies()
                        current.followerMode -> current.supplies
                        else -> app.rangemo.core.SupplyState()
                    },
                    followerMode = follower,
                    followingName = personName,
                )
            }
        }
        if (!clearReadings && _state.value.latest != null) {
            notifier.showStatus(_state.value, promote())
        }
    }

    /** Applies a decrypted snapshot fetched from the relay in Follower mode (read-only; never runs Primary alarms or uploads). */
    @Synchronized
    fun onFollowerSnapshot(snapshot: app.rangemo.core.SharedSnapshot, personName: String?) {
        if (!_state.value.followerMode) return
        val now = clock()
        var addedAny = false
        for (reading in snapshot.readings) {
            if (log.add(reading)) addedAny = true
        }
        val readings = log.all
        val trend = TrendCalculator.trend(readings)
        if (addedAny) save(log.encode())
        if (eventLog.merge(snapshot.events, now)) {
            saveEvents(eventLog.encode())
        }
        val cutoff = now - ReadingLog.RETENTION_MILLIS
        val mergedTreatments = (_state.value.treatments + snapshot.treatments)
            .filter { it >= cutoff }
            .distinct()
            .sorted()
        val activeMode = snapshot.activeMode?.takeIf { it.isActive(now) }
        settings.edit().apply {
            putString(KEY_TREATMENTS, mergedTreatments.joinToString(","))
            if (activeMode != null) {
                putString(KEY_ACTIVE_MODE, activeMode.mode.name)
                putLong(KEY_ACTIVE_MODE_ENDS_AT, activeMode.endsAtMillis)
            } else {
                remove(KEY_ACTIVE_MODE)
                remove(KEY_ACTIVE_MODE_ENDS_AT)
            }
        }.apply()
        val status = snapshot.autoMode?.let { mode ->
            CamapsStatus(
                mmol = snapshot.latest?.mmol,
                bound = snapshot.latest?.bound,
                unit = GlucoseUnit.MMOL,
                autoMode = mode,
            )
        }
        _state.update {
            it.copy(
                readings = readings,
                trend = trend,
                status = status,
                statusTime = snapshot.statusTime ?: snapshot.latest?.timeMillis,
                treatments = mergedTreatments,
                events = eventLog.all,
                activeMode = activeMode,
                followerMode = true,
                followingName = personName,
                pumpInfo = snapshot.pumpInfo,
                supplies = snapshot.supplies ?: app.rangemo.core.SupplyState(),
            )
        }
        ActiveModeExpiry.schedule(appContext, activeMode, now)
        notifier.showStatus(_state.value, promote())
    }

    /** Records an entry in the 90-day event history and optionally publishes an updated sharing snapshot. */
    @Synchronized
    fun recordEvent(event: HistoryEvent, publishReason: String? = null) {
        if (addEvent(event) && publishReason != null && !_state.value.followerMode) {
            sharing?.publishNow(_state.value, publishReason)
        }
    }

    /** Records that the user requested Help from an alarm or full-screen screen. */
    @Synchronized
    fun recordHelpRequested(now: Long = clock()) {
        addEvent(HistoryEvent(now, EventType.HELP))
    }

    /** Records that an alarm was swiped/snoozed without taking corrective action. */
    @Synchronized
    fun recordAlertSnoozed(alertLabel: String, snoozeMinutes: Int, now: Long = clock()) {
        recordEvent(
            HistoryEvent(now, EventType.ALERT_SNOOZED, detail = "$alertLabel ($snoozeMinutes min)"),
            publishReason = "alert_snoozed",
        )
    }

    /** Records final bolus/carb amounts observed directly in CamAPS FX (accessibility or bolus notification). */
    @Synchronized
    fun onCamapsBolusObserved(bolus: ObservedBolus) {
        if (_state.value.followerMode) return
        RangemoLog.event("bolus: observed from CamAPS FX (hasCarbs=%s, hasBolus=%s)", bolus.carbsGrams != null, bolus.bolusUnits != null)
        addEvent(
            HistoryEvent(
                timeMillis = bolus.timeMillis,
                type = EventType.BOLUS_DELIVERED,
                source = EventSource.CAMAPS,
                carbsGrams = bolus.carbsGrams,
                bolusUnits = bolus.bolusUnits,
            ),
        )
        sharing?.onCorrectiveAction(CorrectiveActionKind.BOLUS, bolus.timeMillis, _state.value)
    }

    private fun addEvent(event: HistoryEvent): Boolean {
        val changed = eventLog.add(event, now = maxOf(clock(), event.timeMillis))
        if (changed) {
            saveEvents(eventLog.encode())
            _state.update { it.copy(events = eventLog.all) }
        }
        return changed
    }

    /** Shows glucose in [unit] from now on, and redraws the status notification in it. */
    @Synchronized
    fun setUnit(unit: GlucoseUnit) {
        RangemoLog.event("settings: units %s", unit.label)
        settings.edit().putString(KEY_UNIT, unit.name).apply()
        _state.update { it.copy(unit = unit) }
        val current = _state.value
        val latest = current.latest ?: return
        val trend = current.trend
        val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
        val boostEndsAt = activeBoostEndsAt()
        notifier.showStatus(current, promote())
        if (current.followerMode) return
        // Redraw a shown alert in the new unit, quietly and with its original expiry.
        val time = shownAlertTime
        val redrawn = alerts.applying(latest, trend, unit, current.highConfig, highSince, current.lowConfig)
        // Only one still on screen: a dismissed alert must not come back.
        if (redrawn != null && time != null && redrawn.kind == shownAlert && notifier.alertShowing()) {
            notifier.showAlert(redrawn, time, quiet = true, boostActive = boostEndsAt != null)
        }
        // Likewise the low, urgent low, high and very high alarms, without restarting their sounds.
        redrawActiveAlarms(current)
    }

    /** Saves [config] (normalized) for Low and Urgent low alerts (SPEC.md §4.8). */
    @Synchronized
    fun setLowAlertConfig(config: LowAlertConfig) {
        val normalized = config.normalized()
        RangemoLog.event(
            "settings: low alerts <%s, urgent <%s, snooze %s min",
            normalized.lowMmol, normalized.urgentLowMmol, normalized.snoozeMinutes,
        )
        settings.edit()
            .putString(KEY_LOW_MMOL, normalized.lowMmol.toString())
            .putString(KEY_URGENT_LOW_MMOL, normalized.urgentLowMmol.toString())
            .putInt(KEY_LOW_SNOOZE_MINUTES, normalized.snoozeMinutes)
            .apply()
        _state.update { it.copy(lowConfig = normalized) }
        val current = _state.value
        val latest = current.latest ?: return
        val trend = current.trend
        var alertChanged = false
        if (!UrgentLow.isUrgent(latest, trend, normalized)) {
            notifier.cancelUrgentLow()
            UrgentLowAck.clear(appContext)
            if (sharing?.alerts?.clearUrgentLow() == true) alertChanged = true
        } else if (notifier.urgentLowShowing()) {
            val takeOver = UrgentLow.escalates(UrgentLowAck.alertingSince(appContext), latest.timeMillis)
            val minutes = UrgentLow.minutesUntil(latest, trend, normalized)
            notifier.showUrgentLow(
                latest,
                current.unit,
                minutesUntilUrgent = minutes,
                urgentLowMmol = normalized.urgentLowMmol,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes,
                quiet = true,
                fullScreen = takeOver,
                alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_URGENT),
            )
        }
        if (!latest.belowThreshold(normalized.lowMmol)) {
            notifier.cancelLow()
            LowAck.clear(appContext)
            if (sharing?.alerts?.clearLow() == true) alertChanged = true
        } else if (UrgentLow.isUrgent(latest, trend, normalized)) {
            notifier.cancelLow()
            if (sharing?.alerts?.clearLow() == true) alertChanged = true
        } else if (notifier.lowShowing()) {
            notifier.showLow(
                latest, trend, current.unit, lowMmol = normalized.lowMmol,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true,
                alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_LOW),
            )
        }
        val activeAlert = shownAlert ?: notifier.shownAlertKind()
        if (activeAlert == AlertKind.LOW_SOON && notifier.alertShowing()) {
            val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
            val updated = alerts.applying(latest, trend, current.unit, current.highConfig, highSince, normalized)
            if (updated?.kind == AlertKind.LOW_SOON && shownAlertTime != null) {
                notifier.showAlert(updated, shownAlertTime!!, quiet = true)
            } else {
                notifier.cancelAlert()
                shownAlert = null
                shownAlertTime = null
            }
        }
        notifier.showStatus(current, promote())
        if (alertChanged) {
            sharing?.publishNow(current, "low_alert_config")
        }
    }

    /** Saves [config] (normalized) for Stuck high and Very high alerts (SPEC.md §4.18). */
    @Synchronized
    fun setHighAlertConfig(config: HighAlertConfig) {
        val previous = _state.value.highConfig
        val normalized = config.normalized()
        RangemoLog.event(
            "settings: high alerts stuck >%s for %s min, help after %s min, very high >=%s, snooze %s min",
            normalized.stuckHighMmol, normalized.stuckHighMinutes, normalized.helpAfterMinutes,
            normalized.veryHighMmol, normalized.snoozeMinutes,
        )
        settings.edit()
            .putString(KEY_STUCK_HIGH_MMOL, normalized.stuckHighMmol.toString())
            .putInt(KEY_STUCK_HIGH_MINUTES, normalized.stuckHighMinutes)
            .putString(KEY_VERY_HIGH_MMOL, normalized.veryHighMmol.toString())
            .putInt(KEY_HIGH_SNOOZE_MINUTES, normalized.snoozeMinutes)
            .putInt(KEY_HIGH_HELP_AFTER_MINUTES, normalized.helpAfterMinutes)
            .apply()
        _state.update { it.copy(highConfig = normalized) }
        val current = _state.value
        val latest = current.latest ?: return
        val trend = current.trend
        val highSince = aboveThresholdSince(current.readings, normalized.stuckHighMmol)
        var alertChanged = false
        if (!latest.aboveThreshold(normalized.stuckHighMmol) && !VeryHigh.isVeryHigh(latest, normalized)) {
            notifier.cancelVeryHigh()
            VeryHighAck.clear(appContext)
            if (sharing?.alerts?.clearVeryHigh() == true) alertChanged = true
        } else if (!VeryHigh.isVeryHigh(latest, normalized)) {
            notifier.cancelVeryHigh()
            if (sharing?.alerts?.clearVeryHigh() == true) alertChanged = true
            if (VeryHigh.isVeryHigh(latest, previous)) {
                VeryHighAck.clear(appContext)
            }
        }
        if (!latest.aboveThreshold(normalized.stuckHighMmol)) {
            notifier.cancelHigh()
            HighAck.clear(appContext)
            if (sharing?.alerts?.clearStuckHigh() == true) alertChanged = true
        } else if (VeryHigh.isVeryHigh(latest, normalized)) {
            notifier.cancelHigh()
            if (sharing?.alerts?.clearStuckHigh() == true) alertChanged = true
        } else if (HighAlert.isStuckHigh(latest, trend, highSince, normalized)) {
            if (notifier.highShowing()) {
                val highMinutes = maxOf(1L, (latest.timeMillis - highSince!!) / 60_000L)
                notifier.showHigh(
                    latest, trend, current.unit, normalized.stuckHighMmol, highMinutes,
                    swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true, boostEndsAt = activeBoostEndsAt(),
                    alertStep = HighAck.episodeStep(appContext).coerceAtLeast(1),
                    alertMessages = current.alertMessages,
                    helpOnly = HighAlert.isHelpOnly(highMinutes, normalized),
                    supplyNote = app.rangemo.core.SupplyTracker.highAlertNote(current.supplies, clock()),
                        waitMinutes = waitMinutes(StatusNotifier.ID_HIGH),
                )
            }
        } else {
            if (notifier.highShowing()) {
                notifier.cancelHigh()
                HighAck.clear(appContext, resetEpisode = false)
            }
            if (sharing?.alerts?.clearStuckHigh() == true) alertChanged = true
        }
        if (alertChanged) {
            sharing?.publishNow(current, "high_alert_config")
        }
    }

    /** Saves custom prompt text for Rangemo's main glucose alarms (SPEC.md §4.8, §4.18). */
    @Synchronized
    fun setAlertMessages(messages: AlertMessages) {
        val normalized = messages.normalized()
        // Never log custom message text itself: users may enter personal notes or names.
        RangemoLog.event("settings: alert messages (%s)", normalized.summary())
        settings.edit()
            .putOrRemoveString(KEY_MSG_FIRST_HIGH, normalized.firstHigh)
            .putOrRemoveString(KEY_MSG_SECOND_HIGH, normalized.secondHigh)
            .putOrRemoveString(KEY_MSG_VERY_HIGH, normalized.veryHigh)
            .putOrRemoveString(KEY_MSG_LOW, normalized.low)
            .putOrRemoveString(KEY_MSG_URGENT_LOW, normalized.urgentLow)
            .apply()
        _state.update { it.copy(alertMessages = normalized) }
        val current = _state.value
        if (!current.followerMode) redrawActiveAlarms(current)
    }

    /** Saves alert sound and looping preferences, stopping any active sound/repeats that are no longer looping. */
    @Synchronized
    fun setAlertSoundConfig(config: app.rangemo.core.AlertSoundConfig) {
        RangemoLog.event("settings: alert sounds (%s)", config.summary())
        AlertSoundPrefs.save(appContext, config)
        _state.update { it.copy(alertSoundConfig = config) }
        AlarmSound.ALARM_IDS.forEach { id ->
            val tier = AlarmSound.tierForNotificationId(id)
            if (tier != null && !config.shouldLoop(tier) && id !in StatusNotifier.FOLLOWER_ALARM_IDS) {
                AlarmRepeat.cancel(appContext, id)
            }
        }
        notifier.stopInsistentForNonLooping(config)
        AlarmSound.stopIfIdle(appContext)
        val current = _state.value
        if (!current.followerMode) redrawActiveAlarms(current)
    }

    /** Saves [minutes] (normalized) for swiping an alert notification away (SPEC.md §4.8, §4.18). */
    @Synchronized
    fun setSwipeSnoozeMinutes(minutes: Int) {
        val normalized = app.rangemo.core.normalizeSwipeSnoozeMinutes(minutes)
        RangemoLog.event("settings: swipe snooze %s min", normalized)
        settings.edit().putInt(KEY_SWIPE_SNOOZE_MINUTES, normalized).apply()
        _state.update { it.copy(swipeSnoozeMinutes = normalized) }
        SwipeSnooze.restore(appContext, normalized, clock())
        redrawActiveAlarms(_state.value)
    }

    /** Quietly redraws any currently-showing glucose alarms so settings changes take effect immediately. */
    private fun redrawActiveAlarms(current: GlucoseState) {
        val latest = current.latest ?: return
        val trend = current.trend
        val boostEndsAt = activeBoostEndsAt()
        val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
        if (notifier.lowShowing()) {
            notifier.showLow(
                latest, trend, current.unit, lowMmol = current.lowConfig.lowMmol,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true,
                alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_LOW),
            )
        }
        if (notifier.urgentLowShowing()) {
            val takeOver = UrgentLow.escalates(UrgentLowAck.alertingSince(appContext), latest.timeMillis)
            val until = UrgentLow.minutesUntil(latest, trend, current.lowConfig)
            notifier.showUrgentLow(
                latest, current.unit, minutesUntilUrgent = until, urgentLowMmol = current.lowConfig.urgentLowMmol,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true, fullScreen = takeOver,
                alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_URGENT),
            )
        }
        val highStep = HighAck.episodeStep(appContext).coerceAtLeast(1)
        val supplyNote = app.rangemo.core.SupplyTracker.highAlertNote(current.supplies, clock())
        if (notifier.veryHighShowing()) {
            notifier.showVeryHigh(
                latest, trend, current.unit, current.swipeSnoozeMinutes, quiet = true,
                boostEndsAt = boostEndsAt, alertStep = highStep, alertMessages = current.alertMessages,
                supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_VERY_HIGH),
            )
        }
        if (notifier.highShowing() && highSince != null) {
            val highMinutes = maxOf(1L, (latest.timeMillis - highSince) / 60_000L)
            notifier.showHigh(
                latest, trend, current.unit, current.highConfig.stuckHighMmol, highMinutes,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true,
                boostEndsAt = boostEndsAt, alertStep = highStep, alertMessages = current.alertMessages,
                helpOnly = HighAlert.isHelpOnly(highMinutes, current.highConfig),
                supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_HIGH),
            )
        }
    }

    /**
     * Handles an alert notification swiped away (or "Snooze N min" on full-screen Urgent low):
     * when Swipe to snooze is Off, reposts the alert; otherwise cancels it immediately,
     * suppresses it for the configured duration, and schedules a wake-up alarm so it re-sounds
     * on time even before the next CGM reading arrives (SPEC.md §4.8, §4.18).
     */
    @Synchronized
    fun onAlertSwiped(notificationId: Int, now: Long = clock()) {
        val current = _state.value
        if (current.followerMode) return
        val snoozeMinutes = current.swipeSnoozeMinutes
        if (snoozeMinutes == 0) {
            RangemoLog.event("alerts: swipe snooze is off; keeping alert %s active", notificationId)
            onSwipeDismissIgnored(notificationId)
            return
        }
        snoozeAlert(notificationId, snoozeMinutes, "swipe", now)
    }

    /**
     * "Wait" on a glucose alarm (SPEC.md §4.8, §4.18): the user has seen it and chosen to
     * wait, which counts as acting. Urgent low and Low stay quiet for the configured low
     * snooze, long enough for carbs to work; Very high and Stuck high for
     * [app.rangemo.core.HighTiming.actedSnoozeMinutes] (the high snooze, or 15 min once the
     * high has lasted 3 hours), Very high quieting Stuck high too.
     */
    @Synchronized
    fun onAlertWait(notificationId: Int, now: Long = clock()): String {
        val current = _state.value
        if (current.followerMode) return ""
        return when (notificationId) {
            StatusNotifier.ID_HIGH -> onHighWait(now)
            StatusNotifier.ID_VERY_HIGH -> onVeryHighWait(now)
            StatusNotifier.ID_URGENT, StatusNotifier.ID_LOW -> onLowWait(notificationId, now)
            else -> ""
        }
    }

    /** How long "Wait" on [notificationId] quiets it now, for its label (SPEC.md §4.8, §4.18). */
    fun waitMinutes(notificationId: Int, now: Long = clock()): Int {
        val current = _state.value
        return when (notificationId) {
            StatusNotifier.ID_URGENT, StatusNotifier.ID_LOW -> current.lowConfig.snoozeMinutes
            else -> app.rangemo.core.HighTiming.actedSnoozeMinutes(
                aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol), now, current.highConfig,
            )
        }
    }

    /** How long acting on a high alarm quiets it now (SPEC.md §4.18). */
    private fun highQuietMinutes(now: Long): Int = waitMinutes(StatusNotifier.ID_VERY_HIGH, now)

    private fun onLowWait(notificationId: Int, now: Long): String {
        val minutes = _state.value.lowConfig.snoozeMinutes
        val label = if (notificationId == StatusNotifier.ID_URGENT) {
            RangemoLog.event("urgent low: wait tapped; quiet for %s min", minutes)
            UrgentLowAck.acknowledge(appContext, now)
            notifier.cancelUrgentLow()
            "Urgent low"
        } else {
            RangemoLog.event("low: wait tapped; quiet for %s min", minutes)
            LowAck.acknowledge(appContext, now)
            notifier.cancelLow()
            "Low"
        }
        SwipeSnooze.cancel(appContext, notificationId)
        recordAlertSnoozed(label, minutes, now)
        return "$label snoozed for ${minutesText(minutes)}"
    }

    private fun onVeryHighWait(now: Long): String {
        val minutes = waitMinutes(StatusNotifier.ID_VERY_HIGH, now)
        RangemoLog.event("very high: wait tapped; quiet for %s min", minutes)
        HighAck.recordBoost(appContext, now)
        if (shownAlert?.isLow == false || notifier.shownAlertKind()?.isLow == false) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        VeryHighAck.acknowledge(appContext, now, highQuietMinutes(now))
        HighAck.acknowledge(appContext, now, highQuietMinutes(now))
        SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
        SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
        notifier.cancelVeryHigh()
        notifier.cancelHigh()
        recordAlertSnoozed("Very high", minutes, now)
        sharing?.onHighChanged(true, _state.value)
        return "High alerts snoozed for ${minutesText(minutes)}"
    }

    private fun snoozeAlert(notificationId: Int, snoozeMinutes: Int, reason: String, now: Long): String? {
        val label = when (notificationId) {
            StatusNotifier.ID_URGENT -> {
                RangemoLog.event("urgent low: snoozed by %s (%s min)", reason, snoozeMinutes)
                UrgentLowAck.snooze(appContext, now)
                notifier.cancelUrgentLow()
                "Urgent low"
            }
            StatusNotifier.ID_LOW -> {
                RangemoLog.event("low: snoozed by %s (%s min)", reason, snoozeMinutes)
                LowAck.snooze(appContext, now)
                notifier.cancelLow()
                "Low"
            }
            StatusNotifier.ID_VERY_HIGH -> {
                RangemoLog.event("very high: snoozed by %s (%s min)", reason, snoozeMinutes)
                VeryHighAck.snooze(appContext, now)
                notifier.cancelVeryHigh()
                "Very high"
            }
            StatusNotifier.ID_HIGH -> {
                RangemoLog.event("high: snoozed by %s (%s min)", reason, snoozeMinutes)
                HighAck.snooze(appContext, now)
                notifier.cancelHigh()
                "Stuck high"
            }
            else -> return null
        }
        recordAlertSnoozed(label, snoozeMinutes, now)
        val durationMillis = snoozeMinutes * 60_000L
        SwipeSnooze.schedule(
            appContext,
            notificationId,
            now + durationMillis,
            durationMillis = if (reason == "wait") durationMillis else 0L,
        )
        return label
    }

    /**
     * Runs when a swipe snooze ends (SPEC.md §4.8, §4.18): if the alert hasn't been answered
     * or resolved and the latest reading is still fresh, sounds the alert again without waiting
     * for the next CGM reading.
     */
    @Synchronized
    fun onSwipeSnoozeExpired(notificationId: Int, now: Long = clock()) {
        val current = _state.value
        if (current.followerMode) return
        val snoozedAt = when (notificationId) {
            StatusNotifier.ID_URGENT -> UrgentLowAck.snoozedAt(appContext)
            StatusNotifier.ID_LOW -> LowAck.snoozedAt(appContext)
            StatusNotifier.ID_VERY_HIGH -> VeryHighAck.snoozedAt(appContext)
            StatusNotifier.ID_HIGH -> HighAck.snoozedAt(appContext)
            else -> return
        } ?: return
        val swipeSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, notificationId, current.swipeSnoozeMinutes)
        val effectiveNow = if (swipeSnoozeMillis > 0 && snoozedAt + swipeSnoozeMillis - now in 1..RECHECK_EARLY_SLACK_MILLIS) {
            // Exact alarms can fire a moment before the wall-clock boundary.
            snoozedAt + swipeSnoozeMillis
        } else {
            now
        }
        if (swipeSnoozeMillis > 0 && effectiveNow - snoozedAt in 0 until swipeSnoozeMillis) {
            SwipeSnooze.schedule(appContext, notificationId, snoozedAt + swipeSnoozeMillis)
            return
        }
        val latest = current.latest
        if (latest == null || effectiveNow - latest.timeMillis !in 0 until StatusNotifier.STALE_MILLIS) {
            SwipeSnooze.cancel(appContext, notificationId)
            if (latest != null) {
                RangemoLog.event("swipe snooze: latest reading is stale; not re-alerting %s", notificationId)
            }
            return
        }
        val trend = current.trend
        val evalNow = maxOf(effectiveNow, latest.timeMillis)
        val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
        try {
            when (notificationId) {
                StatusNotifier.ID_URGENT -> urgentLow(latest, trend, fresh = true, repost = true, now = evalNow)
                StatusNotifier.ID_LOW -> low(latest, trend, fresh = true, repost = true, now = evalNow)
                StatusNotifier.ID_VERY_HIGH -> veryHigh(latest, trend, fresh = true, repost = true, now = evalNow)
                StatusNotifier.ID_HIGH -> high(latest, trend, highSince, fresh = true, repost = true, now = evalNow)
            }
        } finally {
            SwipeSnooze.cancel(appContext, notificationId)
        }
    }

    /**
     * Handles an alert notification swiped away while Swipe to snooze is Off
     * (Android 14+ allows swiping ongoing notifications): clears any repeat
     * guard and immediately reposts the alert if its reading is still fresh
     * and the condition still applies (SPEC.md §4.8, §4.18).
     */
    @Synchronized
    fun onSwipeDismissIgnored(notificationId: Int) {
        val current = _state.value
        if (current.followerMode || current.swipeSnoozeMinutes != 0) return
        val latest = current.latest ?: return
        val now = clock()
        if (now - latest.timeMillis !in 0 until StatusNotifier.STALE_MILLIS) return
        val trend = current.trend
        val evalNow = maxOf(now, latest.timeMillis)
        val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
        val soundConfig = AlertSoundPrefs.load(appContext)
        val tier = AlarmSound.tierForNotificationId(notificationId)
        val highMinutes = if (notificationId == StatusNotifier.ID_HIGH) {
            highSince?.let { (evalNow - it) / 60_000L } ?: 0L
        } else {
            null
        }
        if (tier != null && !soundConfig.shouldLoop(tier, highMinutes = highMinutes)) {
            RangemoLog.event("alerts: %s dismissed while not looping; not reposting", notificationId)
            return
        }
        when (notificationId) {
            StatusNotifier.ID_LOW -> LowAck.clearLastAlerted(appContext)
            StatusNotifier.ID_VERY_HIGH -> VeryHighAck.clearLastAlerted(appContext)
            StatusNotifier.ID_HIGH -> HighAck.clearLastAlerted(appContext)
        }
        when (notificationId) {
            StatusNotifier.ID_URGENT -> urgentLow(latest, trend, fresh = true, repost = true, now = evalNow)
            StatusNotifier.ID_LOW -> low(latest, trend, fresh = true, repost = true, now = evalNow)
            StatusNotifier.ID_VERY_HIGH -> veryHigh(latest, trend, fresh = true, repost = true, now = evalNow)
            StatusNotifier.ID_HIGH -> high(latest, trend, highSince, fresh = true, repost = true, now = evalNow)
        }
    }

    /** The urgent low alarm for a fresh reading (SPEC.md §4.8). */
    private fun urgentLow(
        latest: Reading,
        trend: Trend?,
        fresh: Boolean,
        repost: Boolean = false,
        now: Long = maxOf(clock(), latest.timeMillis),
    ) {
        val current = _state.value
        val treatedAt = current.treatments.lastOrNull()
        val lowConfig = current.lowConfig
        val swipeSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_URGENT, current.swipeSnoozeMinutes)
        when (
            UrgentLow.decide(
                latest,
                UrgentLowAck.get(appContext),
                trend,
                treatedAt,
                now = now,
                config = lowConfig,
                snoozedAt = UrgentLowAck.snoozedAt(appContext),
                quickSnoozeMillis = swipeSnoozeMillis,
            )
        ) {
            // Only a reading posted just now sounds; a replay may still clear one.
            UrgentLow.Decision.ALERT ->
                if (fresh) {
                    val firstInEpisode = UrgentLowAck.alertingSince(appContext) == null
                    val afterSnooze = UrgentLowAck.snoozedAt(appContext) != null
                    UrgentLowAck.startAlerting(appContext, now)
                    SwipeSnooze.cancel(appContext, StatusNotifier.ID_URGENT)
                    sharing?.alerts?.markUrgentLowActive(latest.timeMillis)
                    markLow(latest.timeMillis)
                    val takeOver = UrgentLow.escalates(UrgentLowAck.alertingSince(appContext), now)
                    val minutes = UrgentLow.minutesUntil(latest, trend, lowConfig)
                    if (!repost && firstInEpisode) {
                        val detail = minutes?.let { "Projected in $it min" }
                        addEvent(HistoryEvent(latest.timeMillis, EventType.URGENT_LOW, detail = detail))
                    } else if (repost && afterSnooze) {
                        addEvent(HistoryEvent(now, EventType.URGENT_LOW, detail = AGAIN))
                    }
                    notifier.showUrgentLow(
                        latest,
                        current.unit,
                        minutesUntilUrgent = minutes,
                        urgentLowMmol = lowConfig.urgentLowMmol,
                        swipeSnoozeMinutes = current.swipeSnoozeMinutes,
                        fullScreen = takeOver,
                        alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_URGENT),
                    )
                } else {
                    RangemoLog.event("urgent low: replayed reading; not sounding")
                }
            UrgentLow.Decision.SNOOZED -> RangemoLog.event("urgent low: snoozed; not sounding")
            UrgentLow.Decision.CLEAR -> {
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_URGENT)
                notifier.cancelUrgentLow()
                UrgentLowAck.clear(appContext)
                sharing?.alerts?.clearUrgentLow()
            }
        }
    }

    /** A low the user was alarmed about or treated: "Back in range" will follow it (SPEC.md §4.20). */
    private fun markLow(at: Long) {
        val last = BackInRangeMark.lastLowAt(appContext)
        if (last == null || at > last) BackInRangeMark.mark(appContext, at)
        notifier.cancelBackInRange()
    }

    /** "Back in range" once after a low (SPEC.md §4.20). */
    private fun backInRange(latest: Reading, trend: Trend?, fresh: Boolean) {
        val lastLowAt = BackInRangeMark.lastLowAt(appContext)
        val lowMmol = _state.value.lowConfig.lowMmol
        // Still low: keep the mark on the latest low reading, so the gap counts from there.
        if (lastLowAt != null && latest.belowThreshold(lowMmol)) {
            if (latest.timeMillis > lastLowAt) BackInRangeMark.mark(appContext, latest.timeMillis)
            return
        }
        when (BackInRange.decide(latest, trend, lastLowAt, lowMmol)) {
            BackInRange.Decision.NONE -> Unit
            BackInRange.Decision.FORGET -> {
                RangemoLog.event("back in range: last low at %s is too long ago; not announcing", lastLowAt)
                BackInRangeMark.clear(appContext)
            }
            BackInRange.Decision.NOTIFY -> {
                if (fresh) {
                    notifier.showBackInRange(latest, trend, _state.value.unit)
                    addEvent(HistoryEvent(latest.timeMillis, EventType.BACK_IN_RANGE))
                } else {
                    RangemoLog.event("back in range: replayed reading; not announcing")
                }
                BackInRangeMark.clear(appContext)
            }
        }
    }

    /** The calm low alarm for a fresh reading when not urgent (SPEC.md §4.8). */
    private fun low(
        latest: Reading,
        trend: Trend?,
        fresh: Boolean,
        repost: Boolean = false,
        now: Long = maxOf(clock(), latest.timeMillis),
    ) {
        val current = _state.value
        val treatedAt = current.treatments.lastOrNull()
        val lowConfig = current.lowConfig
        val swipeSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_LOW, current.swipeSnoozeMinutes)
        when (
            LowAlert.decide(
                latest,
                trend,
                LowAck.get(appContext),
                LowAck.lastAlerted(appContext),
                treatedAt,
                now = now,
                config = lowConfig,
                snoozedAt = LowAck.snoozedAt(appContext),
                quickSnoozeMillis = swipeSnoozeMillis,
            )
        ) {
            LowAlert.Decision.ALERT ->
                if (fresh) {
                    val afterSnooze = LowAck.snoozedAt(appContext) != null
                    if (
                        notifier.showLow(
                            latest, trend, current.unit, lowMmol = lowConfig.lowMmol,
                            swipeSnoozeMinutes = current.swipeSnoozeMinutes,
                            alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_LOW),
                        )
                    ) {
                        LowAck.recordAlert(appContext, now)
                        SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
                        sharing?.alerts?.markLowActive(latest.timeMillis)
                        markLow(latest.timeMillis)
                        if (!repost) {
                            addEvent(HistoryEvent(latest.timeMillis, EventType.LOW))
                        } else if (afterSnooze) {
                            addEvent(HistoryEvent(now, EventType.LOW, detail = AGAIN))
                        }
                    }
                } else {
                    RangemoLog.event("low: replayed reading; not sounding")
                }
            LowAlert.Decision.KEEP ->
                if (fresh && notifier.lowShowing()) {
                    notifier.showLow(
                        latest, trend, current.unit, lowMmol = lowConfig.lowMmol,
                        swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true,
                        alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_LOW),
                    )
                }
            LowAlert.Decision.SNOOZED -> RangemoLog.event("low: snoozed; not sounding")
            LowAlert.Decision.RECOVERING -> {
                RangemoLog.event("low: rising after treatment; staying quiet")
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
                notifier.cancelLow()
                sharing?.alerts?.clearLow()
            }
            LowAlert.Decision.SUPERSEDED -> {
                RangemoLog.event("low: superseded by urgent low; hiding notification")
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
                notifier.cancelLow()
                sharing?.alerts?.clearLow()
            }
            LowAlert.Decision.CLEAR -> {
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
                notifier.cancelLow()
                LowAck.clear(appContext)
                sharing?.alerts?.clearLow()
            }
        }
    }

    /** The very high looping alarm for a fresh reading (SPEC.md §4.18). */
    private fun veryHigh(
        latest: Reading,
        trend: Trend?,
        fresh: Boolean,
        repost: Boolean = false,
        now: Long = maxOf(clock(), latest.timeMillis),
    ) {
        val current = _state.value
        val config = current.highConfig
        val boostEndsAt = activeBoostEndsAt(now)
        val swipeSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_VERY_HIGH, current.swipeSnoozeMinutes)
        val supplyNote = app.rangemo.core.SupplyTracker.highAlertNote(current.supplies, now)
        val snoozedAt = VeryHighAck.snoozedAt(appContext)
        when (
            VeryHigh.decide(
                latest,
                trend,
                VeryHighAck.get(appContext),
                VeryHighAck.lastAlerted(appContext),
                config,
                now = now,
                snoozedAt = snoozedAt,
                quickSnoozeMillis = swipeSnoozeMillis,
                highSince = aboveThresholdSince(current.readings, config.stuckHighMmol),
                acknowledgedMinutes = VeryHighAck.acknowledgedMinutes(appContext),
            )
        ) {
            VeryHigh.Decision.ALERT ->
                if (fresh) {
                    val step = HighAlert.nextAlertStep(
                        currentStep = HighAck.episodeStep(appContext),
                        keepStep = repost || snoozedAt != null,
                    )
                    if (
                        notifier.showVeryHigh(
                            latest, trend, current.unit, current.swipeSnoozeMinutes,
                            boostEndsAt = boostEndsAt, alertStep = step,
                            alertMessages = current.alertMessages,
                            supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_VERY_HIGH),
                        )
                    ) {
                        VeryHighAck.recordAlert(appContext, now)
                        HighAck.recordEpisodeStep(appContext, step)
                        SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
                        sharing?.alerts?.markVeryHighActive(latest.timeMillis)
                        if (!repost) {
                            addEvent(HistoryEvent(latest.timeMillis, EventType.VERY_HIGH))
                        } else if (snoozedAt != null) {
                            addEvent(HistoryEvent(now, EventType.VERY_HIGH, detail = AGAIN))
                        }
                    }
                } else {
                    RangemoLog.event("very high: replayed reading; not sounding")
                }
            VeryHigh.Decision.KEEP ->
                if (fresh && notifier.veryHighShowing()) {
                    notifier.showVeryHigh(
                        latest, trend, current.unit, current.swipeSnoozeMinutes, quiet = true, boostEndsAt = boostEndsAt,
                        alertStep = HighAck.episodeStep(appContext).coerceAtLeast(1),
                        alertMessages = current.alertMessages,
                        supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_VERY_HIGH),
                    )
                }
            VeryHigh.Decision.SNOOZED -> RangemoLog.event("very high: snoozed; not sounding")
            VeryHigh.Decision.FALLING -> {
                RangemoLog.event("very high: falling; hiding alarm")
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
                notifier.cancelVeryHigh()
                sharing?.alerts?.clearVeryHigh()
            }
            VeryHigh.Decision.BELOW -> {
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
                notifier.cancelVeryHigh()
                sharing?.alerts?.clearVeryHigh()
            }
            VeryHigh.Decision.CLEAR -> {
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
                notifier.cancelVeryHigh()
                VeryHighAck.clear(appContext)
                sharing?.alerts?.clearVeryHigh()
            }
        }
    }

    /**
     * Tapping Boost from Rangemo, the widget, or a notification — or observing
     * a newly started or extended Boost in CamAPS FX — snoozes high trend
     * alerts and any active high alert for the configured high snooze
     * (SPEC.md §4.18).
     */
    @Synchronized
    fun onBoostTapped(now: Long = clock(), fromCamaps: Boolean = false) {
        val current = _state.value
        HighAck.recordBoost(appContext, now)
        if (!fromCamaps) addEvent(HistoryEvent(now, EventType.BOOST_TAPPED))
        if (shownAlert?.isLow == false || notifier.shownAlertKind()?.isLow == false) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        when (
            HighAlert.snoozeOnBoost(
                latest = current.latest,
                veryHighShowing = notifier.veryHighShowing(),
                highShowing = notifier.highShowing(),
                now = now,
                staleMillis = StatusNotifier.STALE_MILLIS,
                config = current.highConfig,
            )
        ) {
            HighAlert.BoostSnooze.VERY_HIGH -> {
                RangemoLog.event("very high: snoozed by Boost")
                VeryHighAck.acknowledge(appContext, now, highQuietMinutes(now))
                HighAck.acknowledge(appContext, now, highQuietMinutes(now))
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                notifier.cancelVeryHigh()
                notifier.cancelHigh()
            }
            HighAlert.BoostSnooze.HIGH -> {
                RangemoLog.event("high: snoozed by Boost")
                HighAck.acknowledge(appContext, now, highQuietMinutes(now))
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                notifier.cancelHigh()
            }
            HighAlert.BoostSnooze.NONE -> Unit
        }
        sharing?.onCorrectiveAction(CorrectiveActionKind.BOOST, now, _state.value)
    }

    /**
     * Tapping Ease-off from Rangemo, the widget, or a notification snoozes low
     * trend alerts and Low for the configured low snooze, without blocking
     * Urgent low (SPEC.md §4.8).
     */
    @Synchronized
    fun onEaseOffTapped(now: Long = clock()) {
        val current = _state.value
        LowAck.recordEaseOff(appContext, now)
        addEvent(HistoryEvent(now, EventType.EASE_OFF_TAPPED))
        if (shownAlert?.isLow == true || notifier.shownAlertKind()?.isLow == true) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        if (
            LowAlert.snoozeOnEaseOff(
                latest = current.latest,
                lowShowing = notifier.lowShowing(),
                now = now,
                staleMillis = StatusNotifier.STALE_MILLIS,
                config = current.lowConfig,
            )
        ) {
            RangemoLog.event("low: snoozed by Ease-off")
            LowAck.acknowledge(appContext, now)
            SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
            notifier.cancelLow()
        }
        sharing?.onCorrectiveAction(CorrectiveActionKind.EASE_OFF, now, _state.value)
    }

    /** Records a meal/bolus tap (and optional prefilled preset grams) in event history and follower sharing. */
    @Synchronized
    fun onBolusTapped(grams: Int? = null, now: Long = clock()) {
        addEvent(HistoryEvent(now, EventType.MEAL_TAPPED, carbsGrams = grams?.toDouble()))
        RestaurantReminders.recordMealActivity(appContext, now)
        sharing?.onCorrectiveAction(CorrectiveActionKind.BOLUS, now, _state.value)
    }

    /** Records a corrective action triggered outside [GlucoseRepository] (e.g., notification buttons). */
    @Synchronized
    fun recordCorrectiveAction(kind: CorrectiveActionKind, now: Long = clock()) {
        val type = when (kind) {
            CorrectiveActionKind.TREATED -> EventType.TREATED
            CorrectiveActionKind.EASE_OFF -> EventType.EASE_OFF_TAPPED
            CorrectiveActionKind.BOOST -> EventType.BOOST_TAPPED
            CorrectiveActionKind.BOLUS -> EventType.MEAL_TAPPED
        }
        addEvent(HistoryEvent(now, type))
        if (kind == CorrectiveActionKind.BOLUS) {
            RestaurantReminders.recordMealActivity(appContext, now)
        }
        sharing?.onCorrectiveAction(kind, now, _state.value)
    }

    /**
     * "Changed" on a Stuck high or Very high notification (SPEC.md §4.18):
     * dismisses the alarm without opening CamAPS FX, snoozes high alerts for
     * the configured high snooze (Stuck high alone when tapped on Stuck high,
     * so Very high still breaks through if glucose climbs), and clears the
     * matching unanswered alert timer for followers.
     */
    @Synchronized
    fun onHighChanged(notificationId: Int, now: Long = clock(), detail: String? = null): String {
        val includeVeryHigh = notificationId == StatusNotifier.ID_VERY_HIGH
        val snoozeMinutes = highQuietMinutes(now)
        RangemoLog.event(
            "%s: changed tapped; snoozing for %s min",
            if (includeVeryHigh) "very high" else "high",
            snoozeMinutes,
        )
        addEvent(HistoryEvent(now, EventType.CHANGED, detail = detail ?: if (includeVeryHigh) "Very high" else "Stuck high"))
        HighAck.recordBoost(appContext, now)
        if (shownAlert?.isLow == false || notifier.shownAlertKind()?.isLow == false) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        if (includeVeryHigh) {
            VeryHighAck.acknowledge(appContext, now, highQuietMinutes(now))
            HighAck.acknowledge(appContext, now, highQuietMinutes(now))
            SwipeSnooze.cancel(appContext, StatusNotifier.ID_VERY_HIGH)
            SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
            notifier.cancelVeryHigh()
            notifier.cancelHigh()
        } else {
            HighAck.acknowledge(appContext, now, highQuietMinutes(now))
            SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
            notifier.cancelHigh()
        }
        sharing?.onHighChanged(includeVeryHigh, _state.value)
        val label = if (includeVeryHigh) "Changed" else "Treated"
        return "$label. High alerts snoozed for ${minutesText(snoozeMinutes)}"
    }

    /**
     * "Changed site" from the Treat screen: records [EventType.CHANGED], and
     * when a high alarm is active or glucose is currently high, snoozes high
     * alerts for the configured high snooze and clears follower high escalation.
     */
    @Synchronized
    fun onSiteChanged(now: Long = clock()): String =
        onSupplyChanged(setOf(app.rangemo.core.SupplyKind.SITE), now)

    /**
     * Records a Site, Insulin, or Sensor change in SharedPreferences and
     * [EventType.CHANGED]. When Site or Insulin is changed while glucose is
     * high or a high alarm is showing, also snoozes high alerts.
     */
    @Synchronized
    fun onSupplyChanged(kinds: Set<app.rangemo.core.SupplyKind>, now: Long = clock()): String {
        if (kinds.isEmpty()) return ""
        val prefs = appContext.getSharedPreferences(SUPPLIES_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val updated = _state.value.supplies.changedAt.toMutableMap()
        for (kind in kinds) {
            updated[kind] = now
            editor.putLong(supplyKey(kind), now)
        }
        editor.apply()
        _state.update { it.copy(supplies = it.supplies.copy(changedAt = updated)) }

        val label = when {
            app.rangemo.core.SupplyKind.SITE in kinds && app.rangemo.core.SupplyKind.INSULIN in kinds -> "Site & insulin"
            else -> kinds.joinToString(" & ") { it.label }
        }
        val affectsHigh = app.rangemo.core.SupplyKind.SITE in kinds || app.rangemo.core.SupplyKind.INSULIN in kinds
        val current = _state.value
        val latest = current.latest
        val freshHigh = latest != null && now - latest.timeMillis in 0 until StatusNotifier.STALE_MILLIS &&
            (latest.aboveThreshold(current.highConfig.stuckHighMmol) || VeryHigh.isVeryHigh(latest, current.highConfig))
        val highShowing = notifier.veryHighShowing() || notifier.highShowing()
        if (affectsHigh && (freshHigh || highShowing)) {
            return onHighChanged(StatusNotifier.ID_VERY_HIGH, now, detail = label)
        }
        RangemoLog.event("supplies: %s changed recorded", label)
        addEvent(HistoryEvent(now, EventType.CHANGED, detail = label))
        sharing?.publishNow(_state.value, "supply_changed")
        return "$label change recorded."
    }

    private fun loadSupplies(): app.rangemo.core.SupplyState {
        val prefs = appContext.getSharedPreferences(SUPPLIES_PREFS, Context.MODE_PRIVATE)
        val changed = app.rangemo.core.SupplyKind.entries.mapNotNull { kind ->
            prefs.getLong(supplyKey(kind), 0L).takeIf { it > 0L }?.let { kind to it }
        }.toMap()
        return app.rangemo.core.SupplyState(changedAt = changed)
    }

    /**
     * "Snooze 60 min" on a Stuck high notification up to the Help-only threshold (SPEC.md §4.18):
     * dismisses the alarm without opening CamAPS FX, snoozes Stuck high (and high
     * trend alerts) for 60 minutes without blocking Very high,
     * records an alert snooze (not a site change), and clears unanswered Stuck high
     * escalation for followers.
     */
    @Synchronized
    fun onHighWait(now: Long = clock()): String {
        val snoozeMinutes = waitMinutes(StatusNotifier.ID_HIGH, now)
        RangemoLog.event("high: snooze %s min tapped", snoozeMinutes)
        addEvent(HistoryEvent(now, EventType.ALERT_SNOOZED, detail = "Stuck high ($snoozeMinutes min)"))
        HighAck.recordBoost(appContext, now)
        if (shownAlert?.isLow == false || notifier.shownAlertKind()?.isLow == false) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        HighAck.snoozeForButton(appContext, now, snoozeMinutes)
        SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
        notifier.cancelHigh()
        sharing?.onHighWait(_state.value)
        return "Stuck high snoozed for ${minutesText(snoozeMinutes)}"
    }

    /** The stuck-high alert for a fresh reading when not very high (SPEC.md §4.18). */
    private fun high(
        latest: Reading,
        trend: Trend?,
        highSince: Long?,
        fresh: Boolean,
        repost: Boolean = false,
        now: Long = maxOf(clock(), latest.timeMillis),
    ) {
        val current = _state.value
        val config = current.highConfig
        val boostEndsAt = activeBoostEndsAt(now)
        val snoozedAt = HighAck.snoozedAt(appContext)
        val supplyNote = app.rangemo.core.SupplyTracker.highAlertNote(current.supplies, now)
        when (
            HighAlert.decide(
                latest,
                trend,
                highSince,
                HighAck.get(appContext),
                HighAck.lastAlerted(appContext),
                config,
                now = now,
                snoozedAt = snoozedAt,
                quickSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_HIGH, current.swipeSnoozeMinutes),
                buttonSnoozedAt = HighAck.buttonSnoozedAt(appContext),
                acknowledgedMinutes = HighAck.acknowledgedMinutes(appContext),
                buttonSnoozedMinutes = HighAck.buttonSnoozedMinutes(appContext),
            )
        ) {
            HighAlert.Decision.ALERT ->
                if (fresh) {
                    val minutes = maxOf(config.stuckHighMinutes.toLong(), (now - highSince!!) / 60_000L)
                    val step = HighAlert.nextAlertStep(
                        currentStep = HighAck.episodeStep(appContext),
                        keepStep = repost || snoozedAt != null,
                    )
                    if (
                        notifier.showHigh(
                            latest, trend, current.unit, config.stuckHighMmol, minutes, current.swipeSnoozeMinutes,
                            boostEndsAt = boostEndsAt, alertStep = step, alertMessages = current.alertMessages,
                            helpOnly = HighAlert.isHelpOnly(minutes, config),
                            supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_HIGH),
                        )
                    ) {
                        HighAck.recordAlert(appContext, now)
                        HighAck.recordEpisodeStep(appContext, step)
                        SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                        sharing?.alerts?.markStuckHighActive(latest.timeMillis)
                        if (!repost) {
                            addEvent(HistoryEvent(latest.timeMillis, EventType.STUCK_HIGH, detail = "$minutes min"))
                        } else if (snoozedAt != null) {
                            addEvent(HistoryEvent(now, EventType.STUCK_HIGH, detail = AGAIN))
                        }
                    }
                } else {
                    RangemoLog.event("high: replayed reading; not sounding")
                }
            HighAlert.Decision.KEEP ->
                if (fresh && notifier.highShowing() && highSince != null) {
                    val minutes = maxOf(1L, (now - highSince) / 60_000L)
                    notifier.showHigh(
                        latest, trend, current.unit, config.stuckHighMmol, minutes, current.swipeSnoozeMinutes,
                        quiet = true, boostEndsAt = boostEndsAt,
                        alertStep = HighAck.episodeStep(appContext).coerceAtLeast(1),
                        alertMessages = current.alertMessages,
                        helpOnly = HighAlert.isHelpOnly(minutes, config),
                        supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_HIGH),
                    )
                }
            HighAlert.Decision.SNOOZED -> RangemoLog.event("high: acknowledged recently; not sounding")
            HighAlert.Decision.FALLING -> {
                RangemoLog.event("high: falling; hiding alert")
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                notifier.cancelHigh()
                sharing?.alerts?.clearStuckHigh()
            }
            HighAlert.Decision.SUPERSEDED -> {
                RangemoLog.event("high: superseded by very high; hiding alert")
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                notifier.cancelHigh()
                sharing?.alerts?.clearStuckHigh()
            }
            HighAlert.Decision.WAITING -> Unit
            HighAlert.Decision.CLEAR -> {
                SwipeSnooze.cancel(appContext, StatusNotifier.ID_HIGH)
                notifier.cancelHigh()
                HighAck.clear(appContext)
                sharing?.alerts?.clearStuckHigh()
            }
        }
    }

    /**
     * "Treated" from a notification: a repeat tap inside the recheck window
     * records nothing, since a notification button can't be disabled, but still
     * answers a low alarm that has sounded again (a shorter low snooze can).
     * Returns what to tell the user.
     */
    @Synchronized
    fun treatedFromNotification(at: Long): String {
        val last = _state.value.treatments.lastOrNull()
        if (last != null && Treatment.isRepeat(last, at)) {
            if (lowAlarmShowing()) {
                RangemoLog.event("treated: repeat of %s; not recorded, but answering the alarm sounding again", last)
                acknowledgeLows(at)
                sharing?.onCorrectiveAction(CorrectiveActionKind.TREATED, at, _state.value)
            } else {
                RangemoLog.event("treated: repeat of %s; not recorded", last)
            }
            // Redraw in case the tap came from a notification posted before the first.
            notifier.showStatus(_state.value, promote())
            val time = android.text.format.DateFormat.getTimeFormat(appContext).format(java.util.Date(last))
            return "Already treated at $time"
        }
        recordTreatment(at)
        return "Treated. Low alerts snoozed for ${_state.value.lowConfig.snoozeMinutes} min"
    }

    /**
     * Records a hypo treatment at [at]: on the graph, holding off the rise it
     * explains, snoozing both low and urgent low alarms for 15 minutes, and
     * scheduling the 15-minute recheck (SPEC.md §4.10).
     */
    @Synchronized
    fun recordTreatment(at: Long) {
        val kept = (_state.value.treatments + at).filter { at - it < Treatment.RETENTION_MILLIS }
        RangemoLog.event("treated: at %s (%s in the last 90 days)", at, kept.size)
        settings.edit().putString(KEY_TREATMENTS, kept.joinToString(",")).apply()
        _state.update { it.copy(treatments = kept) }
        addEvent(HistoryEvent(at, EventType.TREATED))
        acknowledgeLows(at)
        notifier.cancelRecheck()
        Recheck.schedule(appContext, at)
        _state.value.latest?.takeIf { it.belowThreshold(_state.value.lowConfig.lowMmol) }?.let { markLow(it.timeMillis) }
        // The status notification swaps its Treated button for the time treated.
        notifier.showStatus(_state.value, promote())
        sharing?.onCorrectiveAction(CorrectiveActionKind.TREATED, at, _state.value)
    }

    private fun lowAlarmShowing(): Boolean =
        notifier.lowShowing() || notifier.urgentLowShowing() ||
            shownAlert?.isLow == true || notifier.shownAlertKind()?.isLow == true

    /** Clears and snoozes the low alerts and alarms, as Treated does (SPEC.md §4.10). */
    private fun acknowledgeLows(at: Long) {
        // From the notification too: a restarted process doesn't remember shownAlert.
        if (shownAlert?.isLow == true || notifier.shownAlertKind()?.isLow == true) {
            notifier.cancelAlert()
            shownAlert = null
            shownAlertTime = null
        }
        notifier.cancelLow()
        notifier.cancelUrgentLow()
        LowAck.acknowledge(appContext, at)
        UrgentLowAck.acknowledge(appContext, at)
        SwipeSnooze.cancel(appContext, StatusNotifier.ID_LOW)
        SwipeSnooze.cancel(appContext, StatusNotifier.ID_URGENT)
    }

    /**
     * Runs 15 minutes after "Treated" (SPEC.md §4.10): re-alerts at the right
     * tier if still low without rising, asks for a manual check if readings are
     * stale, and stays quiet once recovering or back in range.
     */
    @Synchronized
    fun onTreatmentRecheck(now: Long = clock()) {
        val current = _state.value
        if (current.followerMode) return
        val treatedAt = current.treatments.lastOrNull()
        val effectiveNow = if (treatedAt != null && treatedAt + Treatment.RECHECK_MILLIS - now in 1..RECHECK_EARLY_SLACK_MILLIS) {
            // Exact alarms can fire a moment before the wall-clock boundary.
            treatedAt + Treatment.RECHECK_MILLIS
        } else {
            now
        }
        if (treatedAt != null && effectiveNow - treatedAt in 0 until Treatment.RECHECK_MILLIS) {
            RangemoLog.event("treated: recheck superseded by newer treatment; skipping")
            return
        }
        val latest = current.latest
        val trend = current.trend
        val lowConfig = current.lowConfig
        when (Treatment.recheck(latest, trend, effectiveNow, treatedAt, StatusNotifier.STALE_MILLIS, lowConfig)) {
            Treatment.RecheckOutcome.STALE -> {
                RangemoLog.event("treated: recheck — no fresh reading; prompting manual check")
                notifier.showRecheck(latest, current.unit)
            }
            Treatment.RecheckOutcome.RECOVERED ->
                RangemoLog.event("treated: recheck — back in range (%s); staying quiet", latest?.display)
            Treatment.RecheckOutcome.RECOVERING ->
                RangemoLog.event("treated: recheck — rising (%s); staying quiet", latest?.display)
            Treatment.RecheckOutcome.URGENT_LOW -> {
                val reading = latest!!
                if (!notifier.urgentLowShowing() &&
                    UrgentLow.decide(
                        reading,
                        UrgentLowAck.get(appContext),
                        trend,
                        treatedAt,
                        effectiveNow,
                        lowConfig,
                        snoozedAt = UrgentLowAck.snoozedAt(appContext),
                        quickSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_URGENT, current.swipeSnoozeMinutes),
                    ) == UrgentLow.Decision.ALERT
                ) {
                    RangemoLog.warning("treated: recheck — still urgently low (%s); alerting", reading.display)
                    UrgentLowAck.startAlerting(appContext, effectiveNow)
                    sharing?.alerts?.markUrgentLowActive(effectiveNow)
                    markLow(reading.timeMillis)
                    addEvent(HistoryEvent(effectiveNow, EventType.URGENT_LOW, detail = "Recheck"))
                    val takeOver = UrgentLow.escalates(UrgentLowAck.alertingSince(appContext), effectiveNow)
                    val minutes = UrgentLow.minutesUntil(reading, trend, lowConfig)
                    notifier.showUrgentLow(
                        reading,
                        current.unit,
                        minutesUntilUrgent = minutes,
                        urgentLowMmol = lowConfig.urgentLowMmol,
                        swipeSnoozeMinutes = current.swipeSnoozeMinutes,
                        fullScreen = takeOver,
                        alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_URGENT),
                    )
                    sharing?.publishNow(_state.value, "recheck_urgent_low")
                }
            }
            Treatment.RecheckOutcome.LOW -> {
                val reading = latest!!
                if (
                    LowAlert.decide(
                        reading,
                        trend,
                        LowAck.get(appContext),
                        LowAck.lastAlerted(appContext),
                        treatedAt,
                        effectiveNow,
                        lowConfig,
                        snoozedAt = LowAck.snoozedAt(appContext),
                        quickSnoozeMillis = SwipeSnooze.effectiveMillis(appContext, StatusNotifier.ID_LOW, current.swipeSnoozeMinutes),
                    ) == LowAlert.Decision.ALERT
                ) {
                    RangemoLog.warning("treated: recheck — still low (%s); alerting", reading.display)
                    if (
                        notifier.showLow(
                            reading, trend, current.unit, lowMmol = lowConfig.lowMmol,
                            swipeSnoozeMinutes = current.swipeSnoozeMinutes,
                            alertMessages = current.alertMessages,
                        waitMinutes = waitMinutes(StatusNotifier.ID_LOW),
                        )
                    ) {
                        LowAck.recordAlert(appContext, effectiveNow)
                        sharing?.alerts?.markLowActive(effectiveNow)
                        markLow(reading.timeMillis)
                        addEvent(HistoryEvent(effectiveNow, EventType.LOW, detail = "Recheck"))
                        sharing?.publishNow(_state.value, "recheck_low")
                    }
                }
            }
        }
    }

    private fun loadTreatments(): List<Long> = settings.getString(KEY_TREATMENTS, null)
        ?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        .filter { clock() - it < Treatment.RETENTION_MILLIS }

    /** Drops treatments older than 90 days, as readings go by. */
    private fun pruneTreatments() {
        val kept = _state.value.treatments.filter { clock() - it < Treatment.RETENTION_MILLIS }
        if (kept.size == _state.value.treatments.size) return
        settings.edit().putString(KEY_TREATMENTS, kept.joinToString(",")).apply()
        _state.update { it.copy(treatments = kept) }
    }

    /** Drops events older than 90 days, as readings go by. */
    private fun pruneEvents() {
        if (!eventLog.prune(clock())) return
        saveEvents(eventLog.encode())
        _state.update { it.copy(events = eventLog.all) }
    }

    private fun loadUnit(): GlucoseUnit {
        val name = settings.getString(KEY_UNIT, null) ?: return GlucoseUnit.MMOL
        return GlucoseUnit.entries.firstOrNull { it.name == name } ?: run {
            RangemoLog.warning("settings: unknown units %s; using mmol/L", name)
            GlucoseUnit.MMOL
        }
    }

    private fun loadLowConfig(): LowAlertConfig {
        val low = settings.getString(KEY_LOW_MMOL, null)?.toDoubleOrNull() ?: LowAlertConfig().lowMmol
        val urgent = settings.getString(KEY_URGENT_LOW_MMOL, null)?.toDoubleOrNull() ?: LowAlertConfig().urgentLowMmol
        val snooze = settings.getInt(KEY_LOW_SNOOZE_MINUTES, LowAlertConfig.DEFAULT_SNOOZE_MINUTES)
        return LowAlertConfig(low, urgent, snooze).normalized()
    }

    private fun loadHighConfig(): HighAlertConfig {
        val stuck = settings.getString(KEY_STUCK_HIGH_MMOL, null)?.toDoubleOrNull() ?: HighAlertConfig().stuckHighMmol
        val minutes = settings.getInt(KEY_STUCK_HIGH_MINUTES, HighAlertConfig.DEFAULT_STUCK_MINUTES)
        val veryHigh = settings.getString(KEY_VERY_HIGH_MMOL, null)?.toDoubleOrNull() ?: HighAlertConfig().veryHighMmol
        val snooze = settings.getInt(KEY_HIGH_SNOOZE_MINUTES, HighAlertConfig.DEFAULT_SNOOZE_MINUTES)
        val helpAfter = settings.getInt(KEY_HIGH_HELP_AFTER_MINUTES, HighAlertConfig.DEFAULT_HELP_AFTER_MINUTES)
        return HighAlertConfig(stuck, minutes, veryHigh, snooze, helpAfter).normalized()
    }

    private fun loadAlertMessages(): AlertMessages = AlertMessages(
        firstHigh = settings.getString(KEY_MSG_FIRST_HIGH, null),
        secondHigh = settings.getString(KEY_MSG_SECOND_HIGH, null),
        veryHigh = settings.getString(KEY_MSG_VERY_HIGH, null),
        low = settings.getString(KEY_MSG_LOW, null),
        urgentLow = settings.getString(KEY_MSG_URGENT_LOW, null),
    ).normalized()

    private fun loadSwipeSnoozeMinutes(): Int = app.rangemo.core.normalizeSwipeSnoozeMinutes(
        settings.getInt(KEY_SWIPE_SNOOZE_MINUTES, app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES),
    )

    private fun loadActiveMode(followerMode: Boolean): ActiveCamapsMode? {
        val name = settings.getString(KEY_ACTIVE_MODE, null) ?: return null
        val endsAt = settings.getLong(KEY_ACTIVE_MODE_ENDS_AT, 0L)
        val mode = CamapsMode.entries.firstOrNull { it.name == name }
        val now = clock()
        if (mode == null || endsAt <= now) {
            settings.edit().remove(KEY_ACTIVE_MODE).remove(KEY_ACTIVE_MODE_ENDS_AT).apply()
            if (mode != null && endsAt > 0L && !followerMode) {
                RangemoLog.event("mode: %s expired while stopped", mode.label)
                val endedType = if (mode == CamapsMode.BOOST) EventType.BOOST_ENDED else EventType.EASE_OFF_ENDED
                if (eventLog.add(HistoryEvent(endsAt, endedType, source = EventSource.CAMAPS, detail = "Expired"), now)) {
                    saveEvents(eventLog.encode())
                }
                modeExpiredDuringInit = true
            }
            return null
        }
        return ActiveCamapsMode(mode, endsAt)
    }

    private fun activeBoostEndsAt(now: Long = clock()): Long? =
        _state.value.activeMode?.takeIf { it.mode == CamapsMode.BOOST && it.isActive(now) }?.endsAtMillis

    /**
     * Quietly redraws any currently-showing high notifications so their text
     * and action button (`Boost` vs `Bolus`) stay in sync when Boost starts,
     * changes, is cancelled, or expires (SPEC.md §4.18).
     */
    private fun redrawHighNotifications(now: Long = clock()) {
        val current = _state.value
        if (current.followerMode) return
        val latest = current.latest ?: return
        val trend = current.trend
        val boostEndsAt = activeBoostEndsAt(now)
        val highSince = aboveThresholdSince(current.readings, current.highConfig.stuckHighMmol)
        val highStep = HighAck.episodeStep(appContext).coerceAtLeast(1)
        val supplyNote = app.rangemo.core.SupplyTracker.highAlertNote(current.supplies, now)
        if (notifier.veryHighShowing()) {
            notifier.showVeryHigh(
                latest, trend, current.unit,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true, boostEndsAt = boostEndsAt,
                alertStep = highStep, alertMessages = current.alertMessages,
                supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_VERY_HIGH),
            )
        }
        if (notifier.highShowing() && highSince != null) {
            val highMinutes = maxOf(1L, (latest.timeMillis - highSince) / 60_000L)
            notifier.showHigh(
                latest, trend, current.unit, current.highConfig.stuckHighMmol, highMinutes,
                swipeSnoozeMinutes = current.swipeSnoozeMinutes, quiet = true, boostEndsAt = boostEndsAt,
                alertStep = highStep, alertMessages = current.alertMessages,
                helpOnly = HighAlert.isHelpOnly(highMinutes, current.highConfig),
                supplyNote = supplyNote,
                        waitMinutes = waitMinutes(StatusNotifier.ID_HIGH),
            )
        }
        val activeAlert = shownAlert ?: notifier.shownAlertKind()
        if (activeAlert != null && !activeAlert.isLow && notifier.alertShowing()) {
            val updated = alerts.applying(latest, trend, current.unit, current.highConfig, highSince, current.lowConfig)
            if (updated != null && updated.kind == activeAlert) {
                notifier.showAlert(updated, shownAlertTime ?: latest.timeMillis, quiet = true, boostActive = boostEndsAt != null)
            }
        }
    }

    /**
     * Updates active Boost / Ease-off state observed on CamAPS FX's home screen
     * (SPEC.md §4.6). Ignores sub-minute countdown jitter so ticking seconds do
     * not spam disk writes, notifications or widgets. Starting or extending
     * Boost directly in CamAPS FX snoozes active high alerts for 60 minutes
     * (SPEC.md §4.18).
     */
    @Synchronized
    fun onCamapsModeObserved(observation: ModeObservation, now: Long = clock()) {
        if (_state.value.followerMode) return
        when (observation) {
            ModeObservation.Unknown -> return
            ModeObservation.Inactive -> {
                val previous = _state.value.activeMode ?: return
                RangemoLog.event("mode: cleared")
                settings.edit().remove(KEY_ACTIVE_MODE).remove(KEY_ACTIVE_MODE_ENDS_AT).apply()
                _state.update { it.copy(activeMode = null) }
                val endedType = if (previous.mode == CamapsMode.BOOST) EventType.BOOST_ENDED else EventType.EASE_OFF_ENDED
                addEvent(HistoryEvent(now, endedType, source = EventSource.CAMAPS, detail = "Cancelled"))
                ActiveModeExpiry.schedule(appContext, null, now)
                notifier.showStatus(_state.value, promote())
                redrawHighNotifications(now)
                sharing?.publishNow(_state.value, "mode_cleared")
            }
            is ModeObservation.Active -> {
                val active = observation.active
                if (!active.isActive(now)) return
                val prev = _state.value.activeMode?.takeIf { it.isActive(now) }
                if (active.sameAs(prev)) return
                val autoSnooze = active.isNewOrExtendedBoost(prev, now)
                val newEaseOff = active.mode == CamapsMode.EASE_OFF && prev?.mode != CamapsMode.EASE_OFF
                val remaining = active.remainingMinutes(now)
                RangemoLog.event("mode: %s active (%s min left)", active.mode.label, remaining)
                modeExpiredDuringInit = false
                settings.edit()
                    .putString(KEY_ACTIVE_MODE, active.mode.name)
                    .putLong(KEY_ACTIVE_MODE_ENDS_AT, active.endsAtMillis)
                    .apply()
                _state.update { it.copy(activeMode = active) }
                val startedType = if (active.mode == CamapsMode.BOOST) EventType.BOOST_STARTED else EventType.EASE_OFF_STARTED
                val durationDetail = remaining?.let(ActiveCamapsMode::formatDuration)
                addEvent(HistoryEvent(now, startedType, source = EventSource.CAMAPS, detail = durationDetail))
                ActiveModeExpiry.schedule(appContext, active, now)
                when {
                    autoSnooze -> onBoostTapped(now, fromCamaps = true)
                    newEaseOff -> sharing?.onCorrectiveAction(CorrectiveActionKind.EASE_OFF, now, _state.value)
                    else -> sharing?.publishNow(_state.value, "mode_active")
                }
                notifier.showStatus(_state.value, promote())
                redrawHighNotifications(now)
            }
        }
    }

    /** Clears [GlucoseState.activeMode] once its countdown has passed, redrawing status if asked. */
    @Synchronized
    fun pruneActiveMode(now: Long = clock(), redrawStatus: Boolean = false) {
        val current = _state.value.activeMode ?: return
        if (current.isActive(now)) return
        RangemoLog.event("mode: %s expired", current.mode.label)
        settings.edit().remove(KEY_ACTIVE_MODE).remove(KEY_ACTIVE_MODE_ENDS_AT).apply()
        _state.update { it.copy(activeMode = null) }
        if (!_state.value.followerMode) {
            val endedType = if (current.mode == CamapsMode.BOOST) EventType.BOOST_ENDED else EventType.EASE_OFF_ENDED
            addEvent(HistoryEvent(current.endsAtMillis, endedType, source = EventSource.CAMAPS, detail = "Expired"))
        }
        ActiveModeExpiry.schedule(appContext, null, now)
        if (redrawStatus) notifier.showStatus(_state.value, promote())
        redrawHighNotifications(now)
    }

    /** Runs when [ActiveModeExpiryReceiver] fires: prunes expired state and redraws status even across restarts. */
    @Synchronized
    fun onActiveModeExpired(now: Long = clock()) {
        val hadActiveMode = _state.value.activeMode != null
        val expiredOnInit = modeExpiredDuringInit
        modeExpiredDuringInit = false
        pruneActiveMode(now)
        ActiveModeExpiry.schedule(appContext, _state.value.activeMode, now)
        notifier.showStatus(_state.value, promote())
        if (!hadActiveMode) redrawHighNotifications(now)
        if (!_state.value.followerMode && ((hadActiveMode && _state.value.activeMode == null) || expiredOnInit)) {
            sharing?.publishNow(_state.value, "mode_expired")
        }
    }

    /** A Live Update while out of range, or while a low is on the way. */
    private fun promote(): Boolean {
        val current = _state.value.latest
        val activeAlert = shownAlert ?: notifier.shownAlertKind()
        return current != null && (current.side() != RangeSide.IN_RANGE || activeAlert == AlertKind.LOW_SOON)
    }

    fun setListenerConnected(connected: Boolean) = _state.update { it.copy(listenerConnected = connected) }

    /** CamAPS FX's channel settings changed: the minimize card follows at once. */
    fun onCamapsChannel(channelId: String?, importance: Int) {
        val now = _state.value
        // Only "My diabetes info"'s channel, learned from a readable post; never an alarm's.
        if (channelId == null || channelId != now.camapsChannelId) return
        if (now.camapsChannelImportance == importance) return
        RangemoLog.event("listener: CamAPS FX channel %s importance now %s", channelId, importance)
        _state.update { it.copy(camapsChannelId = channelId, camapsChannelImportance = importance) }
    }

    @Synchronized
    fun onCamapsNotification(dump: NotificationDump, status: CamapsStatus?) {
        if (_state.value.followerMode) return
        if (status == null) {
            // Its channel isn't tracked: an unreadable post may be a CamAPS FX alarm, which the
            // minimize card must never point at.
            _state.update { it.copy(lastDump = dump, camapsPackage = dump.packageName) }
            return
        }
        val prevAutoMode = _state.value.status?.autoMode
        pruneActiveMode(clock())
        pruneActiveInsight(clock())
        val mmol = status.mmol
        val added = mmol != null && log.add(Reading(dump.postTime, mmol, status.bound))
        val readings = log.all
        val trend = TrendCalculator.trend(readings)
        RangemoLog.event(
            "readings: %s at %s (%s readings), trend %s %s/min",
            if (added) "added" else "unchanged", dump.postTime, readings.size, trend?.arrow, trend?.mmolPerMinute,
        )
        _state.update {
            it.copy(
                readings = readings,
                trend = trend,
                status = status,
                statusTime = dump.postTime,
                camapsPackage = dump.packageName,
                lastDump = dump,
                camapsChannelId = dump.channelId,
                camapsChannelImportance = dump.channelImportance,
            )
        }
        if (status.autoMode != null && status.autoMode != prevAutoMode) {
            addEvent(HistoryEvent(dump.postTime, EventType.AUTO_MODE_CHANGED, detail = status.autoMode))
        }
        evaluateAutoMode(status.autoMode, dump.postTime)
        if (added) {
            save(log.encode())
            pruneTreatments()
            pruneEvents()
            val latest = log.latest
            val lowConfig = _state.value.lowConfig
            val config = _state.value.highConfig
            val highSince = aboveThresholdSince(readings, config.stuckHighMmol)
            latest?.let { SignalWatch.onReading(appContext, it.timeMillis, notifier, clock()) }
            // A newer reading that no longer calls for the shown alert clears it.
            val activeAlert = shownAlert ?: notifier.shownAlertKind()
            if (activeAlert != null && latest != null && alerts.applying(latest, trend, _state.value.unit, config, highSince, lowConfig)?.kind != activeAlert) {
                RangemoLog.event("alerts: %s no longer applies; cleared", activeAlert)
                notifier.cancelAlert()
                shownAlert = null
                shownAlertTime = null
            }
            // Only a reading posted just now alerts. A replay (e.g. on reconnect)
            // is history: its projection was about a moment that has passed.
            val age = latest?.let { clock() - it.timeMillis }
            if (age != null && age >= ALERT_MAX_AGE_MILLIS) {
                RangemoLog.event("alerts: reading is %s ms old; a replay doesn't alert", age)
            }
            val fresh = age != null && age < ALERT_MAX_AGE_MILLIS
            latest?.let {
                if (fresh) notifier.cancelRecheck()
                urgentLow(it, trend, fresh)
                low(it, trend, fresh)
                backInRange(it, trend, fresh)
                veryHigh(it, trend, fresh)
                high(it, trend, highSince, fresh)
            }
            latest?.takeIf { fresh }?.let {
                alerts.evaluate(
                    it,
                    trend,
                    _state.value.unit,
                    _state.value.treatments.lastOrNull(),
                    config,
                    highSince,
                    lowConfig,
                    easeOffAt = LowAck.lastEaseOff(appContext),
                    boostAt = HighAck.lastBoost(appContext),
                    now = maxOf(clock(), it.timeMillis),
                )?.let { alert ->
                    RangemoLog.event("alerts: %s (%s)", alert.kind, alert.title)
                    notifier.showAlert(alert, it.timeMillis, boostActive = activeBoostEndsAt() != null)
                    shownAlert = alert.kind
                    shownAlertTime = it.timeMillis
                    alertPrefs.edit().putLong(alert.kind.name, lastAlerted.getValue(alert.kind)).apply()
                    val eventType = when (alert.kind) {
                        AlertKind.LOW_SOON -> EventType.LOW_SOON
                        AlertKind.FALLING_FAST -> EventType.FALLING_FAST
                        AlertKind.HIGH_SOON -> EventType.HIGH_SOON
                        AlertKind.RISING_FAST -> EventType.RISING_FAST
                    }
                    addEvent(HistoryEvent(it.timeMillis, eventType))
                }
            }
            if (fresh && shownAlert == null) {
                evaluateTimelyInsight(clock())
            }
        }
        notifier.showStatus(_state.value, promote())
        if (added || status.autoMode != prevAutoMode) {
            sharing?.publishNow(_state.value, if (added) "reading" else "auto_mode")
        }
    }

    /** Dismisses the active home-screen insight card and cancels its notification. */
    @Synchronized
    fun dismissActiveInsight() {
        TimelyInsightsStore.dismiss(appContext)
        notifier.cancelTimelyInsight()
        if (_state.value.activeInsight != null) {
            _state.update { it.copy(activeInsight = null) }
        }
    }

    /** Turns opt-out timely insights on or off; turning off clears any active card and notification. */
    @Synchronized
    fun setTimelyInsightsEnabled(on: Boolean) {
        TimelyInsightsStore.setEnabled(appContext, on)
        if (!on) {
            notifier.cancelTimelyInsight()
            if (_state.value.activeInsight != null) {
                _state.update { it.copy(activeInsight = null) }
            }
        }
    }

    /** Drops an active home-screen insight card once its 24-hour window passes. */
    @Synchronized
    fun pruneActiveInsight(now: Long = clock()) {
        val current = _state.value.activeInsight ?: return
        if (TimelyInsightsStore.enabled(appContext) && app.rangemo.core.TimelyInsights.isActiveCard(current, now)) return
        TimelyInsightsStore.dismiss(appContext)
        _state.update { it.copy(activeInsight = null) }
    }

    private fun evaluateTimelyInsight(now: Long) {
        pruneActiveInsight(now)
        val current = _state.value
        if (current.followerMode || current.activeInsight != null) return
        if (!TimelyInsightsStore.enabled(appContext)) return
        val insight = app.rangemo.core.TimelyInsights.evaluate(
            readings = current.readings,
            now = now,
            zone = zone(),
            unit = current.unit,
            treatments = current.treatments,
            lowConfig = current.lowConfig,
            highConfig = current.highConfig,
            trend = current.trend,
            lastShownAt = TimelyInsightsStore.lastShownAt(appContext),
            lastShownByKind = TimelyInsightsStore.lastShownByKind(appContext),
        ) ?: return
        RangemoLog.event("insights: showing %s (%s)", insight.kind, insight.title)
        TimelyInsightsStore.recordShown(appContext, insight)
        _state.update { it.copy(activeInsight = insight) }
        notifier.showTimelyInsight(insight)
    }

    companion object {
        /** History detail for an alarm sounding again once a snooze ran out. */
        const val AGAIN = "Again"

        /** CamAPS posts as a reading arrives; anything older is a replay. */
        const val ALERT_MAX_AGE_MILLIS = 2 * 60_000L
        /** Exact alarms can fire a moment before the scheduled wall-clock boundary. */
        private const val RECHECK_EARLY_SLACK_MILLIS = 5_000L
        private const val KEY_UNIT = "unit"
        private const val KEY_TREATMENTS = "treatments"
        private const val KEY_LOW_MMOL = "low_mmol"
        private const val KEY_URGENT_LOW_MMOL = "urgent_low_mmol"
        private const val KEY_LOW_SNOOZE_MINUTES = "low_snooze_minutes"
        private const val KEY_STUCK_HIGH_MMOL = "stuck_high_mmol"
        private const val KEY_STUCK_HIGH_MINUTES = "stuck_high_minutes"
        private const val KEY_VERY_HIGH_MMOL = "very_high_mmol"
        private const val KEY_HIGH_SNOOZE_MINUTES = "high_snooze_minutes"
        private const val KEY_HIGH_HELP_AFTER_MINUTES = "high_help_after_minutes"
        private const val KEY_MSG_FIRST_HIGH = "msg_first_high"
        private const val KEY_MSG_SECOND_HIGH = "msg_second_high"
        private const val KEY_MSG_VERY_HIGH = "msg_very_high"
        private const val KEY_MSG_LOW = "msg_low"
        private const val KEY_MSG_URGENT_LOW = "msg_urgent_low"
        private const val KEY_SWIPE_SNOOZE_MINUTES = "swipe_snooze_minutes"
        private const val KEY_ACTIVE_MODE = "active_mode"
        private const val KEY_ACTIVE_MODE_ENDS_AT = "active_mode_ends_at"
        private const val KEY_AUTO_MODE_ATTEMPTING_SINCE = "auto_mode_attempting_since"
        private const val KEY_AUTO_MODE_LAST_ALERT_AT = "auto_mode_last_alert_at"
        private const val KEY_KETONE_CAUTION_MMOL = "ketone_caution_mmol"
        private const val KEY_KETONE_URGENT_MMOL = "ketone_urgent_mmol"
        private const val KEY_MEAL_PRESETS = "meal_presets"
        private const val KEY_AUTO_READ_PUMP_INFO_ON_TREAT = "auto_read_pump_info_on_treat"
        private const val PUMP_INFO_DEDUP_MILLIS = 30_000L
        private const val SUPPLIES_PREFS = "supplies"

        private fun supplyKey(kind: app.rangemo.core.SupplyKind) = "changed_${kind.name.lowercase()}"

        private fun android.content.SharedPreferences.Editor.putOrRemoveString(
            key: String,
            value: String?,
        ): android.content.SharedPreferences.Editor = if (value == null) remove(key) else putString(key, value)
    }

    private fun loadMealPresets(): app.rangemo.core.MealPresets =
        app.rangemo.core.MealPresets.decode(settings.getString(KEY_MEAL_PRESETS, null))

    @Synchronized
    fun setMealPresets(presets: app.rangemo.core.MealPresets) {
        val norm = presets.normalized()
        if (_state.value.mealPresets == norm) return
        settings.edit().putString(KEY_MEAL_PRESETS, norm.encode()).apply()
        _state.update { it.copy(mealPresets = norm) }
        RangemoLog.event("meals: presets set to %s", norm.summary())
        if (!_state.value.followerMode) {
            LauncherShortcuts.publish(appContext, norm.grams)
        }
    }

    private fun loadKetoneConfig(): app.rangemo.core.KetoneConfig {
        val caution = settings.getFloat(KEY_KETONE_CAUTION_MMOL, app.rangemo.core.KetoneConfig.DEFAULT_CAUTION_MMOL.toFloat()).toDouble()
        val urgent = settings.getFloat(KEY_KETONE_URGENT_MMOL, app.rangemo.core.KetoneConfig.DEFAULT_URGENT_MMOL.toFloat()).toDouble()
        return app.rangemo.core.KetoneConfig(cautionMmol = caution, urgentMmol = urgent).normalized()
    }

    @Synchronized
    fun setKetoneConfig(config: app.rangemo.core.KetoneConfig) {
        val norm = config.normalized()
        if (_state.value.ketoneConfig == norm) return
        settings.edit()
            .putFloat(KEY_KETONE_CAUTION_MMOL, norm.cautionMmol.toFloat())
            .putFloat(KEY_KETONE_URGENT_MMOL, norm.urgentMmol.toFloat())
            .apply()
        _state.update { it.copy(ketoneConfig = norm) }
        RangemoLog.event("ketones: thresholds set to %s", norm.summary())
    }

    /** Records a blood ketone reading (mmol/L) in on-device event history and returns its severity level. */
    @Synchronized
    fun recordKetones(mmol: Double, now: Long = clock()): app.rangemo.core.KetoneLevel {
        val level = app.rangemo.core.Ketones.level(mmol, _state.value.ketoneConfig)
        val formatted = app.rangemo.core.Ketones.format(mmol)
        RangemoLog.event("ketones: recorded %s (%s)", formatted, level.name)
        addEvent(HistoryEvent(now, EventType.KETONES, detail = formatted))
        sharing?.publishNow(_state.value, "ketones")
        return level
    }

    /** Opt-in: automatically read CamAPS FX's Information dialog when opening Treat. */
    @Synchronized
    fun setAutoReadPumpInfoOnTreat(enabled: Boolean) {
        if (_state.value.autoReadPumpInfoOnTreat == enabled) return
        settings.edit().putBoolean(KEY_AUTO_READ_PUMP_INFO_ON_TREAT, enabled).apply()
        _state.update { it.copy(autoReadPumpInfoOnTreat = enabled) }
        RangemoLog.event("pump info: auto-read on Treat set to %s", enabled)
    }

    /** Stores a fresh snapshot parsed from CamAPS FX's Information dialog and publishes it to followers. */
    @Synchronized
    fun onPumpInfoObserved(info: app.rangemo.core.PumpInfoSnapshot) {
        if (_state.value.followerMode) return
        val prev = _state.value.pumpInfo
        if (prev != null && info.capturedAt < prev.capturedAt) return
        if (prev != null && info.sameValuesAs(prev) && info.capturedAt - prev.capturedAt < PUMP_INFO_DEDUP_MILLIS) return
        _state.update { it.copy(pumpInfo = info) }
        RangemoLog.event("pump info: captured snapshot")
        sharing?.publishNow(_state.value, "pump_info")
    }

    private fun load(): ReadingLog = try {
        if (file.exists()) ReadingLog.decode(file.readText()) else ReadingLog()
    } catch (e: IOException) {
        RangemoLog.failure(e, "readings: couldn't read the saved readings; starting empty")
        ReadingLog()
    }

    private fun save(text: String) = writer.execute {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) RangemoLog.error("readings: couldn't replace the saved readings")
        } catch (e: IOException) {
            RangemoLog.failure(e, "readings: couldn't save the readings")
        }
    }

    private fun loadEvents(): EventLog = try {
        if (eventFile.exists()) EventLog.decode(eventFile.readText()) else EventLog()
    } catch (e: IOException) {
        RangemoLog.failure(e, "events: couldn't read the saved events; starting empty")
        EventLog()
    }

    private fun persistAutoModeTiming() {
        val editor = alertPrefs.edit()
        attemptingSince?.let { editor.putLong(KEY_AUTO_MODE_ATTEMPTING_SINCE, it) }
            ?: editor.remove(KEY_AUTO_MODE_ATTEMPTING_SINCE)
        lastAutoModeAlertAt?.let { editor.putLong(KEY_AUTO_MODE_LAST_ALERT_AT, it) }
            ?: editor.remove(KEY_AUTO_MODE_LAST_ALERT_AT)
        editor.apply()
    }

    private fun evaluateAutoMode(autoMode: String?, postTime: Long) {
        if (autoMode == null) return
        val now = maxOf(clock(), postTime)
        if (app.rangemo.core.AutoModeAlert.isOn(autoMode)) {
            attemptingSince = null
            lastAutoModeAlertAt = null
            persistAutoModeTiming()
            _state.update { it.copy(autoModeIssue = null, autoModeTime = postTime) }
            notifier.cancelAutoMode()
            return
        }
        attemptingSince = if (app.rangemo.core.AutoModeAlert.isAttempting(autoMode)) {
            attemptingSince ?: postTime
        } else {
            null
        }
        val issue = app.rangemo.core.AutoModeAlert.issue(autoMode, attemptingSince, now)
        _state.update { it.copy(autoModeIssue = issue, autoModeTime = postTime) }
        if (issue == null) {
            notifier.cancelAutoMode()
        } else {
            val fresh = clock() - postTime < ALERT_MAX_AGE_MILLIS
            if (fresh && !_state.value.followerMode) {
                if (app.rangemo.core.AutoModeAlert.shouldAlert(issue, lastAutoModeAlertAt, now)) {
                    if (notifier.showAutoModeAlert(issue, postTime)) {
                        lastAutoModeAlertAt = now
                    }
                } else if (notifier.autoModeShowing()) {
                    notifier.showAutoModeAlert(issue, postTime, quiet = true)
                }
            }
        }
        persistAutoModeTiming()
    }

    private fun saveEvents(text: String) = writer.execute {
        try {
            val tmp = File(eventFile.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(eventFile)) RangemoLog.error("events: couldn't replace the saved events")
        } catch (e: IOException) {
            RangemoLog.failure(e, "events: couldn't save the events")
        }
    }
}
