package app.rangemo.core

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SharingTest {

    @Test fun `SharedSnapshotCodec round-trips full snapshot through GZIP and JSON`() {
        val snapshot = SharedSnapshot(
            seq = 12L,
            publishedAt = 1_700_000_000_000L,
            readings = listOf(
                Reading(1_699_999_400_000L, 4.2),
                Reading(1_699_999_700_000L, 2.2, Bound.BELOW),
                Reading(1_700_000_000_000L, 22.2, Bound.ABOVE),
            ),
            autoMode = "On \"test\"\nline\t\\ok",
            statusTime = 1_700_000_000_000L,
            activeMode = ActiveCamapsMode(CamapsMode.BOOST, 1_700_003_600_000L),
            treatments = listOf(1_699_998_000_000L, 1_699_999_900_000L),
            activeAlerts = ActiveAlertState(
                urgentLowSince = 1_699_999_700_000L,
                lowSince = 1_699_999_500_000L,
                veryHighSince = 1_699_990_000_000L,
                stuckHighSince = 1_699_980_000_000L,
            ),
            lastAction = CorrectiveAction(CorrectiveActionKind.TREATED, 1_699_999_900_000L),
            helpRequestedAt = 1_699_999_950_000L,
            events = listOf(
                HistoryEvent(1_699_999_700_000L, EventType.URGENT_LOW, EventSource.PRIMARY),
                HistoryEvent(1_699_999_800_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 42.5, bolusUnits = 3.6, detail = "Meal"),
            ),
        )

        val encoded = SharedSnapshotCodec.encode(snapshot)
        val decoded = SharedSnapshotCodec.decode(encoded)
        assertEquals(snapshot, decoded)
        assertEquals(snapshot.readings.last(), decoded.latest)
    }

    @Test fun `SharedSnapshotCodec skips unknown future event types and sources cleanly`() {
        val json = """
            {
              "v": 1,
              "seq": 4,
              "publishedAt": 1700000000000,
              "readings": [],
              "events": [
                { "t": 1700000000000, "k": "FUTURE_EVENT", "s": "PRIMARY" },
                { "t": 1700000001000, "k": "TREATED", "s": "FUTURE_SOURCE" },
                { "t": 1700000002000, "k": "TREATED" }
              ]
            }
        """.trimIndent()
        val parsed = SharedSnapshotCodec.decodeJson(json)
        assertEquals(listOf(HistoryEvent(1_700_000_002_000L, EventType.TREATED, EventSource.PRIMARY)), parsed.events)
    }

    @Test fun `SharedSnapshotCodec round-trips minimal snapshot with optional fields omitted`() {
        val minimal = SharedSnapshot(
            seq = 1L,
            publishedAt = 1_700_000_000_000L,
            readings = emptyList(),
        )
        val decoded = SharedSnapshotCodec.decode(SharedSnapshotCodec.encode(minimal))
        assertEquals(minimal, decoded)
        assertNull(decoded.latest)
        assertNull(decoded.autoMode)
        assertNull(decoded.activeMode)
        assertNull(decoded.lastAction)
        assertNull(decoded.helpRequestedAt)
        assertNull(decoded.pumpInfo)
    }

    @Test fun `SharedSnapshotCodec round-trips pumpInfo snapshot`() {
        val snap = SharedSnapshot(
            seq = 2L,
            publishedAt = 1_700_000_000_000L,
            readings = listOf(Reading(1_700_000_000_000L, 11.5)),
            pumpInfo = PumpInfoSnapshot(
                capturedAt = 1_699_999_940_000L,
                activeInsulinUnits = 1.65,
                infusionRateUnitsPerHour = 1.95,
                reservoirUnits = 126,
                batteryPercent = 60,
                lastBolusUnits = 4.40,
                lastBolusAgo = "3 h 9 min ago",
                pumpConnectMinutesAgo = 9,
                targetMmol = 5.8,
                insulinTodayUnits = 28.2,
                insulinYesterdayUnits = 42.6,
            ),
        )
        assertEquals(snap, SharedSnapshotCodec.decode(SharedSnapshotCodec.encode(snap)))
    }

    @Test fun `SharedSnapshotCodec handles whitespace, scientific numbers, null fields, and rejects bad input`() {
        val json = """
            {
              "v": 1,
              "seq": 3,
              "publishedAt": 1700000000000,
              "readings": [ { "t": 1700000000000, "m": 6.5e0, "b": null } ],
              "autoMode": "On\/ok\r"
            }
        """.trimIndent()
        val parsed = SharedSnapshotCodec.decodeJson(json)
        assertEquals(3L, parsed.seq)
        assertEquals(6.5, parsed.readings.single().mmol, 1e-6)
        assertNull(parsed.readings.single().bound)
        assertEquals("On/ok\r", parsed.autoMode)

        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":2,"seq":1,"publishedAt":1,"readings":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":0,"publishedAt":1,"readings":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[]} trailing""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":"bad","publishedAt":1,"readings":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":"nope"}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[123]}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[{"t":1,"m":"x"}]}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[],"autoMode":123}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[],"activeMode":{"mode":1,"endsAt":2}}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1,"publishedAt":1,"readings":[],"autoMode":"\x"}""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1""") }
        assertThrows(IllegalArgumentException::class.java) { SharedSnapshotCodec.decodeJson("""{"v":1,"seq":1}""") }
    }

    @Test fun `SharedSnapshotCodec rejects oversized gzip payloads`() {
        val huge = ByteArray(SharedSnapshotCodec.MAX_UNCOMPRESSED_BYTES + 1024) { ' '.code.toByte() }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(huge) }
        assertThrows(IllegalArgumentException::class.java) {
            SharedSnapshotCodec.decode(out.toByteArray())
        }
    }

    @Test fun `FollowInvite round-trips URI, validates HTTPS, and redacts secrets in toString`() {
        val key = SharingCrypto.generateKey()
        val channel = SharingCrypto.generateChannelId()
        val token = SharingCrypto.generateToken()
        val invite = FollowInvite("https://relay.example.com", channel, token, key)

        val uri = invite.toUri()
        assertTrue(uri.startsWith("rangemo://follow#"))
        val parsed = FollowInvite.parse(uri)
        assertEquals(invite, parsed)
        assertEquals(invite.hashCode(), parsed.hashCode())
        assertArrayEquals(key, parsed.encryptionKey)
        assertFalse(parsed.toString().contains(token))
        assertFalse(parsed.toString().contains(SharingCrypto.encodeKey(key)))
        assertTrue(parsed.redactedChannelId.endsWith("…"))

        val shortCh = FollowInvite("https://relay.example.com", "abc", token, key)
        assertEquals("…", shortCh.redactedChannelId)
        assertNotEquals(invite, shortCh)
        assertNotEquals(invite, "not-an-invite")

        // Localhost HTTP only allowed when explicitly enabled (debug/tests).
        val localUri = FollowInvite("http://127.0.0.1:8787/", channel, token, key).toUri()
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse(localUri) }
        assertEquals("http://127.0.0.1:8787", FollowInvite.parse(localUri, allowHttpLocalhost = true).relayUrl)

        // Reject cleartext remote HTTP and malformed invites.
        val badHttp = FollowInvite("http://relay.example.com", channel, token, key).toUri()
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse(badHttp, allowHttpLocalhost = true) }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse("https://relay.example.com#v=1") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse("rangemo://follow") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse("rangemo://follow#v=2&url=https://a.test&ch=1&rt=2&k=3") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse("rangemo://follow#badparam") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.validateRelayUrl("https:///no-host") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.validateRelayUrl("https://user@relay.example.com") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.validateRelayUrl("https://relay.example.com?a=1") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.validateRelayUrl("https://relay.example.com#frag") }
        assertThrows(IllegalArgumentException::class.java) { FollowInvite.validateRelayUrl("https://relay example") }
        val encodedKey = SharingCrypto.encodeKey(key)
        val spacedInvite = uri.replace("rangemo://follow#", "rangemo://follow #")
        val spaceErr = assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse(spacedInvite) }
        assertNull(spaceErr.cause)
        assertFalse(spaceErr.message.orEmpty().contains(token))
        assertFalse(spaceErr.message.orEmpty().contains(encodedKey))

        val badPctInvite = uri.replace("rt=$token", "rt=%ZZ$token")
        val pctErr = assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse(badPctInvite) }
        assertNull(pctErr.cause)
        assertFalse(pctErr.message.orEmpty().contains(token))

        val badKeyInvite = uri.replace("k=$encodedKey", "k=***$encodedKey")
        val keyErr = assertThrows(IllegalArgumentException::class.java) { FollowInvite.parse(badKeyInvite) }
        assertNull(keyErr.cause)
        assertFalse(keyErr.message.orEmpty().contains(encodedKey))
    }

    @Test fun `ReplayGuard accepts strictly increasing positive sequence numbers`() {
        assertTrue(ReplayGuard.accept(1L, null))
        assertTrue(ReplayGuard.accept(2L, 1L))
        assertFalse(ReplayGuard.accept(2L, 2L))
        assertFalse(ReplayGuard.accept(1L, 2L))
        assertFalse(ReplayGuard.accept(0L, null))
    }

    @Test fun `SyncPublisher and SyncSource functional interfaces work cleanly`() {
        val snap = SharedSnapshot(seq = 1L, publishedAt = 1000L, readings = emptyList())
        val publisher = SyncPublisher { SyncPublishResult.Ok }
        val source = SyncSource { last -> if (last == 1L) SyncFetchResult.Unchanged else SyncFetchResult.Updated(snap) }
        assertEquals(SyncPublishResult.Ok, publisher.publish(snap))
        assertEquals(SyncFetchResult.Updated(snap), source.fetch(null))
        assertEquals(SyncFetchResult.Unchanged, source.fetch(1L))
        val failPub = SyncPublishResult.Failed("timeout")
        val failFetch = SyncFetchResult.Failed("offline", retryable = false)
        assertTrue(failPub.retryable)
        assertFalse(failFetch.retryable)
    }

    @Test fun `SharedSnapshot encodes and decodes supplies`() {
        val sup = SupplyState(
            changedAt = mapOf(SupplyKind.SITE to 1000L, SupplyKind.INSULIN to 2000L, SupplyKind.SENSOR to 3000L),
            limitHours = mapOf(SupplyKind.SITE to 72),
        )
        val snap = SharedSnapshot(seq = 3L, publishedAt = 5000L, readings = emptyList(), supplies = sup)
        val decoded = SharedSnapshotCodec.decodeJson(SharedSnapshotCodec.encodeJson(snap))
        assertEquals(sup, decoded.supplies)
    }
}
