package app.rangemo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowInvite
import app.rangemo.core.FollowerAlertConfig
import app.rangemo.core.FollowerEscalationPolicy
import app.rangemo.core.FollowerPollPolicy
import app.rangemo.core.Heartbeat
import app.rangemo.core.RangemoLog
import app.rangemo.core.SyncFetchResult
import app.rangemo.core.SyncSource
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Coordinates Follower mode: pairing, consolidated Doze-safe polling,
 * unanswered-alert escalation, and Signal loss checks (`docs/SHARING.md` §5, §6).
 *
 * In Follower mode, [SignalWatch] does not schedule a separate alarm; every
 * poll attempt runs both [FollowerEscalationPolicy.evaluate] and [Heartbeat.check]
 * so polling never competes with Signal loss for Android Doze alarm quota.
 */
class FollowerSyncManager(
    context: Context,
    val store: FollowerStore,
    private val repository: GlucoseRepository,
    private val notifier: StatusNotifier,
    private val executor: Executor = Executors.newSingleThreadExecutor(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowHttpLocalhost: Boolean = BuildConfig.DEBUG,
    private val batteryUnrestricted: () -> Boolean = { Reliability.batteryUnrestricted(context) },
    private val sourceFactory: (FollowerConfig) -> SyncSource = { cfg ->
        E2eeRelayClient(
            relayUrl = cfg.relayUrl,
            channelId = cfg.channelId,
            encryptionKey = cfg.encryptionKey,
            readToken = cfg.readToken,
            allowHttpLocalhost = allowHttpLocalhost,
        )
    },
) {
    private val appContext = context.applicationContext
    private val _uiState = MutableStateFlow(store.uiState())
    val uiState: StateFlow<FollowerUiState> = _uiState
    private val _activeEscalation = MutableStateFlow(computeActiveEscalation(clock()))
    val activeEscalation: StateFlow<FollowerEscalationPolicy.Decision.Escalate?> = _activeEscalation
    private val pairingGeneration = AtomicLong(0L)
    private val stateLock = Any()
    private var lastRecordedEscalation: Pair<EscalationTier, Long>? = null

    internal fun nowMillis(): Long = clock()

    fun isFollowerMode(): Boolean = store.appMode() == AppMode.FOLLOWER

    private fun computeActiveEscalation(now: Long): FollowerEscalationPolicy.Decision.Escalate? {
        if (!isFollowerMode()) return null
        val config = store.loadFollower() ?: return null
        val cached = store.loadCachedSnapshot() ?: return null
        return FollowerEscalationPolicy.evaluate(
            cached, now, config.alertConfig, config.dismissedAlerts,
        ) as? FollowerEscalationPolicy.Decision.Escalate
    }

    /** Pairs this phone as a Follower from an invite URI, clearing local readings to prevent mixing people. */
    fun pair(
        inviteUri: String,
        personName: String,
        patientPhone: String,
    ): Result<FollowerUiState> {
        val invite = try {
            FollowInvite.parse(inviteUri, allowHttpLocalhost)
        } catch (e: IllegalArgumentException) {
            val safe = IllegalArgumentException(e.message ?: "Invalid invite URI")
            RangemoLog.failure(safe, "follower: invalid invite URI")
            return Result.failure(safe)
        }
        val updated = synchronized(stateLock) {
            pairingGeneration.incrementAndGet()
            val config = try {
                store.savePairing(invite, personName, patientPhone, pairedAt = clock())
            } catch (e: Exception) {
                RangemoLog.failure(e, "follower: couldn't save pairing credentials")
                return Result.failure(IllegalStateException("Couldn't protect pairing keys on this device", e))
            }
            RangemoLog.event("follower: paired channel %s", config.redactedChannelId)
            _activeEscalation.value = null
            lastRecordedEscalation = null
            enterFollowerEnvironment(config.personName, clearReadings = true)
            store.uiState().also { _uiState.value = it }
        }
        pollNow()
        return Result.success(updated)
    }

    /** Switches to Follower mode without pairing yet (no-op if already in Follower mode). */
    fun enterFollowerModeUnpaired() {
        synchronized(stateLock) {
            if (isFollowerMode()) return
            pairingGeneration.incrementAndGet()
            store.setAppMode(AppMode.FOLLOWER)
            _activeEscalation.value = null
            lastRecordedEscalation = null
            enterFollowerEnvironment(store.loadFollower()?.personName, clearReadings = true)
            _uiState.value = store.uiState()
        }
    }

    /** Switches back to Primary mode, clearing follower credentials and restoring Primary alarms (no-op if already Primary). */
    fun switchToPrimary() {
        synchronized(stateLock) {
            if (!isFollowerMode() && store.loadFollower() == null) return
            RangemoLog.event("follower: switching to primary mode")
            pairingGeneration.incrementAndGet()
            _activeEscalation.value = null
            lastRecordedEscalation = null
            cancelPollAlarm()
            notifier.cancelFollowerEscalations()
            notifier.cancelSignalLoss()
            store.clearFollower()
            store.setAppMode(AppMode.PRIMARY)
            repository.setFollowerMode(follower = false, personName = null, clearReadings = true)
            LauncherShortcuts.publish(appContext, repository.state.value.mealPresets.grams)
            Reliability.restoreAlarms(appContext)
            _uiState.value = store.uiState()
        }
    }

    /** Stops following the current person while staying in Follower mode. */
    fun stopFollowing() {
        synchronized(stateLock) {
            RangemoLog.event("follower: stopped following")
            clearFollowing()
            _uiState.value = store.uiState()
        }
    }

    /** Forgets the person followed and deletes their readings and events; call with [stateLock] held. */
    private fun clearFollowing() {
        pairingGeneration.incrementAndGet()
        _activeEscalation.value = null
        lastRecordedEscalation = null
        cancelPollAlarm()
        notifier.cancelFollowerEscalations()
        notifier.cancelSignalLoss()
        store.clearFollower()
        repository.setFollowerMode(follower = true, personName = null, clearReadings = true)
    }

    fun setPersonDetails(name: String, phone: String) {
        synchronized(stateLock) {
            store.savePersonDetails(name, phone)
            repository.setFollowerMode(follower = isFollowerMode(), personName = name.trim().ifBlank { null }, clearReadings = false)
            _uiState.value = store.uiState()
        }
    }

    fun setAlertConfig(config: FollowerAlertConfig) {
        val generation = synchronized(stateLock) {
            store.saveAlertConfig(config)
            RangemoLog.event("follower: alert config updated (%s)", store.uiState().alertsSummary())
            _uiState.value = store.uiState()
            pairingGeneration.get()
        }
        if (isFollowerMode() && store.loadFollower() != null) {
            executor.execute {
                synchronized(stateLock) {
                    evaluateAndSchedule(clock(), generation)
                }
            }
        }
    }

    /** Dismisses an escalated alert locally on the follower phone only. */
    fun dismissEscalation(tier: EscalationTier, alertSince: Long) {
        val generation = synchronized(stateLock) {
            val alreadyDismissed = store.loadDismissedAlerts()[tier] == alertSince
            store.recordDismissed(tier, alertSince)
            notifier.cancelFollowerEscalations()
            if (_activeEscalation.value?.let { it.tier == tier && it.alertSince == alertSince } == true) {
                _activeEscalation.value = null
            }
            if (!alreadyDismissed) {
                repository.recordEvent(
                    app.rangemo.core.HistoryEvent(
                        timeMillis = clock(),
                        type = app.rangemo.core.EventType.FOLLOWER_DISMISSED,
                        source = app.rangemo.core.EventSource.FOLLOWER,
                        detail = tierLabel(tier),
                    ),
                )
            }
            RangemoLog.event("follower: dismissed %s (since %s) locally", tier, alertSince)
            pairingGeneration.get()
        }
        if (isFollowerMode() && store.loadFollower() != null) {
            executor.execute {
                synchronized(stateLock) {
                    evaluateAndSchedule(clock(), generation)
                }
            }
        }
    }

    /** Dismisses the escalation carried on [intent], returning true if extras were present and valid. */
    fun dismissEscalationFromIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val tierName = intent.getStringExtra(EXTRA_TIER) ?: return false
        val tier = EscalationTier.entries.firstOrNull { it.name == tierName } ?: return false
        val since = intent.getLongExtra(EXTRA_ALERT_SINCE, 0L)
        if (since <= 0L) return false
        dismissEscalation(tier, since)
        return true
    }

    /** Dismisses whichever follower escalation is currently active on this phone, if any. */
    fun dismissActiveEscalation(): Boolean {
        if (!isFollowerMode()) return false
        val active = synchronized(stateLock) {
            _activeEscalation.value ?: computeActiveEscalation(clock())
        } ?: return false
        dismissEscalation(active.tier, active.alertSince)
        return true
    }

    /** Runs a consolidated fetch + escalation + Signal loss check off the main thread. */
    fun pollNow(onDone: (() -> Unit)? = null) {
        val generation = synchronized(stateLock) {
            if (!isFollowerMode() || store.loadFollower() == null) {
                cancelPollAlarm()
                onDone?.invoke()
                return
            }
            pairingGeneration.get()
        }
        executor.execute {
            try {
                pollBlocking(generation)
            } catch (e: Exception) {
                RangemoLog.failure(e, "follower: poll failed unexpectedly")
            } finally {
                onDone?.invoke()
            }
        }
    }

    internal fun pollBlocking(expectedGeneration: Long = pairingGeneration.get()) {
        val config = synchronized(stateLock) {
            if (pairingGeneration.get() != expectedGeneration) return
            if (!isFollowerMode()) {
                cancelPollAlarm()
                return
            }
            store.loadFollower() ?: run {
                cancelPollAlarm()
                return
            }
        }
        val now = clock()
        // Network I/O runs outside stateLock; generation check below discards stale results if pairing changed.
        val result = sourceFactory(config).fetch(config.lastSeq)
        synchronized(stateLock) {
            if (pairingGeneration.get() != expectedGeneration) {
                RangemoLog.event("follower: discarding fetch result after pairing changed")
                return
            }
            val currentName = store.loadFollower()?.personName?.ifBlank { null }
            when (result) {
                is SyncFetchResult.Updated -> {
                    store.recordUpdated(result.snapshot.seq, now, result.snapshot)
                    repository.onFollowerSnapshot(result.snapshot, currentName)
                }
                SyncFetchResult.Unchanged -> {
                    store.recordUnchanged(now)
                    repository.pruneActiveMode(now = now, redrawStatus = true)
                }
                is SyncFetchResult.Failed -> {
                    store.recordFailure(result.reason)
                    repository.pruneActiveMode(now = now, redrawStatus = true)
                }
                SyncFetchResult.Revoked -> {
                    // They stopped sharing: delete their readings and events from this phone too.
                    RangemoLog.event("follower: sharing was revoked; deleting their history from this phone")
                    clearFollowing()
                    store.recordSharingEnded(currentName.orEmpty())
                    _uiState.value = store.uiState()
                    return
                }
            }
            evaluateAndSchedule(now, expectedGeneration)
        }
    }

    private fun evaluateAndSchedule(now: Long, expectedGeneration: Long) {
        if (pairingGeneration.get() != expectedGeneration) return
        val config = store.loadFollower() ?: run {
            _activeEscalation.value = null
            cancelPollAlarm()
            _uiState.value = store.uiState()
            return
        }
        val cached = store.loadCachedSnapshot()
        val unit = repository.state.value.unit
        val latest = repository.state.value.latest ?: cached?.latest

        // 1. Evaluate unanswered-alert escalation (even if relay is unreachable, using cached snapshot).
        var pendingEscalateAt: Long? = null
        when (val decision = FollowerEscalationPolicy.evaluate(cached, now, config.alertConfig, config.dismissedAlerts)) {
            is FollowerEscalationPolicy.Decision.Escalate -> {
                _activeEscalation.value = decision
                val key = decision.tier to decision.alertSince
                if (lastRecordedEscalation != key) {
                    lastRecordedEscalation = key
                    repository.recordEvent(
                        app.rangemo.core.HistoryEvent(
                            timeMillis = now,
                            type = app.rangemo.core.EventType.FOLLOWER_ESCALATION,
                            source = app.rangemo.core.EventSource.FOLLOWER,
                            detail = tierLabel(decision.tier),
                        ),
                    )
                }
                val msg = FollowerEscalationPolicy.message(config.personName, decision, latest, unit, now)
                val postedId = notifier.showFollowerEscalation(decision, msg, config.patientPhone, latest?.timeMillis)
                notifier.cancelFollowerEscalations(exceptId = postedId)
            }
            is FollowerEscalationPolicy.Decision.Pending -> {
                _activeEscalation.value = null
                lastRecordedEscalation = null
                pendingEscalateAt = decision.escalateAt
                notifier.cancelFollowerEscalations()
            }
            FollowerEscalationPolicy.Decision.Quiet -> {
                _activeEscalation.value = null
                lastRecordedEscalation = null
                notifier.cancelFollowerEscalations()
            }
        }

        // 2. Consolidated Signal loss check (no separate SignalWatch alarm in Follower mode).
        val latestTime = latest?.timeMillis
        val quietSince = latestTime ?: config.pairedAt.takeIf { it > 0L }
        if (latestTime != null && now - latestTime < Heartbeat.QUIET_MILLIS) {
            notifier.cancelSignalLoss()
            if (config.lastSignalWarnAt != null) store.setSignalWarnAt(null)
        } else {
            when (val heartbeat = Heartbeat.check(quietSince, now, config.lastSignalWarnAt)) {
                is Heartbeat.Decision.Warn -> {
                    val unreachable = config.consecutiveNetworkFailures > 0
                    RangemoLog.warning(
                        "follower: no glucose for %s min (relay unreachable=%s)",
                        heartbeat.quietMinutes, unreachable,
                    )
                    notifier.showFollowerSignalLoss(
                        quietMinutes = heartbeat.quietMinutes,
                        since = latestTime,
                        personName = config.personName,
                        relayUnreachable = unreachable,
                    )
                    repository.recordEvent(
                        app.rangemo.core.HistoryEvent(
                            timeMillis = now,
                            type = app.rangemo.core.EventType.SIGNAL_LOSS,
                            source = app.rangemo.core.EventSource.FOLLOWER,
                            detail = if (unreachable) {
                                "Relay unreachable (${heartbeat.quietMinutes} min)"
                            } else {
                                "No glucose (${heartbeat.quietMinutes} min)"
                            },
                        ),
                    )
                    (appContext as? RangemoApp)?.refreshWidgets()
                    store.setSignalWarnAt(now)
                }
                is Heartbeat.Decision.CheckAt, Heartbeat.Decision.Idle -> Unit
            }
        }

        // 3. Schedule next poll respecting Doze and pending escalation deadline.
        val nextAt = FollowerPollPolicy.nextPollAt(
            now = now,
            latestReadingTime = latestTime,
            consecutiveMisses = config.consecutiveMisses,
            unrestrictedBattery = batteryUnrestricted(),
            pendingEscalateAt = pendingEscalateAt,
        )
        Alarms.set(appContext, nextAt, pollPendingIntent(appContext))
        RangemoLog.verbose("follower: next poll at %s (pendingEscalate=%s)", nextAt, pendingEscalateAt)
        _uiState.value = store.uiState()
    }

    private fun enterFollowerEnvironment(personName: String?, clearReadings: Boolean) {
        (appContext as? RangemoApp)?.sharing?.let { primary ->
            if (primary.uiState.value.active) {
                primary.setPaused(true, repository.state.value)
            }
        }
        SignalWatch.cancel(appContext)
        ActiveModeExpiry.schedule(appContext, null)
        MealReminders.suspend(appContext)
        CalendarMealReminders.suspend(appContext)
        RestaurantReminders.suspend(appContext)
        Recheck.cancel(appContext)
        WeeklyReports.suspend(appContext)
        TimelyInsightsStore.suspend(appContext)
        notifier.cancelAlert()
        notifier.cancelSignalLoss()
        notifier.cancelLow()
        notifier.cancelUrgentLow()
        notifier.cancelVeryHigh()
        notifier.cancelHigh()
        notifier.cancelBackInRange()
        notifier.cancelRecheck()
        notifier.cancelMealReminder()
        notifier.cancelPreBolus()
        notifier.cancelWeeklyReport()
        notifier.cancelAutoMode()
        notifier.cancelFollowerEscalations()
        LauncherShortcuts.clear(appContext)
        repository.setFollowerMode(follower = true, personName = personName?.ifBlank { null }, clearReadings = clearReadings)
    }

    fun cancelPollAlarm() {
        appContext.getSystemService(AlarmManager::class.java).cancel(pollPendingIntent(appContext))
    }

    /** Recomputes the active follower escalation title/body at [now] so reading age and stale wording stay current between polls. */
    internal fun refreshedEscalationMessage(now: Long): FollowerEscalationPolicy.Message? = synchronized(stateLock) {
        if (!isFollowerMode()) return null
        val config = store.loadFollower() ?: return null
        val active = _activeEscalation.value ?: computeActiveEscalation(now) ?: return null
        val liveDecision = active.copy(
            unansweredMinutes = (now - active.alertSince).coerceAtLeast(0L) / 60_000L,
        )
        val latest = repository.state.value.latest ?: store.loadCachedSnapshot()?.latest
        FollowerEscalationPolicy.message(
            personName = config.personName,
            decision = liveDecision,
            latest = latest,
            unit = repository.state.value.unit,
            now = now,
        )
    }

    /** Non-secret summary for BugReport. */
    fun bugReportSummary(now: Long = clock()): String {
        if (!isFollowerMode()) return "primary"
        val cfg = store.loadFollower() ?: return "follower (unpaired)"
        val checked = cfg.lastSuccessAt?.let { "${maxOf(0L, (now - it) / 1000L)}s ago" } ?: "never"
        val err = cfg.lastError?.let { ", last error: $it" } ?: ""
        return "follower (channel ${cfg.redactedChannelId}, seq ${cfg.lastSeq ?: 0}, last check $checked$err)"
    }

    private fun tierLabel(tier: EscalationTier): String = when (tier) {
        EscalationTier.HELP_REQUESTED -> "Help requested"
        EscalationTier.URGENT_LOW -> "Urgent low"
        EscalationTier.LOW -> "Low"
        EscalationTier.VERY_HIGH -> "Very high"
        EscalationTier.STUCK_HIGH -> "Stuck high"
    }

    companion object {
        const val ACTION_POLL = "app.rangemo.FOLLOWER_POLL"
        const val ACTION_DISMISS = "app.rangemo.FOLLOWER_DISMISS"
        const val EXTRA_TIER = "tier"
        const val EXTRA_ALERT_SINCE = "alert_since"
        const val EXTRA_DISMISS_ACTIVE = "dismiss_active"
        const val EXTRA_PHONE = "phone"

        internal fun pollPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 40,
            Intent(context, FollowerSyncReceiver::class.java).setAction(ACTION_POLL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Wakes up to poll the relay, evaluate escalations, and check Signal loss in Follower mode. */
class FollowerSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RangemoLog.event("follower: poll alarm")
        val pending = goAsync()
        context.follower.pollNow { pending?.finish() }
    }
}

/** Handles local Dismiss on a Follower escalation alarm notification. */
class FollowerDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.follower.dismissEscalationFromIntent(intent)
    }
}

/** Opens the phone dialer (`ACTION_DIAL`, no `CALL_PHONE` permission) from a Follower alert's Call button. */
class FollowerCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        if (!follower.dismissEscalationFromIntent(intent)) {
            follower.dismissActiveEscalation()
        }
        val phone = intent.getStringExtra(FollowerSyncManager.EXTRA_PHONE).orEmpty().trim()
        val dial = Intent(Intent.ACTION_DIAL).apply {
            if (phone.isNotEmpty()) data = Uri.parse("tel:${Uri.encode(phone)}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(dial)
            RangemoLog.event("follower: opened dialer")
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "follower: no phone app available")
            Toast.makeText(this, "No phone app available.", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}

/**
 * Non-exported trampoline for tapping a Follower alert or Alarm sounding notification:
 * dismisses the follower escalation locally on this phone and opens [MainActivity].
 */
class FollowerOpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!follower.dismissEscalationFromIntent(intent)) {
            follower.dismissActiveEscalation()
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        finish()
    }
}
