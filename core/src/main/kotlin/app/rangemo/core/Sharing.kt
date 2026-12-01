package app.rangemo.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Active unanswered alerts on the primary phone (`docs/SHARING.md` §3, §6).
 *
 * Each timestamp records when the alert started ringing without a corrective
 * action. Dismissing or swiping away an alert on the primary phone must NOT
 * clear these timestamps; only a corrective action or glucose recovery does.
 */
data class ActiveAlertState(
    val urgentLowSince: Long? = null,
    val lowSince: Long? = null,
    val veryHighSince: Long? = null,
    val stuckHighSince: Long? = null,
)

/** Corrective actions on the primary phone that cancel follower escalation. */
enum class CorrectiveActionKind {
    TREATED,
    EASE_OFF,
    BOOST,
    BOLUS,
}

data class CorrectiveAction(
    val kind: CorrectiveActionKind,
    val timeMillis: Long,
)

/**
 * Self-contained rolling snapshot published by the primary phone and read by
 * followers (`docs/SHARING.md` §3).
 */
data class SharedSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val seq: Long,
    val publishedAt: Long,
    val readings: List<Reading>,
    val autoMode: String? = null,
    val statusTime: Long? = null,
    val activeMode: ActiveCamapsMode? = null,
    val treatments: List<Long> = emptyList(),
    val activeAlerts: ActiveAlertState = ActiveAlertState(),
    val lastAction: CorrectiveAction? = null,
    val helpRequestedAt: Long? = null,
    val events: List<HistoryEvent> = emptyList(),
    val pumpInfo: PumpInfoSnapshot? = null,
    val supplies: SupplyState? = null,
) {
    init {
        require(schemaVersion == CURRENT_SCHEMA_VERSION) { "Unsupported snapshot schemaVersion: $schemaVersion" }
        require(seq > 0) { "Snapshot seq must be positive" }
    }

    val latest: Reading? get() = readings.maxByOrNull { it.timeMillis }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

sealed interface SyncPublishResult {
    data object Ok : SyncPublishResult
    data class Failed(val reason: String, val retryable: Boolean = true) : SyncPublishResult
}

sealed interface SyncFetchResult {
    data class Updated(val snapshot: SharedSnapshot) : SyncFetchResult
    data object Unchanged : SyncFetchResult
    /** The person stopped sharing (Stop & revoke): the follower deletes what it has of theirs. */
    data object Revoked : SyncFetchResult
    data class Failed(val reason: String, val retryable: Boolean = true) : SyncFetchResult
}

/** Transport-agnostic publisher (implemented by E2EE relay first, Nightscout later). */
fun interface SyncPublisher {
    fun publish(snapshot: SharedSnapshot): SyncPublishResult
}

/** Transport-agnostic follower source (implemented by E2EE relay first, Nightscout later). */
fun interface SyncSource {
    fun fetch(lastSeq: Long?): SyncFetchResult
}

/** Rejects rolled-back or duplicate snapshot sequence numbers. */
object ReplayGuard {
    fun accept(incomingSeq: Long, lastAcceptedSeq: Long?): Boolean =
        incomingSeq > 0 && (lastAcceptedSeq == null || incomingSeq > lastAcceptedSeq)
}

/**
 * Pairing payload shared from Primary to Follower via QR code or invite URI:
 * `rangemo://follow#v=1&url=<relayUrl>&ch=<channelId>&rt=<readToken>&k=<base64urlKey>`.
 *
 * Uses the URL fragment (`#`) so keys never appear in HTTP server logs.
 */
class FollowInvite(
    val relayUrl: String,
    val channelId: String,
    val readToken: String,
    encryptionKey: ByteArray,
) {
    private val keyBytes: ByteArray = encryptionKey.copyOf()

    init {
        require(channelId.isNotBlank()) { "Channel ID must not be blank" }
        require(readToken.isNotBlank()) { "Read token must not be blank" }
        require(keyBytes.size == SharingCrypto.KEY_BYTES) {
            "Encryption key must be ${SharingCrypto.KEY_BYTES} bytes"
        }
    }

    val encryptionKey: ByteArray get() = keyBytes.copyOf()

    /** Safe prefix for `RangemoLog` — never logs tokens or keys. */
    val redactedChannelId: String
        get() = if (channelId.length <= 6) "…" else "${channelId.take(6)}…"

    fun toUri(): String {
        val params = listOf(
            "v" to "1",
            "url" to relayUrl.trimEnd('/'),
            "ch" to channelId,
            "rt" to readToken,
            "k" to SharingCrypto.encodeKey(keyBytes),
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        return "$SCHEME://$HOST#$params"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FollowInvite) return false
        return relayUrl == other.relayUrl &&
            channelId == other.channelId &&
            readToken == other.readToken &&
            keyBytes.contentEquals(other.keyBytes)
    }

    override fun hashCode(): Int {
        var result = relayUrl.hashCode()
        result = 31 * result + channelId.hashCode()
        result = 31 * result + readToken.hashCode()
        result = 31 * result + keyBytes.contentHashCode()
        return result
    }

    override fun toString(): String =
        "FollowInvite(relayUrl=$relayUrl, channel=$redactedChannelId)"

    companion object {
        const val SCHEME = "rangemo"
        const val HOST = "follow"

        fun parse(uri: String, allowHttpLocalhost: Boolean = false): FollowInvite {
            val trimmed = uri.trim()
            val parsed = try {
                URI(trimmed)
            } catch (_: java.net.URISyntaxException) {
                // Never wrap URISyntaxException as cause: its message echoes the full invite URI including tokens/keys.
                throw IllegalArgumentException("Invalid invite URI")
            }
            require(parsed.scheme == SCHEME && parsed.host == HOST) {
                "Invite URI must start with $SCHEME://$HOST#"
            }
            val fragment = parsed.rawFragment
            require(!fragment.isNullOrBlank()) { "Invite URI is missing fragment parameters" }
            val params = mutableMapOf<String, String>()
            for (part in fragment.split('&')) {
                val eq = part.indexOf('=')
                require(eq > 0) { "Malformed invite parameter" }
                val key = try {
                    URLDecoder.decode(part.substring(0, eq), Charsets.UTF_8)
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("Malformed invite parameter")
                }
                val value = try {
                    URLDecoder.decode(part.substring(eq + 1), Charsets.UTF_8)
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("Malformed invite parameter")
                }
                params[key] = value
            }
            require(params["v"] == "1") { "Unsupported invite version" }
            val rawUrl = params["url"]?.trim()?.trimEnd('/') ?: throw IllegalArgumentException("Missing relay URL")
            validateRelayUrl(rawUrl, allowHttpLocalhost)
            val channelId = params["ch"]?.trim().orEmpty()
            val readToken = params["rt"]?.trim().orEmpty()
            val keyEncoded = params["k"]?.trim() ?: throw IllegalArgumentException("Missing encryption key")
            val decodedKey = try {
                SharingCrypto.decodeKey(keyEncoded)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid encryption key")
            }
            return FollowInvite(
                relayUrl = rawUrl,
                channelId = channelId,
                readToken = readToken,
                encryptionKey = decodedKey,
            )
        }

        fun validateRelayUrl(url: String, allowHttpLocalhost: Boolean = false): String {
            val trimmed = url.trim().trimEnd('/')
            val parsed = try {
                URI(trimmed)
            } catch (_: java.net.URISyntaxException) {
                throw IllegalArgumentException("Invalid relay URL")
            }
            val scheme = parsed.scheme?.lowercase()
            val host = parsed.host?.lowercase()
            require(!host.isNullOrBlank()) { "Relay URL must include a host" }
            require(parsed.userInfo == null && parsed.rawQuery == null && parsed.rawFragment == null) {
                "Relay URL must not include credentials, query parameters, or fragments"
            }
            val okScheme = scheme == "https" ||
                (allowHttpLocalhost && scheme == "http" && (host == "localhost" || host == "127.0.0.1"))
            require(okScheme) { "Relay URL must use HTTPS" }
            return trimmed
        }
    }
}

/**
 * Compact GZIP + JSON codec for [SharedSnapshot], written without third-party
 * serialization libraries so `:core` stays dependency-free and bounded against
 * decompression bombs.
 */
object SharedSnapshotCodec {
    const val MAX_UNCOMPRESSED_BYTES = 256 * 1024

    fun encode(snapshot: SharedSnapshot): ByteArray {
        val jsonBytes = encodeJson(snapshot).toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(jsonBytes) }
        return out.toByteArray()
    }

    fun decode(gzipped: ByteArray): SharedSnapshot {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        GZIPInputStream(ByteArrayInputStream(gzipped)).use { gzip ->
            var total = 0
            while (true) {
                val read = gzip.read(buf)
                if (read < 0) break
                total += read
                require(total <= MAX_UNCOMPRESSED_BYTES) {
                    "Snapshot exceeds max uncompressed size ($MAX_UNCOMPRESSED_BYTES bytes)"
                }
                out.write(buf, 0, read)
            }
        }
        return decodeJson(out.toString(Charsets.UTF_8))
    }

    fun encodeJson(s: SharedSnapshot): String {
        val sb = StringBuilder(512)
        sb.append('{')
        sb.append("\"v\":").append(s.schemaVersion)
        sb.append(",\"seq\":").append(s.seq)
        sb.append(",\"publishedAt\":").append(s.publishedAt)
        sb.append(",\"readings\":[")
        s.readings.forEachIndexed { idx, r ->
            if (idx > 0) sb.append(',')
            sb.append("{\"t\":").append(r.timeMillis).append(",\"m\":").append(r.mmol)
            r.bound?.let { sb.append(",\"b\":").append(quote(it.name)) }
            sb.append('}')
        }
        sb.append(']')
        s.autoMode?.let { sb.append(",\"autoMode\":").append(quote(it)) }
        s.statusTime?.let { sb.append(",\"statusTime\":").append(it) }
        s.activeMode?.let { m ->
            sb.append(",\"activeMode\":{\"mode\":").append(quote(m.mode.name))
                .append(",\"endsAt\":").append(m.endsAtMillis).append('}')
        }
        if (s.treatments.isNotEmpty()) {
            sb.append(",\"treatments\":[")
            s.treatments.forEachIndexed { idx, t ->
                if (idx > 0) sb.append(',')
                sb.append(t)
            }
            sb.append(']')
        }
        val a = s.activeAlerts
        if (a.urgentLowSince != null || a.lowSince != null || a.veryHighSince != null || a.stuckHighSince != null) {
            sb.append(",\"activeAlerts\":{")
            var first = true
            fun field(name: String, v: Long?) {
                if (v == null) return
                if (!first) sb.append(',')
                first = false
                sb.append(quote(name)).append(':').append(v)
            }
            field("urgentLowSince", a.urgentLowSince)
            field("lowSince", a.lowSince)
            field("veryHighSince", a.veryHighSince)
            field("stuckHighSince", a.stuckHighSince)
            sb.append('}')
        }
        s.lastAction?.let { act ->
            sb.append(",\"lastAction\":{\"kind\":").append(quote(act.kind.name))
                .append(",\"at\":").append(act.timeMillis).append('}')
        }
        s.helpRequestedAt?.let { sb.append(",\"helpRequestedAt\":").append(it) }
        if (s.events.isNotEmpty()) {
            sb.append(",\"events\":[")
            s.events.forEachIndexed { idx, e ->
                if (idx > 0) sb.append(',')
                sb.append("{\"t\":").append(e.timeMillis)
                    .append(",\"k\":").append(quote(e.type.name))
                if (e.source != EventSource.PRIMARY) {
                    sb.append(",\"s\":").append(quote(e.source.name))
                }
                e.carbsGrams?.let { sb.append(",\"c\":").append(it) }
                e.bolusUnits?.let { sb.append(",\"b\":").append(it) }
                e.detail?.let { sb.append(",\"d\":").append(quote(it)) }
                sb.append('}')
            }
            sb.append(']')
        }
        s.pumpInfo?.let { p ->
            sb.append(",\"pumpInfo\":{\"t\":").append(p.capturedAt)
            p.activeInsulinUnits?.let { sb.append(",\"iob\":").append(it) }
            p.infusionRateUnitsPerHour?.let { sb.append(",\"rate\":").append(it) }
            p.reservoirUnits?.let { sb.append(",\"res\":").append(it) }
            p.batteryPercent?.let { sb.append(",\"bat\":").append(it) }
            p.lastBolusUnits?.let { sb.append(",\"bolus\":").append(it) }
            p.lastBolusAgo?.let { sb.append(",\"bolusAgo\":").append(quote(it)) }
            p.lastBolusMinutesAgo?.let { sb.append(",\"bolusMin\":").append(it) }
            p.pumpConnectMinutesAgo?.let { sb.append(",\"conn\":").append(it) }
            p.targetMmol?.let { sb.append(",\"target\":").append(it) }
            p.insulinTodayUnits?.let { sb.append(",\"today\":").append(it) }
            p.insulinYesterdayUnits?.let { sb.append(",\"yest\":").append(it) }
            sb.append('}')
        }
        s.supplies?.let { sup ->
            val parts = buildList<String> {
                sup.changedAt[SupplyKind.SITE]?.let { add("\"site\":$it") }
                sup.changedAt[SupplyKind.INSULIN]?.let { add("\"insulin\":$it") }
                sup.changedAt[SupplyKind.SENSOR]?.let { add("\"sensor\":$it") }
                sup.limitHours[SupplyKind.SITE]?.let { add("\"siteLimit\":$it") }
                sup.limitHours[SupplyKind.INSULIN]?.let { add("\"insulinLimit\":$it") }
                sup.limitHours[SupplyKind.SENSOR]?.let { add("\"sensorLimit\":$it") }
            }
            if (parts.isNotEmpty()) {
                sb.append(",\"supplies\":{").append(parts.joinToString(",")).append('}')
            }
        }
        sb.append('}')
        return sb.toString()
    }

    fun decodeJson(json: String): SharedSnapshot {
        val root = JsonReader(json).readObject()
        val version = root.requireLong("v").toInt()
        val seq = root.requireLong("seq")
        val publishedAt = root.requireLong("publishedAt")
        val readings = root.requireArray("readings").map { item ->
            val obj = item as? Map<*, *> ?: throw IllegalArgumentException("Expected reading object")
            val t = obj.requireLong("t")
            val m = obj.requireDouble("m")
            val b = obj.optionalString("b")?.let { Bound.valueOf(it) }
            Reading(t, m, b)
        }
        val autoMode = root.optionalString("autoMode")
        val statusTime = root.optionalLong("statusTime")
        val activeMode = (root["activeMode"] as? Map<*, *>)?.let { m ->
            ActiveCamapsMode(
                mode = CamapsMode.valueOf(m.requireString("mode")),
                endsAtMillis = m.requireLong("endsAt"),
            )
        }
        val treatments = (root["treatments"] as? List<*>)?.map { it.asLong("treatments") } ?: emptyList()
        val activeAlerts = (root["activeAlerts"] as? Map<*, *>)?.let { a ->
            ActiveAlertState(
                urgentLowSince = a.optionalLong("urgentLowSince"),
                lowSince = a.optionalLong("lowSince"),
                veryHighSince = a.optionalLong("veryHighSince"),
                stuckHighSince = a.optionalLong("stuckHighSince"),
            )
        } ?: ActiveAlertState()
        val lastAction = (root["lastAction"] as? Map<*, *>)?.let { act ->
            CorrectiveAction(
                kind = CorrectiveActionKind.valueOf(act.requireString("kind")),
                timeMillis = act.requireLong("at"),
            )
        }
        val helpRequestedAt = root.optionalLong("helpRequestedAt")
        val events = (root["events"] as? List<*>)?.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: throw IllegalArgumentException("Expected event object")
            val t = obj.requireLong("t")
            val typeName = obj.requireString("k")
            val type = EventType.entries.firstOrNull { it.name == typeName } ?: return@mapNotNull null
            val sourceName = obj.optionalString("s")
            val source = if (sourceName == null) {
                EventSource.PRIMARY
            } else {
                EventSource.entries.firstOrNull { it.name == sourceName } ?: return@mapNotNull null
            }
            HistoryEvent(
                timeMillis = t,
                type = type,
                source = source,
                carbsGrams = obj.optionalDouble("c"),
                bolusUnits = obj.optionalDouble("b"),
                detail = obj.optionalString("d"),
            )
        } ?: emptyList()
        val pumpInfo = (root["pumpInfo"] as? Map<*, *>)?.let { p ->
            PumpInfoSnapshot(
                capturedAt = p.requireLong("t"),
                activeInsulinUnits = p.optionalDouble("iob"),
                infusionRateUnitsPerHour = p.optionalDouble("rate"),
                reservoirUnits = p.optionalLong("res")?.toInt(),
                batteryPercent = p.optionalLong("bat")?.toInt(),
                lastBolusUnits = p.optionalDouble("bolus"),
                lastBolusAgo = p.optionalString("bolusAgo"),
                lastBolusMinutesAgo = p.optionalLong("bolusMin")?.toInt(),
                pumpConnectMinutesAgo = p.optionalLong("conn")?.toInt(),
                targetMmol = p.optionalDouble("target"),
                insulinTodayUnits = p.optionalDouble("today"),
                insulinYesterdayUnits = p.optionalDouble("yest"),
            )
        }
        val supplies = (root["supplies"] as? Map<*, *>)?.let { sup ->
            val changed = buildMap {
                sup.optionalLong("site")?.let { put(SupplyKind.SITE, it) }
                sup.optionalLong("insulin")?.let { put(SupplyKind.INSULIN, it) }
                sup.optionalLong("sensor")?.let { put(SupplyKind.SENSOR, it) }
            }
            val limits = buildMap {
                sup.optionalLong("siteLimit")?.toInt()?.let { put(SupplyKind.SITE, it) }
                sup.optionalLong("insulinLimit")?.toInt()?.let { put(SupplyKind.INSULIN, it) }
                sup.optionalLong("sensorLimit")?.toInt()?.let { put(SupplyKind.SENSOR, it) }
            }
            SupplyState(changedAt = changed, limitHours = limits)
        }
        return SharedSnapshot(
            schemaVersion = version,
            seq = seq,
            publishedAt = publishedAt,
            readings = readings,
            autoMode = autoMode,
            statusTime = statusTime,
            activeMode = activeMode,
            treatments = treatments,
            activeAlerts = activeAlerts,
            lastAction = lastAction,
            helpRequestedAt = helpRequestedAt,
            events = events,
            pumpInfo = pumpInfo,
            supplies = supplies,
        )
    }

    private fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun Map<*, *>.requireLong(key: String): Long =
        (this[key] ?: throw IllegalArgumentException("Missing $key")).asLong(key)

    private fun Map<*, *>.optionalLong(key: String): Long? = this[key]?.asLong(key)

    private fun Map<*, *>.requireDouble(key: String): Double {
        val v = this[key] ?: throw IllegalArgumentException("Missing $key")
        return (v as? Number)?.toDouble() ?: throw IllegalArgumentException("Expected number for $key")
    }

    private fun Map<*, *>.optionalDouble(key: String): Double? =
        this[key]?.let { (it as? Number)?.toDouble() ?: throw IllegalArgumentException("Expected number for $key") }

    private fun Map<*, *>.requireString(key: String): String =
        this[key] as? String ?: throw IllegalArgumentException("Expected string for $key")

    private fun Map<*, *>.optionalString(key: String): String? =
        this[key]?.let { it as? String ?: throw IllegalArgumentException("Expected string for $key") }

    private fun Map<*, *>.requireArray(key: String): List<*> =
        this[key] as? List<*> ?: throw IllegalArgumentException("Expected array for $key")

    private fun Any?.asLong(key: String): Long =
        (this as? Long) ?: throw IllegalArgumentException("Expected integer for $key")
}

