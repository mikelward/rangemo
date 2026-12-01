package app.rangemo

import android.content.Context
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.FollowInvite
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SharingCrypto
import app.rangemo.core.RangemoLog
import app.rangemo.core.SyncPublishResult
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Coordinates Primary-to-relay snapshot uploads, unanswered alert tracking,
 * corrective actions, and Help requests (`docs/SHARING.md` §3, §5, §6).
 *
 * When sharing is off (the default), makes zero network requests.
 */
class PrimarySyncManager(
    context: Context,
    private val store: SharingStore,
    val alerts: PrimaryAlertTracker = PrimaryAlertTracker(context),
    private val executor: Executor = Executors.newSingleThreadExecutor(),
    private val scheduler: (Long, Runnable) -> Unit = defaultScheduler(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowHttpLocalhost: Boolean = BuildConfig.DEBUG,
    private val clientFactory: (PrimarySharingConfig) -> E2eeRelayClient = { cfg ->
        E2eeRelayClient(
            relayUrl = cfg.relayUrl,
            channelId = cfg.channelId,
            encryptionKey = cfg.encryptionKey,
            writeToken = cfg.writeToken,
            readTokens = listOf(cfg.readToken),
            allowHttpLocalhost = allowHttpLocalhost,
        )
    },
) {
    private val _uiState = MutableStateFlow(store.uiState())
    val uiState: StateFlow<PrimarySharingUiState> = _uiState

    @Volatile
    private var latestState: GlucoseState? = null
    private val uploadGeneration = AtomicLong(0L)
    @Volatile
    private var uploadRetryAttempt = 0

    private val revokeGeneration = AtomicLong(0L)
    @Volatile
    private var revokeRetryAttempt = 0

    fun familyPhone(): String = store.familyPhone()

    /** Validates [relayUrl], generates keys, enables sharing, and queues an initial snapshot upload. */
    fun startSharing(
        relayUrl: String,
        familyPhone: String,
        state: GlucoseState,
    ): Result<PrimarySharingUiState> {
        val validatedUrl = try {
            FollowInvite.validateRelayUrl(relayUrl, allowHttpLocalhost)
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "sharing: invalid relay URL")
            return Result.failure(e)
        }
        val config = try {
            store.createPrimary(validatedUrl, familyPhone)
        } catch (e: Exception) {
            RangemoLog.failure(e, "sharing: couldn't save sharing credentials")
            return Result.failure(IllegalStateException("Couldn't protect sharing keys on this device", e))
        }
        RangemoLog.event("sharing: started channel %s", config.redactedChannelId)
        val updated = store.uiState()
        _uiState.value = updated
        publishNow(state, "started")
        return Result.success(updated)
    }

    fun setPaused(paused: Boolean, state: GlucoseState) {
        if (store.loadPrimary() == null) return
        store.setPaused(paused)
        RangemoLog.event("sharing: %s", if (paused) "paused" else "resumed")
        if (paused) {
            uploadGeneration.incrementAndGet()
            uploadRetryAttempt = 0
        }
        _uiState.value = store.uiState()
        if (!paused) publishNow(state, "resumed")
    }

    fun setFamilyPhone(phone: String) {
        store.saveFamilyPhone(phone)
        RangemoLog.event("sharing: family phone %s", if (phone.isBlank()) "cleared" else "updated")
        _uiState.value = store.uiState()
    }

    /**
     * Immediately stops uploads and wipes active local keys, while persisting revocation
     * credentials until the relay confirms `DELETE` succeeded.
     */
    fun stopAndRevoke() {
        uploadGeneration.incrementAndGet()
        uploadRetryAttempt = 0
        val existing = store.loadPrimary()
        if (existing != null) {
            store.addPendingRevocation(existing.relayUrl, existing.channelId, existing.writeToken)
        }
        store.clearPrimary()
        _uiState.value = store.uiState()
        if (existing == null) return
        RangemoLog.event("sharing: stopping and revoking channel %s", existing.redactedChannelId)
        retryPendingRevocation()
    }

    /** Retries all pending channel `DELETE`s if earlier revocations failed while offline. */
    fun retryPendingRevocation() {
        if (store.loadPendingRevocations().isEmpty()) return
        val generation = revokeGeneration.incrementAndGet()
        revokeRetryAttempt = 0
        executor.execute { attemptPendingRevocations(generation) }
    }

    private fun attemptPendingRevocations(generation: Long) {
        val pendingList = store.loadPendingRevocations()
        if (pendingList.isEmpty()) {
            revokeRetryAttempt = 0
            _uiState.value = store.uiState()
            return
        }
        var anyRetryableFailure = false
        for (pending in pendingList) {
            val client = clientFactory(
                PrimarySharingConfig(
                    enabled = false,
                    paused = false,
                    relayUrl = pending.relayUrl,
                    channelId = pending.channelId,
                    writeToken = pending.writeToken,
                    readToken = "",
                    encryptionKey = ByteArray(SharingCrypto.KEY_BYTES),
                    seq = 0L,
                ),
            )
            when (val result = client.deleteChannel()) {
                SyncPublishResult.Ok -> {
                    store.clearPendingRevocation(pending.channelId)
                }
                is SyncPublishResult.Failed -> {
                    store.updatePendingRevocationError(pending.channelId, result.reason)
                    if (result.retryable) anyRetryableFailure = true
                }
            }
        }
        val remaining = store.loadPendingRevocations()
        if (remaining.isEmpty()) {
            revokeRetryAttempt = 0
        } else if (anyRetryableFailure && revokeGeneration.get() == generation && revokeRetryAttempt < RETRY_DELAYS_MILLIS.size) {
            val attempt = revokeRetryAttempt++
            val delayMs = RETRY_DELAYS_MILLIS[attempt]
            RangemoLog.event(
                "sharing: scheduling revoke retry %s/%s in %sms (%s channel(s) pending)",
                attempt + 1,
                RETRY_DELAYS_MILLIS.size,
                delayMs,
                remaining.size,
            )
            scheduler(
                delayMs,
                Runnable {
                    executor.execute {
                        if (revokeGeneration.get() == generation) {
                            attemptPendingRevocations(generation)
                        }
                    }
                },
            )
        }
        _uiState.value = store.uiState()
    }

    /**
     * Records a Help tap and immediately uploads to followers if sharing is active.
     * [onResult] is invoked after the initial upload attempt finishes with `(sent, willRetry)`.
     */
    fun requestHelp(
        state: GlucoseState,
        now: Long = clock(),
        onResult: ((sent: Boolean, willRetry: Boolean) -> Unit)? = null,
    ): Boolean {
        alerts.recordHelpRequested(now)
        RangemoLog.warning("sharing: Help requested at %s", now)
        val active = _uiState.value.active
        if (active) {
            publishNow(state, "help", onResult)
        }
        return active
    }

    /** Records a corrective action (never called on dismiss/swipe) and publishes immediately. */
    fun onCorrectiveAction(kind: CorrectiveActionKind, at: Long, state: GlucoseState) {
        alerts.recordCorrectiveAction(kind, at)
        publishNow(state, "action:${kind.name.lowercase()}")
    }

    /** Clears answered high-alert timers after a "Changed" tap and publishes immediately. */
    fun onHighChanged(includeVeryHigh: Boolean, state: GlucoseState) {
        if (includeVeryHigh) alerts.clearVeryHigh()
        alerts.clearStuckHigh()
        publishNow(state, "action:changed")
    }

    /** Clears the unanswered Stuck high timer after a "Wait" tap and publishes immediately. */
    fun onHighWait(state: GlucoseState) {
        alerts.clearStuckHigh()
        publishNow(state, "action:wait")
    }

    /** Queues an encrypted 24-hour snapshot upload on the serial background executor if active. */
    fun publishNow(
        state: GlucoseState,
        reason: String,
        onResult: ((sent: Boolean, willRetry: Boolean) -> Unit)? = null,
    ) {
        val config = store.loadPrimary()
        if (config == null || !config.enabled || config.paused) {
            onResult?.invoke(false, false)
            return
        }
        latestState = state
        val generation = uploadGeneration.incrementAndGet()
        uploadRetryAttempt = 0
        executor.execute { upload(state, reason, generation, onResult) }
    }

    private fun upload(
        state: GlucoseState,
        reason: String,
        generation: Long,
        onResult: ((sent: Boolean, willRetry: Boolean) -> Unit)? = null,
    ) {
        val config = store.loadPrimary()
        if (config == null || !config.enabled || config.paused) {
            onResult?.invoke(false, false)
            return
        }
        val snapshotState = latestState ?: state
        val now = clock()
        val seq = store.nextSeq()
        val snapshot = buildSnapshot(snapshotState, seq, now)
        val client = clientFactory(config)
        var succeeded = false
        var retryable = false
        when (val outcome = client.publishDetailed(snapshot)) {
            E2eeRelayClient.PublishOutcome.Ok -> {
                RangemoLog.verbose("sharing: published (%s) seq %s", reason, seq)
                store.recordUploadSuccess(now)
                succeeded = true
            }
            is E2eeRelayClient.PublishOutcome.Conflict -> {
                val serverSeq = outcome.serverSeq
                if (serverSeq != null && serverSeq >= seq) {
                    val bumpedSeq = store.nextSeq(minimumNext = serverSeq + 1L)
                    val retrySnapshot = buildSnapshot(snapshotState, bumpedSeq, now)
                    when (val retry = client.publishDetailed(retrySnapshot)) {
                        E2eeRelayClient.PublishOutcome.Ok -> {
                            store.recordUploadSuccess(now)
                            succeeded = true
                        }
                        is E2eeRelayClient.PublishOutcome.Conflict -> {
                            store.recordUploadFailure("Sequence conflict")
                        }
                        is E2eeRelayClient.PublishOutcome.Failed -> {
                            store.recordUploadFailure(retry.reason)
                            retryable = retry.retryable
                        }
                    }
                } else {
                    store.recordUploadFailure("Sequence conflict")
                }
            }
            is E2eeRelayClient.PublishOutcome.Failed -> {
                store.recordUploadFailure(outcome.reason)
                retryable = outcome.retryable
            }
        }
        if (succeeded) {
            uploadRetryAttempt = 0
        }
        val willRetry = !succeeded && retryable && uploadGeneration.get() == generation && uploadRetryAttempt < RETRY_DELAYS_MILLIS.size
        _uiState.value = store.uiState()
        onResult?.invoke(succeeded, willRetry)
        if (willRetry) {
            val attempt = uploadRetryAttempt++
            val delayMs = RETRY_DELAYS_MILLIS[attempt]
            RangemoLog.event(
                "sharing: scheduling upload retry %s/%s in %sms (%s)",
                attempt + 1,
                RETRY_DELAYS_MILLIS.size,
                delayMs,
                reason,
            )
            scheduler(
                delayMs,
                Runnable {
                    executor.execute {
                        if (uploadGeneration.get() == generation) {
                            upload(latestState ?: snapshotState, "$reason-retry", generation, onResult = null)
                        }
                    }
                },
            )
        }
    }

    internal fun buildSnapshot(state: GlucoseState, seq: Long, now: Long): SharedSnapshot {
        val cutoff = now - SNAPSHOT_WINDOW_MILLIS
        val recentReadings = state.readings.filter { it.timeMillis >= cutoff }
        val recentTreatments = state.treatments.filter { it >= cutoff }
        val recentEvents = state.events.filter {
            it.timeMillis >= cutoff && it.source != app.rangemo.core.EventSource.FOLLOWER
        }
        val activeMode = state.activeMode?.takeIf { it.isActive(now) }
        return SharedSnapshot(
            seq = seq,
            publishedAt = now,
            readings = recentReadings,
            autoMode = state.status?.autoMode,
            statusTime = state.statusTime,
            activeMode = activeMode,
            treatments = recentTreatments,
            activeAlerts = alerts.activeAlerts(),
            lastAction = alerts.lastAction(),
            helpRequestedAt = alerts.helpRequestedAt(),
            events = recentEvents,
            pumpInfo = state.pumpInfo?.takeIf { it.isFresh(now) },
            supplies = state.supplies.takeIf { it.changedAt.isNotEmpty() || it.limitHours.isNotEmpty() },
        )
    }

    /** Non-secret diagnostic summary for BugReport (never contains tokens, keys, URLs, or phone numbers). */
    fun bugReportSummary(now: Long = clock()): String {
        val pending = store.loadPendingRevocations()
        val pendingSuffix = if (pending.isEmpty()) {
            ""
        } else {
            val details = pending.joinToString("; ") { p ->
                val err = p.lastError?.let { ": $it" } ?: ""
                "${p.redactedChannelId}$err"
            }
            ", revoke pending (${pending.size}: $details)"
        }
        val config = store.loadPrimary() ?: return if (pending.isEmpty()) "off" else "off ($pendingSuffix)".replace("(, ", "(")
        val status = if (config.paused) "paused" else "on"
        val uploaded = config.lastUploadAt?.let { "${maxOf(0L, (now - it) / 1000L)}s ago" } ?: "never"
        val err = config.lastError?.let { ", last error: $it" } ?: ""
        return "$status (channel ${config.redactedChannelId}, seq ${config.seq}, last upload $uploaded$err$pendingSuffix)"
    }

    companion object {
        const val SNAPSHOT_WINDOW_MILLIS = 24 * 60 * 60_000L
        internal val RETRY_DELAYS_MILLIS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L)

        private val retryScheduler: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "rangemo-sharing-retry").apply { isDaemon = true }
            }
        }

        private fun defaultScheduler(): (Long, Runnable) -> Unit = { delayMs, task ->
            retryScheduler.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        }
    }
}
