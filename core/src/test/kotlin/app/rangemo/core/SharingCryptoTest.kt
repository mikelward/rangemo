package app.rangemo.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SharingCryptoTest {

    @Test fun `encrypt and decrypt round-trips plaintext with matching channel and seq`() {
        val key = SharingCrypto.generateKey()
        val channelId = SharingCrypto.generateChannelId()
        val plaintext = """{"v":1,"seq":42,"readings":[]}""".toByteArray(Charsets.UTF_8)

        val envelope = SharingCrypto.encrypt(plaintext, key, channelId, seq = 42L)
        assertEquals(SharingCrypto.FORMAT_VERSION, envelope[0])
        val decrypted = SharingCrypto.decrypt(envelope, key, channelId, seq = 42L)
        assertArrayEquals(plaintext, decrypted)
    }

    @Test fun `encrypt uses a fresh random IV each time`() {
        val key = SharingCrypto.generateKey()
        val channelId = SharingCrypto.generateChannelId()
        val plaintext = "same payload".toByteArray()

        val e1 = SharingCrypto.encrypt(plaintext, key, channelId, seq = 1L)
        val e2 = SharingCrypto.encrypt(plaintext, key, channelId, seq = 1L)
        assertFalse(e1.contentEquals(e2))
        assertArrayEquals(plaintext, SharingCrypto.decrypt(e1, key, channelId, seq = 1L))
        assertArrayEquals(plaintext, SharingCrypto.decrypt(e2, key, channelId, seq = 1L))
    }

    @Test fun `decrypt rejects wrong key, wrong channel, wrong seq, and tampered ciphertext`() {
        val key = SharingCrypto.generateKey()
        val otherKey = SharingCrypto.generateKey()
        val channelId = SharingCrypto.generateChannelId()
        val envelope = SharingCrypto.encrypt("secret glucose".toByteArray(), key, channelId, seq = 7L)

        assertThrows(GeneralSecurityException::class.java) {
            SharingCrypto.decrypt(envelope, otherKey, channelId, seq = 7L)
        }
        assertThrows(GeneralSecurityException::class.java) {
            SharingCrypto.decrypt(envelope, key, "different-channel", seq = 7L)
        }
        assertThrows(GeneralSecurityException::class.java) {
            SharingCrypto.decrypt(envelope, key, channelId, seq = 6L)
        }
        val tampered = envelope.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(GeneralSecurityException::class.java) {
            SharingCrypto.decrypt(tampered, key, channelId, seq = 7L)
        }
    }

    @Test fun `key encoding, tokens, channel IDs, and sha256Hex behave as specified`() {
        val key = SharingCrypto.generateKey(SecureRandom())
        val encoded = SharingCrypto.encodeKey(key)
        assertFalse(encoded.contains("="))
        assertArrayEquals(key, SharingCrypto.decodeKey("  $encoded  "))

        val token = SharingCrypto.generateToken()
        assertTrue(token.length >= 43)
        assertNotEquals(token, SharingCrypto.generateToken())

        // Known SHA-256 test vector for "abc".
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SharingCrypto.sha256Hex("abc"),
        )
    }

    @Test fun `validation rejects invalid key sizes, versions, lengths, blank channel, and non-positive seq`() {
        val key = SharingCrypto.generateKey()
        val shortKey = ByteArray(16)
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.encodeKey(shortKey) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decodeKey("AAAA") }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.encrypt("x".toByteArray(), shortKey, "ch", 1L) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.encrypt("x".toByteArray(), key, " ", 1L) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.encrypt("x".toByteArray(), key, "ch", 0L) }

        val valid = SharingCrypto.encrypt("x".toByteArray(), key, "ch", 1L)
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decrypt(valid, shortKey, "ch", 1L) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decrypt(valid, key, "", 1L) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decrypt(valid, key, "ch", -1L) }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decrypt(ByteArray(10), key, "ch", 1L) }
        val badVersion = valid.copyOf().also { it[0] = 2 }
        assertThrows(IllegalArgumentException::class.java) { SharingCrypto.decrypt(badVersion, key, "ch", 1L) }
    }
}
