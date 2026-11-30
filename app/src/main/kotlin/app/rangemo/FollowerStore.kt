package app.rangemo

import android.content.Context
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowInvite
import app.rangemo.core.FollowerAlertConfig
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SharedSnapshotCodec
import app.rangemo.core.RangemoLog
import java.security.GeneralSecurityException

/** Whether Rangemo reads local CamAPS FX notifications (Primary) or follows someone via relay (Follower). */
enum class AppMode {
    PRIMARY,
    FOLLOWER,
}

/** Stored Follower credentials and sync state (secrets stay redacted in [toString]). */
class FollowerConfig(
    val relayUrl: String,
    val channelId: String,
    val readToken: String,
    encryptionKey: ByteArray,
    val personName: String,
    val patientPhone: String = "",
    val lastSeq: Long? = null,
    val lastSuccessAt: Long? = null,
    val lastError: String? = null,
    val consecutiveMisses: Int = 0,
    val consecutiveNetworkFailures: Int = 0,
    val alertConfig: FollowerAlertConfig = FollowerAlertConfig(),
    val dismissedAlerts: Map<EscalationTier, Long> = emptyMap(),
    val lastSignalWarnAt: Long? = null,
    val pairedAt: Long = 0L,
) {
    private val keyBytes: ByteArray = encryptionKey.copyOf()
    val encryptionKey: ByteArray get() = keyBytes.copyOf()

    val redactedChannelId: String
        get() = if (channelId.length <= 6) "…" else "${channelId.take(6)}…"

    override fun toString(): String =
        "FollowerConfig(channel=$redactedChannelId, seq=$lastSeq, misses=$consecutiveMisses, netFail=$consecutiveNetworkFailures)"
}

/** Non-secret projection of Follower state for UI screens. */
data class FollowerUiState(
    val mode: AppMode = AppMode.PRIMARY,
    val paired: Boolean = false,
    val personName: String = "",
    val patientPhone: String = "",
    val relayUrl: String = "",
    val lastSuccessAt: Long? = null,
    val lastError: String? = null,
    val consecutiveNetworkFailures: Int = 0,
    val alertConfig: FollowerAlertConfig = FollowerAlertConfig(),
    /** Set once the person followed stops sharing: their name, or "" if unknown. */
    val sharingEndedBy: String? = null,
) {
    val isFollower: Boolean get() = mode == AppMode.FOLLOWER
    val relayFailing: Boolean get() = isFollower && paired && consecutiveNetworkFailures >= FAILURE_WARNING_THRESHOLD

    fun modeSummary(): String = when (mode) {
        AppMode.PRIMARY -> "My own CamAPS FX"
        AppMode.FOLLOWER -> if (paired && personName.isNotBlank()) "Following $personName" else "Follower"
    }

    fun alertsSummary(): String {
        val parts = buildList {
            alertConfig.urgentLowDelayMinutes?.let { add("Urgent low ${formatDelayShort(it)}") }
            alertConfig.lowDelayMinutes?.let { add("Low ${formatDelayShort(it)}") }
            alertConfig.veryHighDelayMinutes?.let { add("Very high ${formatDelayShort(it)}") }
            alertConfig.stuckHighDelayMinutes?.let { add("High ${formatDelayShort(it)}") }
        }
        return if (parts.isEmpty()) "Help only" else parts.joinToString(" · ")
    }

    companion object {
        const val FAILURE_WARNING_THRESHOLD = 2

        internal fun formatDelayShort(minutes: Int): String = if (minutes == 0) "immediately" else "${minutes}m"
    }
}

/**
 * Persists [AppMode], Keystore-wrapped [FollowerConfig], and Keystore-wrapped
 * cached [SharedSnapshot] (so fail-safe escalations survive process restarts).
 */