/** Minimal strict JSON parser for [SharedSnapshotCodec]. */
private class JsonReader(private val input: String) {
    private var pos = 0

    fun readObject(): Map<String, Any?> {
        skipWs()
        val obj = parseObject()
        skipWs()
        require(pos == input.length) { "Trailing JSON characters at $pos" }
        return obj
    }

    private fun parseValue(): Any? {
        skipWs()
        require(pos < input.length) { "Unexpected end of JSON" }
        return when (input[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            'n' -> parseNull()
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        expect('{')
        skipWs()
        val map = linkedMapOf<String, Any?>()
        if (peek() == '}') {
            pos++
            return map
        }
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            expect(':')
            map[key] = parseValue()
            skipWs()
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return map
                }
                else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
            }
        }
    }

    private fun parseArray(): List<Any?> {
        expect('[')
        skipWs()
        val list = mutableListOf<Any?>()
        if (peek() == ']') {
            pos++
            return list
        }
        while (true) {
            list += parseValue()
            skipWs()
            when (peek()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return list
                }
                else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < input.length) {
            val c = input[pos++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    require(pos < input.length) { "Unterminated escape at $pos" }
                    when (val esc = input[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> throw IllegalArgumentException("Unsupported escape \\$esc")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated JSON string")
    }

    private fun parseNull(): Any? {
        require(input.startsWith("null", pos)) { "Unexpected token at $pos" }
        pos += 4
        return null
    }

    private fun parseNumber(): Number {
        val start = pos
        if (peek() == '-') pos++
        while (pos < input.length && input[pos] in '0'..'9') pos++
        var isFloat = false
        if (pos < input.length && input[pos] == '.') {
            isFloat = true
            pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        val token = input.substring(start, pos)
        require(token.isNotEmpty()) { "Expected number at $start" }
        return if (isFloat) token.toDouble() else token.toLong()
    }

    private fun expect(c: Char) {
        require(pos < input.length && input[pos] == c) { "Expected '$c' at $pos" }
        pos++
    }

    private fun peek(): Char? = if (pos < input.length) input[pos] else null

    private fun skipWs() {
        while (pos < input.length && input[pos].isWhitespace()) pos++
    }
}
