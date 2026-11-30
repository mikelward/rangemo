package app.rangemo

import app.rangemo.core.FollowInvite
import app.rangemo.core.ReplayGuard
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SharedSnapshotCodec
import app.rangemo.core.SharingCrypto
import app.rangemo.core.RangemoLog
import app.rangemo.core.SyncFetchResult
import app.rangemo.core.SyncPublishResult
import app.rangemo.core.SyncSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException

/**
 * HTTP client for the Rangemo E2EE relay (`docs/SHARING.md` §3).
 *
 * Uses `HttpURLConnection` directly (zero extra HTTP dependencies), disables
 * automatic redirects so bearer tokens can never leak cross-origin, enforces
 * HTTPS in release builds, and redacts all secrets from [RangemoLog].
 */
class E2eeRelayClient(
    relayUrl: String,
    private val channelId: String,
    encryptionKey: ByteArray,
    private val writeToken: String? = null,
    private val readTokens: List<String> = emptyList(),
    private val readToken: String? = null,
    allowHttpLocalhost: Boolean = false,
) : app.rangemo.core.SyncPublisher, SyncSource {
    private val baseUrl = FollowInvite.validateRelayUrl(relayUrl, allowHttpLocalhost)
    private val keyBytes = encryptionKey.copyOf()
    private val redactedChannel = if (channelId.length <= 6) "…" else "${channelId.take(6)}…"

    /** Detailed publish outcome including server sequence on HTTP 409 conflict. */
    sealed interface PublishOutcome {
        data object Ok : PublishOutcome
        data class Conflict(val serverSeq: Long?) : PublishOutcome
        data class Failed(val reason: String, val retryable: Boolean) : PublishOutcome
    }

    override fun publish(snapshot: SharedSnapshot): SyncPublishResult = when (val outcome = publishDetailed(snapshot)) {
        PublishOutcome.Ok -> SyncPublishResult.Ok
        is PublishOutcome.Conflict -> SyncPublishResult.Failed("Sequence conflict", retryable = false)
        is PublishOutcome.Failed -> SyncPublishResult.Failed(outcome.reason, outcome.retryable)
    }

    fun publishDetailed(snapshot: SharedSnapshot): PublishOutcome {
        val token = writeToken ?: return PublishOutcome.Failed("Missing write token", retryable = false)
        val ciphertext = try {
            val gzipped = SharedSnapshotCodec.encode(snapshot)
            SharingCrypto.encrypt(gzipped, keyBytes, channelId, snapshot.seq)
        } catch (e: Exception) {
            RangemoLog.failure(e, "sharing: failed to encrypt snapshot seq %s for %s", snapshot.seq, redactedChannel)
            return PublishOutcome.Failed("Couldn't encrypt snapshot", retryable = false)
        }
        if (ciphertext.size > MAX_BODY_BYTES) {
            RangemoLog.warning("sharing: snapshot seq %s too large (%s bytes) for %s", snapshot.seq, ciphertext.size, redactedChannel)
            return PublishOutcome.Failed("Snapshot too large for relay", retryable = false)
        }
        val readHashes = readTokens.map(SharingCrypto::sha256Hex).joinToString(",")
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection("PUT")
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setRequestProperty("X-Rangemo-Seq", snapshot.seq.toString())
            if (readHashes.isNotEmpty()) {
                conn.setRequestProperty("X-Rangemo-Read-Tokens", readHashes)
            }
            conn.setFixedLengthStreamingMode(ciphertext.size)
            conn.outputStream.use { it.write(ciphertext) }
            val code = conn.responseCode
            when (code) {
                200, 204 -> {
                    RangemoLog.event("sharing: uploaded seq %s to %s (HTTP %s)", snapshot.seq, redactedChannel, code)
                    PublishOutcome.Ok
                }
                409 -> {
                    val serverSeq = conn.getHeaderField("X-Rangemo-Seq")?.trim()?.toLongOrNull()
                    RangemoLog.warning("sharing: seq %s conflict on %s (server seq %s)", snapshot.seq, redactedChannel, serverSeq)
                    PublishOutcome.Conflict(serverSeq)
                }
                401, 403 -> {
                    RangemoLog.warning("sharing: relay rejected write token for %s (HTTP %s)", redactedChannel, code)
                    PublishOutcome.Failed("Relay rejected credentials (HTTP $code)", retryable = false)
                }
                413 -> {
                    RangemoLog.warning("sharing: relay rejected oversized snapshot for %s (HTTP 413)", redactedChannel)
                    PublishOutcome.Failed("Snapshot too large (HTTP 413)", retryable = false)
                }
                in 300..399 -> {
                    RangemoLog.warning("sharing: relay redirected PUT for %s (HTTP %s); refusing", redactedChannel, code)
                    PublishOutcome.Failed("Relay redirected request (HTTP $code)", retryable = false)
                }
                else -> {
                    RangemoLog.warning("sharing: relay upload failed for %s (HTTP %s)", redactedChannel, code)
                    PublishOutcome.Failed("Relay error (HTTP $code)", retryable = code >= 500 || code == 429)
                }
            }
        } catch (e: IOException) {
            RangemoLog.failure(e, "sharing: network error uploading seq %s to %s", snapshot.seq, redactedChannel)
            PublishOutcome.Failed("Couldn't reach relay", retryable = true)
        } finally {
            conn?.disconnect()
        }
    }

    override fun fetch(lastSeq: Long?): SyncFetchResult {
        val token = readToken ?: return SyncFetchResult.Failed("Missing read token", retryable = false)
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection("GET")
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (lastSeq != null && lastSeq > 0L) {
                conn.setRequestProperty("If-None-Match", "\"$lastSeq\"")
            }
            val code = conn.responseCode
            when (code) {
                304 -> {
                    RangemoLog.verbose("sharing: channel %s unchanged at seq %s", redactedChannel, lastSeq)
                    SyncFetchResult.Unchanged
                }
                200 -> {
                    val seq = conn.getHeaderField("X-Rangemo-Seq")?.trim()?.toLongOrNull()
                    if (seq == null || seq <= 0L) {
                        RangemoLog.warning("sharing: relay returned invalid X-Rangemo-Seq for %s", redactedChannel)
                        return SyncFetchResult.Failed("Invalid relay response", retryable = true)
                    }
                    if (!ReplayGuard.accept(seq, lastSeq)) {
                        RangemoLog.event("sharing: ignoring non-newer seq %s (last %s) for %s", seq, lastSeq, redactedChannel)
                        return SyncFetchResult.Unchanged
                    }
                    val body = readBounded(conn.inputStream, MAX_BODY_BYTES)
                        ?: return SyncFetchResult.Failed("Relay payload too large", retryable = false)
                    val gzipped = SharingCrypto.decrypt(body, keyBytes, channelId, seq)
                    val snapshot = SharedSnapshotCodec.decode(gzipped)
                    if (snapshot.seq != seq) {
                        RangemoLog.warning("sharing: snapshot seq %s disagrees with header %s for %s", snapshot.seq, seq, redactedChannel)
                        return SyncFetchResult.Failed("Snapshot integrity mismatch", retryable = false)
                    }
                    RangemoLog.event("sharing: fetched seq %s from %s (%s readings)", seq, redactedChannel, snapshot.readings.size)
                    SyncFetchResult.Updated(snapshot)
                }
                404 -> {
                    RangemoLog.warning("sharing: channel %s not found or expired (HTTP 404)", redactedChannel)
                    SyncFetchResult.Failed("Channel not found or expired", retryable = false)
                }
                410 -> {
                    RangemoLog.event("sharing: channel %s was revoked by its owner (HTTP 410)", redactedChannel)
                    SyncFetchResult.Revoked
                }
                401, 403 -> {
                    RangemoLog.warning("sharing: relay rejected read token for %s (HTTP %s)", redactedChannel, code)
                    SyncFetchResult.Failed("Invite revoked or invalid (HTTP $code)", retryable = false)
                }
                in 300..399 -> {
                    RangemoLog.warning("sharing: relay redirected GET for %s (HTTP %s); refusing", redactedChannel, code)
                    SyncFetchResult.Failed("Relay redirected request (HTTP $code)", retryable = false)
                }
                else -> {
                    RangemoLog.warning("sharing: relay fetch failed for %s (HTTP %s)", redactedChannel, code)
                    SyncFetchResult.Failed("Relay error (HTTP $code)", retryable = code >= 500 || code == 429)
                }
            }
        } catch (e: GeneralSecurityException) {
            RangemoLog.failure(e, "sharing: couldn't decrypt snapshot from %s", redactedChannel)
            SyncFetchResult.Failed("Couldn't decrypt snapshot", retryable = false)
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "sharing: couldn't decode snapshot from %s", redactedChannel)
            SyncFetchResult.Failed("Couldn't read snapshot", retryable = false)
        } catch (e: IOException) {
            RangemoLog.failure(e, "sharing: network error fetching from %s", redactedChannel)
            SyncFetchResult.Failed("Couldn't reach relay", retryable = true)
        } finally {
            conn?.disconnect()
        }
    }

    fun deleteChannel(): SyncPublishResult {
        val token = writeToken ?: return SyncPublishResult.Failed("Missing write token", retryable = false)
        var conn: HttpURLConnection? = null
        return try {
            conn = openConnection("DELETE")
            conn.setRequestProperty("Authorization", "Bearer $token")
            val code = conn.responseCode
            when (code) {
                200, 204, 404 -> {
                    RangemoLog.event("sharing: revoked channel %s (HTTP %s)", redactedChannel, code)
                    SyncPublishResult.Ok
                }
                401, 403 -> {
                    RangemoLog.warning("sharing: relay rejected DELETE for %s (HTTP %s)", redactedChannel, code)
                    SyncPublishResult.Failed("Relay rejected credentials (HTTP $code)", retryable = false)
                }
                in 300..399 -> {
                    RangemoLog.warning("sharing: relay redirected DELETE for %s (HTTP %s); refusing", redactedChannel, code)
                    SyncPublishResult.Failed("Relay redirected request (HTTP $code)", retryable = false)
                }
                else -> {
                    RangemoLog.warning("sharing: relay DELETE failed for %s (HTTP %s)", redactedChannel, code)
                    SyncPublishResult.Failed("Relay error (HTTP $code)", retryable = code >= 500 || code == 429)
                }
            }
        } catch (e: IOException) {
            RangemoLog.failure(e, "sharing: network error deleting %s", redactedChannel)
            SyncPublishResult.Failed("Couldn't reach relay", retryable = true)
        } finally {
            conn?.disconnect()
        }
    }

    private fun openConnection(method: String): HttpURLConnection {
        val url = URL("$baseUrl/v1/channels/$channelId")
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = CONNECT_TIMEOUT_MILLIS
            readTimeout = READ_TIMEOUT_MILLIS
        }
    }

    companion object {
        const val MAX_BODY_BYTES = 32 * 1024
        private const val CONNECT_TIMEOUT_MILLIS = 10_000
        private const val READ_TIMEOUT_MILLIS = 15_000

        private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? = stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }
}
