package app.rangemo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.rangemo.core.ActiveAlertState
import app.rangemo.core.CorrectiveAction
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.FollowInvite
import app.rangemo.core.SharingCrypto
import app.rangemo.core.RangemoLog
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Wraps and unwraps sharing secrets at rest (Android Keystore in production). */
interface SecretProtector {
    fun wrap(plaintext: ByteArray): String
    fun unwrap(wrapped: String): ByteArray
}

/**
 * Wraps secrets with an AES-256-GCM key held in `AndroidKeyStore`.
 * Format: `base64([12-byte IV][ciphertext + 16-byte GCM tag])`.
 */
class KeystoreSecretProtector(
    private val alias: String = DEFAULT_ALIAS,
) : SecretProtector {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun wrap(plaintext: ByteArray): String = wrapWithKey(key(), plaintext, generateIv = false)

    override fun unwrap(wrapped: String): ByteArray = unwrapWithKey(key(), wrapped)

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "rangemo_sharing_master_v1"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        internal fun wrapWithKey(key: SecretKey, plaintext: ByteArray, generateIv: Boolean): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            if (generateIv) {
                val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            } else {
                // AndroidKeyStore requires provider-generated IVs when randomized encryption is enabled.
                cipher.init(Cipher.ENCRYPT_MODE, key)
            }
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            return Base64.getEncoder().encodeToString(combined)
        }

        internal fun unwrapWithKey(key: SecretKey, wrapped: String): ByteArray {
            val raw = Base64.getDecoder().decode(wrapped)
            require(raw.size > IV_BYTES + 16) { "Wrapped secret is truncated" }
            val iv = raw.copyOfRange(0, IV_BYTES)
            val ciphertext = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }
    }
}

/** In-memory AES-256-GCM protector for Robolectric JVM unit tests where AndroidKeyStore is unavailable. */
internal class InMemorySecretProtector(
    keyBytes: ByteArray = SharingCrypto.generateKey(),
) : SecretProtector {
    private val key: SecretKey = SecretKeySpec(keyBytes.copyOf(), "AES")

    override fun wrap(plaintext: ByteArray): String = KeystoreSecretProtector.wrapWithKey(key, plaintext, generateIv = true)

    override fun unwrap(wrapped: String): ByteArray = KeystoreSecretProtector.unwrapWithKey(key, wrapped)
}

/** Stored Primary sharing configuration (secrets stay redacted in [toString]). */
class PrimarySharingConfig(
    val enabled: Boolean,
    val paused: Boolean,
    val relayUrl: String,
    val channelId: String,
    val writeToken: String,
    val readToken: String,
    encryptionKey: ByteArray,
    val seq: Long,
    val familyPhone: String = "",
    val lastUploadAt: Long? = null,
    val lastError: String? = null,
    val consecutiveFailures: Int = 0,
) {
    private val keyBytes: ByteArray = encryptionKey.copyOf()
    val encryptionKey: ByteArray get() = keyBytes.copyOf()

    val redactedChannelId: String
        get() = if (channelId.length <= 6) "…" else "${channelId.take(6)}…"

    fun toInvite(): FollowInvite = FollowInvite(
        relayUrl = relayUrl,
        channelId = channelId,
        readToken = readToken,
        encryptionKey = keyBytes,
    )

    override fun toString(): String =
        "PrimarySharingConfig(enabled=$enabled, paused=$paused, channel=$redactedChannelId, seq=$seq, failures=$consecutiveFailures)"
}

/** Persisted revocation credentials retained until the relay confirms `DELETE` succeeds. */
class PendingRevocation(
    val relayUrl: String,
    val channelId: String,
    val writeToken: String,
    val lastError: String? = null,
) {
    val redactedChannelId: String
        get() = if (channelId.length <= 6) "…" else "${channelId.take(6)}…"

    override fun toString(): String =
        "PendingRevocation(channel=$redactedChannelId, error=$lastError)"
}