class FollowerStore(
    context: Context,
    private val protector: SecretProtector,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Live snapshot kept in memory so a Keystore wrap failure cannot drop alerts or recovery. */
    private var inMemorySnapshot: SharedSnapshot? = null

    @Synchronized
    fun appMode(): AppMode {
        val name = prefs.getString(KEY_APP_MODE, null) ?: return AppMode.PRIMARY
        return AppMode.entries.firstOrNull { it.name == name } ?: AppMode.PRIMARY
    }

    @Synchronized
    fun setAppMode(mode: AppMode) {
        prefs.edit().putString(KEY_APP_MODE, mode.name).apply()
    }

    @Synchronized
    fun loadFollower(): FollowerConfig? {
        val relayUrl = prefs.getString(KEY_RELAY_URL, null) ?: return null
        val channelId = prefs.getString(KEY_CHANNEL_ID, null) ?: return null
        val wrappedRead = prefs.getString(KEY_READ_TOKEN, null) ?: return null
        val wrappedKey = prefs.getString(KEY_ENCRYPTION_KEY, null) ?: return null
        return try {
            val readToken = protector.unwrap(wrappedRead).toString(Charsets.UTF_8)
            val key = protector.unwrap(wrappedKey)
            FollowerConfig(
                relayUrl = relayUrl,
                channelId = channelId,
                readToken = readToken,
                encryptionKey = key,
                personName = prefs.getString(KEY_PERSON_NAME, "").orEmpty(),
                patientPhone = prefs.getString(KEY_PATIENT_PHONE, "").orEmpty(),
                lastSeq = prefs.getLong(KEY_LAST_SEQ, 0L).takeIf { it > 0L },
                lastSuccessAt = prefs.getLong(KEY_LAST_SUCCESS_AT, 0L).takeIf { it > 0L },
                lastError = prefs.getString(KEY_LAST_ERROR, null),
                consecutiveMisses = prefs.getInt(KEY_MISSES, 0),
                consecutiveNetworkFailures = prefs.getInt(KEY_NET_FAILURES, 0),
                alertConfig = loadAlertConfig(),
                dismissedAlerts = loadDismissedAlerts(),
                lastSignalWarnAt = prefs.getLong(KEY_SIGNAL_WARN_AT, 0L).takeIf { it > 0L },
                pairedAt = prefs.getLong(KEY_PAIRED_AT, 0L),
            )
        } catch (e: GeneralSecurityException) {
            RangemoLog.failure(e, "follower: couldn't unwrap stored credentials")
            null
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "follower: stored credentials are malformed")
            null
        }
    }

    @Synchronized
    fun savePairing(
        invite: FollowInvite,
        personName: String,
        patientPhone: String,
        pairedAt: Long = System.currentTimeMillis(),
    ): FollowerConfig {
        val wrappedRead = protector.wrap(invite.readToken.toByteArray(Charsets.UTF_8))
        val wrappedKey = protector.wrap(invite.encryptionKey)
        val cleanName = personName.trim()
        val cleanPhone = patientPhone.trim()
        inMemorySnapshot = null
        prefs.edit()
            .remove(KEY_SHARING_ENDED_BY)
            .putString(KEY_APP_MODE, AppMode.FOLLOWER.name)
            .putString(KEY_RELAY_URL, invite.relayUrl)
            .putString(KEY_CHANNEL_ID, invite.channelId)
            .putString(KEY_READ_TOKEN, wrappedRead)
            .putString(KEY_ENCRYPTION_KEY, wrappedKey)
            .putString(KEY_PERSON_NAME, cleanName)
            .putString(KEY_PATIENT_PHONE, cleanPhone)
            .putLong(KEY_PAIRED_AT, pairedAt)
            .remove(KEY_LAST_SEQ)
            .remove(KEY_LAST_SUCCESS_AT)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_MISSES, 0)
            .putInt(KEY_NET_FAILURES, 0)
            .remove(KEY_SIGNAL_WARN_AT)
            .remove(KEY_CACHED_SNAPSHOT)
            .remove(KEY_DISMISSED_ALERTS)
            .apply()
        return loadFollower()!!
    }

    @Synchronized
    fun savePersonDetails(personName: String, patientPhone: String) {
        prefs.edit()
            .putString(KEY_PERSON_NAME, personName.trim())
            .putString(KEY_PATIENT_PHONE, patientPhone.trim())
            .apply()
    }

    @Synchronized
    fun saveAlertConfig(config: FollowerAlertConfig) {
        prefs.edit()
            .putInt(KEY_DELAY_URGENT_LOW, config.urgentLowDelayMinutes ?: DELAY_OFF)
            .putInt(KEY_DELAY_LOW, config.lowDelayMinutes ?: DELAY_OFF)
            .putInt(KEY_DELAY_VERY_HIGH, config.veryHighDelayMinutes ?: DELAY_OFF)
            .putInt(KEY_DELAY_STUCK_HIGH, config.stuckHighDelayMinutes ?: DELAY_OFF)
            .apply()
    }

    @Synchronized
    fun loadAlertConfig(): FollowerAlertConfig = FollowerAlertConfig(
        urgentLowDelayMinutes = prefs.getInt(KEY_DELAY_URGENT_LOW, FollowerAlertConfig.DEFAULT_URGENT_LOW_DELAY_MINUTES).takeIf { it >= 0 },
        lowDelayMinutes = prefs.getInt(KEY_DELAY_LOW, DELAY_OFF).takeIf { it >= 0 },
        veryHighDelayMinutes = prefs.getInt(KEY_DELAY_VERY_HIGH, DELAY_OFF).takeIf { it >= 0 },
        stuckHighDelayMinutes = prefs.getInt(KEY_DELAY_STUCK_HIGH, FollowerAlertConfig.DEFAULT_STUCK_HIGH_DELAY_MINUTES).takeIf { it >= 0 },
    )

    @Synchronized
    fun recordUpdated(seq: Long, now: Long, snapshot: SharedSnapshot) {
        inMemorySnapshot = snapshot
        val wrappedSnapshot = try {
            protector.wrap(SharedSnapshotCodec.encode(snapshot))
        } catch (e: Exception) {
            RangemoLog.failure(e, "follower: couldn't cache snapshot")
            null
        }
        prefs.edit()
            .putLong(KEY_LAST_SUCCESS_AT, now)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_MISSES, 0)
            .putInt(KEY_NET_FAILURES, 0)
            .apply {
                if (wrappedSnapshot != null) {
                    // Advance seq only together with the encrypted cache so a restart re-fetches uncached snapshots.
                    putLong(KEY_LAST_SEQ, seq)
                    putString(KEY_CACHED_SNAPSHOT, wrappedSnapshot)
                }
            }
            .apply()
    }

    @Synchronized
    fun recordUnchanged(now: Long) {
        val misses = prefs.getInt(KEY_MISSES, 0) + 1
        prefs.edit()
            .putLong(KEY_LAST_SUCCESS_AT, now)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_MISSES, misses)
            .putInt(KEY_NET_FAILURES, 0)
            .apply()
    }

    @Synchronized
    fun recordFailure(reason: String) {
        val misses = prefs.getInt(KEY_MISSES, 0) + 1
        val netFailures = prefs.getInt(KEY_NET_FAILURES, 0) + 1
        prefs.edit()
            .putString(KEY_LAST_ERROR, reason)
            .putInt(KEY_MISSES, misses)
            .putInt(KEY_NET_FAILURES, netFailures)
            .apply()
    }

    @Synchronized
    fun loadCachedSnapshot(): SharedSnapshot? {
        inMemorySnapshot?.let { return it }
        val wrapped = prefs.getString(KEY_CACHED_SNAPSHOT, null) ?: return null
        return try {
            SharedSnapshotCodec.decode(protector.unwrap(wrapped)).also { inMemorySnapshot = it }
        } catch (e: Exception) {
            RangemoLog.failure(e, "follower: couldn't read cached snapshot")
            null
        }
    }

    @Synchronized
    fun recordDismissed(tier: EscalationTier, alertSince: Long) {
        val updated = loadDismissedAlerts().toMutableMap()
        updated[tier] = alertSince
        val encoded = updated.entries.joinToString(",") { "${it.key.name}:${it.value}" }
        prefs.edit().putString(KEY_DISMISSED_ALERTS, encoded).apply()
    }

    @Synchronized
    fun loadDismissedAlerts(): Map<EscalationTier, Long> {
        val raw = prefs.getString(KEY_DISMISSED_ALERTS, null) ?: return emptyMap()
        return raw.split(',').mapNotNull { entry ->
            val parts = entry.split(':')
            val tier = parts.getOrNull(0)?.let { name -> EscalationTier.entries.firstOrNull { it.name == name } }
            val since = parts.getOrNull(1)?.toLongOrNull()
            if (tier != null && since != null) tier to since else null
        }.toMap()
    }

    @Synchronized
    fun setSignalWarnAt(at: Long?) {
        prefs.edit().apply {
            if (at == null) remove(KEY_SIGNAL_WARN_AT) else putLong(KEY_SIGNAL_WARN_AT, at)
        }.apply()
    }

    @Synchronized
    fun clearFollower() {
        inMemorySnapshot = null
        prefs.edit()
            .remove(KEY_RELAY_URL)
            .remove(KEY_CHANNEL_ID)
            .remove(KEY_READ_TOKEN)
            .remove(KEY_ENCRYPTION_KEY)
            .remove(KEY_PERSON_NAME)
            .remove(KEY_PATIENT_PHONE)
            .remove(KEY_LAST_SEQ)
            .remove(KEY_LAST_SUCCESS_AT)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_MISSES, 0)
            .putInt(KEY_NET_FAILURES, 0)
            .remove(KEY_SIGNAL_WARN_AT)
            .remove(KEY_PAIRED_AT)
            .remove(KEY_CACHED_SNAPSHOT)
            .remove(KEY_DISMISSED_ALERTS)
            .apply()
    }

    /** Remembers that [personName] stopped sharing, to say so until the next pairing. */
    @Synchronized
    fun recordSharingEnded(personName: String) {
        prefs.edit().putString(KEY_SHARING_ENDED_BY, personName).apply()
    }

    @Synchronized
    fun uiState(): FollowerUiState {
        val mode = appMode()
        val cfg = loadFollower()
        return FollowerUiState(
            mode = mode,
            paired = cfg != null,
            personName = cfg?.personName.orEmpty(),
            patientPhone = cfg?.patientPhone.orEmpty(),
            relayUrl = cfg?.relayUrl.orEmpty(),
            lastSuccessAt = cfg?.lastSuccessAt,
            lastError = cfg?.lastError,
            consecutiveNetworkFailures = cfg?.consecutiveNetworkFailures ?: 0,
            alertConfig = loadAlertConfig(),
            sharingEndedBy = if (cfg == null) prefs.getString(KEY_SHARING_ENDED_BY, null) else null,
        )
    }

    companion object {
        private const val PREFS = "sharing"
        private const val DELAY_OFF = -1
        private const val KEY_APP_MODE = "app_mode"
        private const val KEY_RELAY_URL = "follower_relay_url"
        private const val KEY_CHANNEL_ID = "follower_channel_id"
        private const val KEY_READ_TOKEN = "follower_read_token"
        private const val KEY_ENCRYPTION_KEY = "follower_encryption_key"
        private const val KEY_PERSON_NAME = "follower_person_name"
        private const val KEY_PATIENT_PHONE = "follower_patient_phone"
        private const val KEY_LAST_SEQ = "follower_last_seq"
        private const val KEY_LAST_SUCCESS_AT = "follower_last_success_at"
        private const val KEY_LAST_ERROR = "follower_last_error"
        private const val KEY_SHARING_ENDED_BY = "follower_sharing_ended_by"
        private const val KEY_MISSES = "follower_misses"
        private const val KEY_NET_FAILURES = "follower_net_failures"
        private const val KEY_SIGNAL_WARN_AT = "follower_signal_warn_at"
        private const val KEY_PAIRED_AT = "follower_paired_at"
        private const val KEY_CACHED_SNAPSHOT = "follower_cached_snapshot"
        private const val KEY_DISMISSED_ALERTS = "follower_dismissed_alerts"
        private const val KEY_DELAY_URGENT_LOW = "follower_delay_urgent_low"
        private const val KEY_DELAY_LOW = "follower_delay_low"
        private const val KEY_DELAY_VERY_HIGH = "follower_delay_very_high"
        private const val KEY_DELAY_STUCK_HIGH = "follower_delay_stuck_high"
    }
}
