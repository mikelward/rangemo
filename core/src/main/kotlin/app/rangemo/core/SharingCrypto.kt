package app.rangemo.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for follower sharing (`docs/SHARING.md` §3).
 *
 * Uses AES-256-GCM with a fresh random 96-bit IV per upload and binds the
 * ciphertext to the protocol version, channel ID, and monotonic sequence number
 * via Associated Authenticated Data (AAD), so the relay cannot substitute
 * ciphertexts across channels or silently roll back an older snapshot.
 */
object SharingCrypto {
    const val FORMAT_VERSION: Byte = 1
    const val KEY_BYTES = 32
    const val IV_BYTES = 12
    const val TAG_BYTES = 16
    const val TAG_BITS = TAG_BYTES * 8
    const val CHANNEL_ID_BYTES = 16
    const val TOKEN_BYTES = 32

    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()
    private val urlDecoder = Base64.getUrlDecoder()

    fun generateKey(random: SecureRandom = SecureRandom()): ByteArray =
        ByteArray(KEY_BYTES).also(random::nextBytes)

    fun generateChannelId(random: SecureRandom = SecureRandom()): String =
        urlEncoder.encodeToString(ByteArray(CHANNEL_ID_BYTES).also(random::nextBytes))

    fun generateToken(random: SecureRandom = SecureRandom()): String =
        urlEncoder.encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    fun encodeKey(key: ByteArray): String {
        require(key.size == KEY_BYTES) { "Encryption key must be $KEY_BYTES bytes" }
        return urlEncoder.encodeToString(key)
    }

    fun decodeKey(encoded: String): ByteArray {
        val raw = urlDecoder.decode(encoded.trim())
        require(raw.size == KEY_BYTES) { "Encryption key must decode to $KEY_BYTES bytes" }
        return raw
    }

    /** Lowercase hex SHA-256, matching how the relay stores bearer token hashes. */
    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Encrypts [plaintext] into `[version=1][12-byte IV][ciphertext + 16-byte GCM tag]`
     * authenticated with AAD `v1|<channelId>|<seq>`.
     */
    fun encrypt(
        plaintext: ByteArray,
        key: ByteArray,
        channelId: String,
        seq: Long,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        require(key.size == KEY_BYTES) { "Encryption key must be $KEY_BYTES bytes" }
        require(channelId.isNotBlank()) { "Channel ID must not be blank" }
        require(seq > 0) { "Sequence number must be positive" }

        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(channelId, seq))
        val ciphertext = cipher.doFinal(plaintext)

        val out = ByteArray(1 + IV_BYTES + ciphertext.size)
        out[0] = FORMAT_VERSION
        System.arraycopy(iv, 0, out, 1, IV_BYTES)
        System.arraycopy(ciphertext, 0, out, 1 + IV_BYTES, ciphertext.size)
        return out
    }

    /**
     * Decrypts an [envelope] created by [encrypt], verifying the format version,
     * authentication tag, and AAD `v1|<channelId>|<seq>`.
     */
    fun decrypt(
        envelope: ByteArray,
        key: ByteArray,
        channelId: String,
        seq: Long,
    ): ByteArray {
        require(key.size == KEY_BYTES) { "Encryption key must be $KEY_BYTES bytes" }
        require(channelId.isNotBlank()) { "Channel ID must not be blank" }
        require(seq > 0) { "Sequence number must be positive" }
        require(envelope.size >= 1 + IV_BYTES + TAG_BYTES) { "Ciphertext envelope is too short" }
        require(envelope[0] == FORMAT_VERSION) { "Unsupported envelope version: ${envelope[0]}" }

        val iv = envelope.copyOfRange(1, 1 + IV_BYTES)
        val ciphertext = envelope.copyOfRange(1 + IV_BYTES, envelope.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad(channelId, seq))
        return cipher.doFinal(ciphertext)
    }

    private fun aad(channelId: String, seq: Long): ByteArray =
        "v1|$channelId|$seq".toByteArray(Charsets.UTF_8)
}