/** Non-secret projection of Primary sharing state for UI screens. */
data class PrimarySharingUiState(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val relayUrl: String = "",
    val inviteUri: String? = null,
    val familyPhone: String = "",
    val lastUploadAt: Long? = null,
    val lastError: String? = null,
    val consecutiveFailures: Int = 0,
    val revokingPending: Boolean = false,
    val revocationError: String? = null,
) {
    val active: Boolean get() = enabled && !paused
    val failing: Boolean get() = active && consecutiveFailures >= FAILURE_WARNING_THRESHOLD

    fun summary(): String = when {
        enabled && paused -> "Paused"
        enabled && failing -> "On · can't reach relay"
        enabled -> "On"
        revokingPending -> "Off · revoke pending"
        else -> "Off"
    }

    companion object {
        /** Warn on the home screen after 3 consecutive failed uploads (~15 min). */
        const val FAILURE_WARNING_THRESHOLD = 3
    }
}

/**
 * Persists Primary sharing credentials (Keystore-wrapped) and status on device only.
 * `android:allowBackup="false"` keeps these preferences out of cloud backups.
 */
class SharingStore(
    context: Context,
    private val protector: SecretProtector,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun loadPrimary(): PrimarySharingConfig? {
        if (!prefs.getBoolean(KEY_ENABLED, false)) return null
        val relayUrl = prefs.getString(KEY_RELAY_URL, null) ?: return null
        val channelId = prefs.getString(KEY_CHANNEL_ID, null) ?: return null
        val wrappedWrite = prefs.getString(KEY_WRITE_TOKEN, null) ?: return null
        val wrappedRead = prefs.getString(KEY_READ_TOKEN, null) ?: return null
        val wrappedKey = prefs.getString(KEY_ENCRYPTION_KEY, null) ?: return null
        return try {
            val writeToken = protector.unwrap(wrappedWrite).toString(Charsets.UTF_8)
            val readToken = protector.unwrap(wrappedRead).toString(Charsets.UTF_8)
            val encKey = protector.unwrap(wrappedKey)
            PrimarySharingConfig(
                enabled = true,
                paused = prefs.getBoolean(KEY_PAUSED, false),
                relayUrl = relayUrl,
                channelId = channelId,
                writeToken = writeToken,
                readToken = readToken,
                encryptionKey = encKey,
                seq = prefs.getLong(KEY_SEQ, 0L),
                familyPhone = prefs.getString(KEY_FAMILY_PHONE, "").orEmpty(),
                lastUploadAt = prefs.getLong(KEY_LAST_UPLOAD_AT, 0L).takeIf { it > 0L },
                lastError = prefs.getString(KEY_LAST_ERROR, null),
                consecutiveFailures = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0),
            )
        } catch (e: GeneralSecurityException) {
            RangemoLog.failure(e, "sharing: couldn't unwrap stored credentials")
            null
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "sharing: stored credentials are malformed")
            null
        }
    }

    @Synchronized
    fun familyPhone(): String = prefs.getString(KEY_FAMILY_PHONE, "").orEmpty()

    @Synchronized
    fun savedRelayUrl(): String = prefs.getString(KEY_RELAY_URL, "").orEmpty()

    @Synchronized
    fun saveFamilyPhone(phone: String) {
        prefs.edit().putString(KEY_FAMILY_PHONE, phone.trim()).apply()
    }

    @Synchronized
    fun createPrimary(
        relayUrl: String,
        familyPhone: String,
        channelId: String = SharingCrypto.generateChannelId(),
        writeToken: String = SharingCrypto.generateToken(),
        readToken: String = SharingCrypto.generateToken(),
        encryptionKey: ByteArray = SharingCrypto.generateKey(),
    ): PrimarySharingConfig {
        val wrappedWrite = protector.wrap(writeToken.toByteArray(Charsets.UTF_8))
        val wrappedRead = protector.wrap(readToken.toByteArray(Charsets.UTF_8))
        val wrappedKey = protector.wrap(encryptionKey)
        val cleanPhone = familyPhone.trim()
        prefs.edit()
            .putBoolean(KEY_ENABLED, true)
            .putBoolean(KEY_PAUSED, false)
            .putString(KEY_RELAY_URL, relayUrl)
            .putString(KEY_CHANNEL_ID, channelId)
            .putString(KEY_WRITE_TOKEN, wrappedWrite)
            .putString(KEY_READ_TOKEN, wrappedRead)
            .putString(KEY_ENCRYPTION_KEY, wrappedKey)
            .putLong(KEY_SEQ, 0L)
            .putString(KEY_FAMILY_PHONE, cleanPhone)
            .remove(KEY_LAST_UPLOAD_AT)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_CONSECUTIVE_FAILURES, 0)
            .apply()
        return PrimarySharingConfig(
            enabled = true,
            paused = false,
            relayUrl = relayUrl,
            channelId = channelId,
            writeToken = writeToken,
            readToken = readToken,
            encryptionKey = encryptionKey,
            seq = 0L,
            familyPhone = cleanPhone,
        )
    }

    @Synchronized
    fun setPaused(paused: Boolean) {
        prefs.edit().putBoolean(KEY_PAUSED, paused).apply()
    }

    @Synchronized
    fun nextSeq(minimumNext: Long = 1L): Long {
        val current = prefs.getLong(KEY_SEQ, 0L)
        val next = maxOf(current + 1L, minimumNext)
        prefs.edit().putLong(KEY_SEQ, next).apply()
        return next
    }

    @Synchronized
    fun recordUploadSuccess(at: Long) {
        prefs.edit()
            .putLong(KEY_LAST_UPLOAD_AT, at)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_CONSECUTIVE_FAILURES, 0)
            .apply()
    }

    @Synchronized
    fun recordUploadFailure(reason: String) {
        val failures = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0) + 1
        prefs.edit()
            .putString(KEY_LAST_ERROR, reason)
            .putInt(KEY_CONSECUTIVE_FAILURES, failures)
            .apply()
    }

    /** Wipes channel credentials while preserving the configured relay URL and family phone for convenience. */
    @Synchronized
    fun clearPrimary() {
        prefs.edit()
            .putBoolean(KEY_ENABLED, false)
            .putBoolean(KEY_PAUSED, false)
            .remove(KEY_CHANNEL_ID)
            .remove(KEY_WRITE_TOKEN)
            .remove(KEY_READ_TOKEN)
            .remove(KEY_ENCRYPTION_KEY)
            .remove(KEY_SEQ)
            .remove(KEY_LAST_UPLOAD_AT)
            .remove(KEY_LAST_ERROR)
            .putInt(KEY_CONSECUTIVE_FAILURES, 0)
            .apply()
    }

    @Synchronized
    fun addPendingRevocation(
        relayUrl: String,
        channelId: String,
        writeToken: String,
        lastError: String? = null,
    ) {
        val wrappedWrite = try {
            protector.wrap(writeToken.toByteArray(Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            RangemoLog.failure(e, "sharing: couldn't wrap pending revocation token")
            return
        }
        val ids = prefs.getStringSet(KEY_PENDING_REVOKE_IDS, emptySet()).orEmpty().toMutableSet()
        ids.add(channelId)
        val editor = prefs.edit()
            .putStringSet(KEY_PENDING_REVOKE_IDS, ids)
            .putString(pendingUrlKey(channelId), relayUrl)
            .putString(pendingTokenKey(channelId), wrappedWrite)
        if (lastError == null) {
            editor.remove(pendingErrorKey(channelId))
        } else {
            editor.putString(pendingErrorKey(channelId), lastError)
        }
        editor.apply()
    }

    @Synchronized
    fun loadPendingRevocations(): List<PendingRevocation> {
        val ids = prefs.getStringSet(KEY_PENDING_REVOKE_IDS, emptySet()).orEmpty()
        return ids.sorted().mapNotNull { channelId ->
            val relayUrl = prefs.getString(pendingUrlKey(channelId), null) ?: return@mapNotNull null
            val wrappedWrite = prefs.getString(pendingTokenKey(channelId), null) ?: return@mapNotNull null
            try {
                val writeToken = protector.unwrap(wrappedWrite).toString(Charsets.UTF_8)
                PendingRevocation(
                    relayUrl = relayUrl,
                    channelId = channelId,
                    writeToken = writeToken,
                    lastError = prefs.getString(pendingErrorKey(channelId), null),
                )
            } catch (e: GeneralSecurityException) {
                RangemoLog.failure(e, "sharing: couldn't unwrap pending revocation token")
                null
            } catch (e: IllegalArgumentException) {
                RangemoLog.failure(e, "sharing: pending revocation token is malformed")
                null
            }
        }
    }

    @Synchronized
    fun updatePendingRevocationError(channelId: String, reason: String) {
        val ids = prefs.getStringSet(KEY_PENDING_REVOKE_IDS, emptySet()).orEmpty()
        if (channelId !in ids) return
        prefs.edit().putString(pendingErrorKey(channelId), reason).apply()
    }

    @Synchronized
    fun clearPendingRevocation(channelId: String) {
        val ids = prefs.getStringSet(KEY_PENDING_REVOKE_IDS, emptySet()).orEmpty().toMutableSet()
        ids.remove(channelId)
        val editor = prefs.edit()
            .remove(pendingUrlKey(channelId))
            .remove(pendingTokenKey(channelId))
            .remove(pendingErrorKey(channelId))
        if (ids.isEmpty()) {
            editor.remove(KEY_PENDING_REVOKE_IDS)
        } else {
            editor.putStringSet(KEY_PENDING_REVOKE_IDS, ids)
        }
        editor.apply()
    }

    @Synchronized
    fun uiState(): PrimarySharingUiState {
        val config = loadPrimary()
        val pendingRevocations = loadPendingRevocations()
        val pendingError = pendingRevocations.firstNotNullOfOrNull { it.lastError }
        return if (config == null) {
            PrimarySharingUiState(
                enabled = false,
                relayUrl = savedRelayUrl(),
                familyPhone = familyPhone(),
                revokingPending = pendingRevocations.isNotEmpty(),
                revocationError = pendingError,
            )
        } else {
            PrimarySharingUiState(
                enabled = true,
                paused = config.paused,
                relayUrl = config.relayUrl,
                inviteUri = config.toInvite().toUri(),
                familyPhone = config.familyPhone,
                lastUploadAt = config.lastUploadAt,
                lastError = config.lastError,
                consecutiveFailures = config.consecutiveFailures,
                revokingPending = pendingRevocations.isNotEmpty(),
                revocationError = pendingError,
            )
        }
    }

    companion object {
        private const val PREFS = "sharing"
        private const val KEY_ENABLED = "primary_enabled"
        private const val KEY_PAUSED = "primary_paused"
        private const val KEY_RELAY_URL = "primary_relay_url"
        private const val KEY_CHANNEL_ID = "primary_channel_id"
        private const val KEY_WRITE_TOKEN = "primary_write_token"
        private const val KEY_READ_TOKEN = "primary_read_token"
        private const val KEY_ENCRYPTION_KEY = "primary_encryption_key"
        private const val KEY_SEQ = "primary_seq"
        private const val KEY_FAMILY_PHONE = "family_phone"
        private const val KEY_LAST_UPLOAD_AT = "primary_last_upload_at"
        private const val KEY_LAST_ERROR = "primary_last_error"
        private const val KEY_CONSECUTIVE_FAILURES = "primary_consecutive_failures"
        private const val KEY_PENDING_REVOKE_IDS = "pending_revoke_ids"

        private fun pendingUrlKey(channelId: String) = "pending_revoke_${channelId}_url"
        private fun pendingTokenKey(channelId: String) = "pending_revoke_${channelId}_token"
        private fun pendingErrorKey(channelId: String) = "pending_revoke_${channelId}_error"
    }
}

/**
 * Tracks active unanswered alerts, corrective actions, and Help requests on Primary
 * so Follower escalation timers survive process restarts and are NEVER reset by
 * swiping/dismissing an alert (`docs/SHARING.md` §3, §6).
 */
class PrimaryAlertTracker(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun activeAlerts(): ActiveAlertState = ActiveAlertState(
        urgentLowSince = prefs.getLong(KEY_URGENT_LOW_SINCE, 0L).takeIf { it > 0L },
        lowSince = prefs.getLong(KEY_LOW_SINCE, 0L).takeIf { it > 0L },
        veryHighSince = prefs.getLong(KEY_VERY_HIGH_SINCE, 0L).takeIf { it > 0L },
        stuckHighSince = prefs.getLong(KEY_STUCK_HIGH_SINCE, 0L).takeIf { it > 0L },
    )

    @Synchronized
    fun lastAction(): CorrectiveAction? {
        val kindName = prefs.getString(KEY_LAST_ACTION_KIND, null) ?: return null
        val kind = CorrectiveActionKind.entries.firstOrNull { it.name == kindName } ?: return null
        val time = prefs.getLong(KEY_LAST_ACTION_TIME, 0L).takeIf { it > 0L } ?: return null
        return CorrectiveAction(kind, time)
    }

    @Synchronized
    fun helpRequestedAt(): Long? =
        prefs.getLong(KEY_HELP_REQUESTED_AT, 0L).takeIf { it > 0L }

    /** Records start of an unanswered alert if not already active. Returns true if changed. */
    @Synchronized
    fun markUrgentLowActive(at: Long): Boolean = setIfAbsent(KEY_URGENT_LOW_SINCE, at)

    @Synchronized
    fun clearUrgentLow(): Boolean = removeIfPresent(KEY_URGENT_LOW_SINCE)

    @Synchronized
    fun markLowActive(at: Long): Boolean = setIfAbsent(KEY_LOW_SINCE, at)

    @Synchronized
    fun clearLow(): Boolean = removeIfPresent(KEY_LOW_SINCE)

    @Synchronized
    fun markVeryHighActive(at: Long): Boolean = setIfAbsent(KEY_VERY_HIGH_SINCE, at)

    @Synchronized
    fun clearVeryHigh(): Boolean = removeIfPresent(KEY_VERY_HIGH_SINCE)

    @Synchronized
    fun markStuckHighActive(at: Long): Boolean = setIfAbsent(KEY_STUCK_HIGH_SINCE, at)

    @Synchronized
    fun clearStuckHigh(): Boolean = removeIfPresent(KEY_STUCK_HIGH_SINCE)

    /** Records a corrective action and clears matching unanswered alert timers. */
    @Synchronized
    fun recordCorrectiveAction(kind: CorrectiveActionKind, at: Long) {
        val editor = prefs.edit()
            .putString(KEY_LAST_ACTION_KIND, kind.name)
            .putLong(KEY_LAST_ACTION_TIME, at)
        when (kind) {
            CorrectiveActionKind.TREATED, CorrectiveActionKind.EASE_OFF -> {
                editor.remove(KEY_URGENT_LOW_SINCE).remove(KEY_LOW_SINCE)
            }
            CorrectiveActionKind.BOOST, CorrectiveActionKind.BOLUS -> {
                editor.remove(KEY_VERY_HIGH_SINCE).remove(KEY_STUCK_HIGH_SINCE)
            }
        }
        editor.apply()
    }

    @Synchronized
    fun recordHelpRequested(at: Long) {
        prefs.edit().putLong(KEY_HELP_REQUESTED_AT, at).apply()
    }

    @Synchronized
    fun clearHelpRequested(): Boolean = removeIfPresent(KEY_HELP_REQUESTED_AT)

    private fun setIfAbsent(key: String, at: Long): Boolean {
        if (prefs.getLong(key, 0L) > 0L) return false
        prefs.edit().putLong(key, at).apply()
        return true
    }

    private fun removeIfPresent(key: String): Boolean {
        if (!prefs.contains(key)) return false
        prefs.edit().remove(key).apply()
        return true
    }

    companion object {
        private const val PREFS = "primary_sharing_alerts"
        private const val KEY_URGENT_LOW_SINCE = "urgent_low_since"
        private const val KEY_LOW_SINCE = "low_since"
        private const val KEY_VERY_HIGH_SINCE = "very_high_since"
        private const val KEY_STUCK_HIGH_SINCE = "stuck_high_since"
        private const val KEY_LAST_ACTION_KIND = "last_action_kind"
        private const val KEY_LAST_ACTION_TIME = "last_action_time"
        private const val KEY_HELP_REQUESTED_AT = "help_requested_at"
    }
}
