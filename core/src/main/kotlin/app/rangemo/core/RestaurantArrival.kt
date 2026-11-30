package app.rangemo.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/** A named eating venue cached locally from OpenStreetMap for offline arrival checks. */
data class RestaurantPlace(
    val id: Long,
    val name: String,
    val lat: Double,
    val lon: Double,
)

/** Coarse latitude/longitude pair (snapped to a ~5.5 km grid before any Overpass lookup). */
data class GeoPoint(
    val lat: Double,
    val lon: Double,
)

/** Cached regional OpenStreetMap restaurant list around a coarse center point. */
data class RestaurantRegion(
    val centerLat: Double,
    val centerLon: Double,
    val radiusMeters: Double,
    val fetchedAtMillis: Long,
    val places: List<RestaurantPlace>,
)

/** Lightweight metadata for one cached region in the 3-area LRU cache. */
data class CachedRegionMeta(
    val key: String,
    val centerLat: Double,
    val centerLon: Double,
    val radiusMeters: Double,
    val fetchedAtMillis: Long,
    val lastUsedAtMillis: Long,
    val placeCount: Int,
)

/**
 * Tracks where the user has stopped so regional maps only download and retry when stationary.
 * Keeps [originLat]/[originLon] separate from [latestLat]/[latestLon] so movement within the
 * 150 m stationary radius never matches a venue the user already walked past.
 */
data class StationaryAnchor(
    val originLat: Double,
    val originLon: Double,
    val latestLat: Double,
    val latestLon: Double,
    val latestAccuracyMeters: Float,
    val firstSeenMillis: Long,
    val lastSeenMillis: Long,
)

/** Ongoing dwell at a single cached restaurant before the 15-minute threshold is met. */
data class RestaurantDwell(
    val placeId: Long,
    val placeName: String,
    val firstSeenMillis: Long,
    val lastSeenMillis: Long,
)

/** A dynamic geofence registered with Play Services (`dwellMillis != null` for DWELL, `monitorExit` for EXIT). */
data class GeofenceSpec(
    val id: String,
    val lat: Double,
    val lon: Double,
    val radiusMeters: Float,
    val dwellMillis: Int?,
    val monitorExit: Boolean,
    val placeId: Long? = null,
)

/**
 * Offline restaurant-arrival pre-bolus policy, dynamic geofence planner, and OpenStreetMap
 * Overpass codec (`SPEC.md` §4.22).
 *
 * Privacy design: Overpass is only queried with a coarse grid-snapped center (~5.5 km spacing)
 * and a 10 km radius once the user has stopped outside their 3 cached areas, never while
 * traveling and never with exact visit coordinates or timestamps. All dwell matching runs
 * 100% offline.
 */
object RestaurantArrival {
    /** Radius of each cached regional POI snapshot (10 km). */
    const val REGION_RADIUS_METERS = 10_000

    /** Re-fetch once the user stops within 3.5 km of every cached region's edge. */
    const val REFETCH_EDGE_METERS = 6_500.0

    /** Re-fetch a cached region after 7 days so new/closed venues stay fresh. */
    const val CACHE_TTL_MILLIS = 7L * 24 * 60 * 60_000L

    /** Keep the 3 most recently used areas (e.g. home, work, and a regular outing). */
    const val MAX_CACHED_REGIONS = 3

    /** Grid spacing (~5.5 km) used to coarsen coordinates before any Overpass fetch. */
    const val COARSE_GRID_DEGREES = 0.05

    /** Maximum distance from a venue's center to count as being at that restaurant. */
    const val MATCH_RADIUS_METERS = 35.0

    /** Reject noisy indoor/cell fixes worse than 65 m so home/office drift doesn't trigger. */
    const val MAX_ACCURACY_METERS = 65f

    /** Maximum movement from the stationary anchor to still count as stopped. */
    const val STATIONARY_RADIUS_METERS = 150.0

    /** Minimum time within [STATIONARY_RADIUS_METERS] before fetching a new area map. */
    const val STATIONARY_MILLIS = 60_000L

    /**
     * Reset the stationary anchor if no fix arrives for more than 45 minutes
     * (wide enough to survive Android's ~20–30 min background LocationManager fallback throttle).
     */
    const val MAX_STATIONARY_GAP_MILLIS = 45 * 60_000L

    /** Ignore coarse cell-tower fixes worse than 200 m when deciding whether the user stopped. */
    const val MAX_STATIONARY_ACCURACY_METERS = 200f

    /** Backoff delays (5, 10, 20 min; cumulative 35 min < 45 min anchor window) before retrying while stopped. */
    val RETRY_BACKOFF_MILLIS = longArrayOf(5 * 60_000L, 10 * 60_000L, 20 * 60_000L)

    /** Maximum age of a cached last-known location to trust when arming geofences on startup. */
    const val MAX_LAST_KNOWN_AGE_MILLIS = 15 * 60_000L

    /** Default wait time at a restaurant before suggesting a bolus (aims closer to food arriving). */
    const val DEFAULT_DWELL_MINUTES = 15

    /** Shortest configurable restaurant wait time in Settings. */
    const val MIN_DWELL_MINUTES = 5

    /** Longest configurable restaurant wait time in Settings. */
    const val MAX_DWELL_MINUTES = 30

    /** Selectable wait times shown in Meal reminder settings (minutes). */
    val DWELL_MINUTE_OPTIONS = listOf(5, 10, 15, 20, 25, 30)

    /** Default dwell duration in milliseconds ([DEFAULT_DWELL_MINUTES]). */
    const val DWELL_MILLIS = DEFAULT_DWELL_MINUTES * 60_000L

    /** Default restaurant reminder notification body (neutral so it does not nudge early pre-bolusing). */
    const val DEFAULT_PROMPT_MESSAGE = "Tap Bolus when your food arrives."

    /** Snooze duration when tapping "In 10 min" on a restaurant reminder. */
    const val SNOOZE_MINUTES = 10

    /** Drop a restored restaurant snooze if it is already more than 45 minutes late. */
    const val SNOOZE_LATE_MILLIS = 45 * 60_000L

    /** Clamps a configured wait time into [[MIN_DWELL_MINUTES], [MAX_DWELL_MINUTES]]. */
    fun clampDwellMinutes(minutes: Int): Int = minutes.coerceIn(MIN_DWELL_MINUTES, MAX_DWELL_MINUTES)

    /** Converts a configured wait time in minutes to milliseconds, clamped into the supported range. */
    fun dwellMillis(minutes: Int = DEFAULT_DWELL_MINUTES): Long = clampDwellMinutes(minutes) * 60_000L

    /** Normalizes a custom restaurant reminder message, returning null when blank (falls back to default). */
    fun normalizePromptMessage(text: String?): String? = AlertMessages.normalize(text)

    /** Returns the normalized custom restaurant message or [DEFAULT_PROMPT_MESSAGE] when unset/blank. */
    fun resolvePromptMessage(custom: String?): String = normalizePromptMessage(custom) ?: DEFAULT_PROMPT_MESSAGE

    /** True when a snoozed restaurant reminder should still fire (not ignored, not stale, and no meal action since snoozing). */
    fun shouldFireSnooze(
        snoozeAtMillis: Long,
        nowMillis: Long,
        placeId: Long,
        ignoredPlaceIds: Set<Long>,
        lastMealActionAt: Long?,
        snoozeSetAtMillis: Long,
    ): Boolean {
        if (placeId in ignoredPlaceIds) return false
        if (nowMillis - snoozeAtMillis > SNOOZE_LATE_MILLIS) return false
        if (lastMealActionAt != null && lastMealActionAt >= snoozeSetAtMillis) return false
        return true
    }

    /**
     * Reset dwell if no location update arrives for more than 45 minutes
     * (survives background throttling on devices falling back from geofencing to LocationManager).
     */
    const val MAX_DWELL_GAP_MILLIS = 45 * 60_000L

    /** At most one restaurant pre-bolus prompt per 3 hours. */
    const val COOLDOWN_MILLIS = 3 * 60 * 60_000L

    /** Suppress restaurant arrival prompt if the user bolused or saw a meal prompt within 60 minutes. */
    const val RECENT_MEAL_SUPPRESS_MILLIS = 60 * 60_000L

    /** Upper bound on cached places per region to cover dense metro centers like central London (~15k venues). */
    const val MAX_PLACES = 25_000

    /** Nearest non-ignored venues registered as Play Services DWELL geofences (well within Android's 100 limit). */
    const val MAX_VENUE_GEOFENCES = 60

    /** Geofence radius around each restaurant (balances indoor Wi-Fi reliability and urban density). */
    const val VENUE_GEOFENCE_RADIUS_METERS = 65f

    /** Minimum radius of the dynamic exit bubble around the user when inside a cached area. */
    const val MIN_BUBBLE_RADIUS_METERS = VENUE_GEOFENCE_RADIUS_METERS

    /** Maximum radius of the dynamic exit bubble around the user when inside a cached area. */
    const val MAX_BUBBLE_RADIUS_METERS = 1_500f

    /** Radius of the stopped-detection bubble when outside cached areas (EXIT resets while traveling, DWELL fetches). */
    const val STOPPED_BUBBLE_RADIUS_METERS = 500f

    /** Request ID for the single dynamic exit/stopped bubble geofence. */
    const val BUBBLE_GEOFENCE_ID = "rangemo:bubble"

    /** Request ID prefix for per-venue DWELL geofences. */
    const val VENUE_GEOFENCE_PREFIX = "rangemo:place:"

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val CACHE_VERSION = "v1"
    private const val INDEX_VERSION = "idx1"

    data class Decision(
        val nextDwell: RestaurantDwell?,
        val prompt: RestaurantPlace?,
    )

    data class StationaryDecision(
        val nextAnchor: StationaryAnchor?,
        val isStationary: Boolean,
        val moved: Boolean,
    )

    /** Snaps [lat]/[lon] to the nearest coarse grid point so Overpass never receives exact coordinates. */
    fun coarseCenter(lat: Double, lon: Double): GeoPoint {
        val snappedLat = (round(lat / COARSE_GRID_DEGREES) * COARSE_GRID_DEGREES).coerceIn(-90.0, 90.0)
        val snappedLon = (round(lon / COARSE_GRID_DEGREES) * COARSE_GRID_DEGREES).coerceIn(-180.0, 180.0)
        return GeoPoint(
            lat = round(snappedLat * 10_000.0) / 10_000.0,
            lon = round(snappedLon * 10_000.0) / 10_000.0,
        )
    }

    /** Stable, filesystem-safe key for a coarse grid point. */
    fun regionKey(center: GeoPoint): String {
        val latIdx = round(center.lat / COARSE_GRID_DEGREES).toInt()
        val lonIdx = round(center.lon / COARSE_GRID_DEGREES).toInt()
        return "${latIdx}_${lonIdx}"
    }

    /** Extracts the OSM place ID from a venue geofence request ID, or null if not a venue geofence. */
    fun parseVenueGeofenceId(requestId: String): Long? =
        if (requestId.startsWith(VENUE_GEOFENCE_PREFIX)) {
            requestId.removePrefix(VENUE_GEOFENCE_PREFIX).toLongOrNull()
        } else {
            null
        }

    /** Haversine distance in meters between two WGS84 coordinates. */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /**
     * Plans the dynamic geofences to register around ([lat], [lon]):
     * - Inside a cached [region]: up to [MAX_VENUE_GEOFENCES] nearest non-ignored restaurants
     *   (`DWELL` after [dwellMillis], default 15 min) plus one `EXIT` bubble sized to re-center
     *   before walking out of the covered window.
     * - Outside any cached region: a single [STOPPED_BUBBLE_RADIUS_METERS] `EXIT` + `DWELL`
     *   (1 min) geofence so highway travel triggers zero Overpass fetches and stopping in a
     *   new city wakes Rangemo promptly to download that area.
     */
    fun planGeofences(
        region: RestaurantRegion?,
        lat: Double,
        lon: Double,
        ignoredPlaceIds: Set<Long>,
        needsRefresh: Boolean = false,
        dwellMillis: Long = DWELL_MILLIS,
    ): List<GeofenceSpec> {
        if (!lat.isFinite() || !lon.isFinite()) return emptyList()
        val effectiveDwellMillis = dwellMillis.coerceIn(MIN_DWELL_MINUTES * 60_000L, MAX_DWELL_MINUTES * 60_000L).toInt()
        if (region == null) {
            return listOf(
                GeofenceSpec(
                    id = BUBBLE_GEOFENCE_ID,
                    lat = lat,
                    lon = lon,
                    radiusMeters = STOPPED_BUBBLE_RADIUS_METERS,
                    dwellMillis = STATIONARY_MILLIS.toInt(),
                    monitorExit = true,
                ),
            )
        }
        val candidates = region.places
            .asSequence()
            .filter { it.id !in ignoredPlaceIds }
            .map { place -> place to distanceMeters(lat, lon, place.lat, place.lon) }
            .sortedBy { it.second }
            .toList()
        val chosen = candidates.take(MAX_VENUE_GEOFENCES)
        val bubbleRadius = if (candidates.size > MAX_VENUE_GEOFENCES) {
            (chosen.last().second * 0.8).toFloat().coerceIn(MIN_BUBBLE_RADIUS_METERS, MAX_BUBBLE_RADIUS_METERS)
        } else {
            MAX_BUBBLE_RADIUS_METERS
        }
        val out = ArrayList<GeofenceSpec>(chosen.size + 1)
        for ((place, _) in chosen) {
            out += GeofenceSpec(
                id = "$VENUE_GEOFENCE_PREFIX${place.id}",
                lat = place.lat,
                lon = place.lon,
                radiusMeters = VENUE_GEOFENCE_RADIUS_METERS,
                dwellMillis = effectiveDwellMillis,
                monitorExit = false,
                placeId = place.id,
            )
        }
        out += GeofenceSpec(
            id = BUBBLE_GEOFENCE_ID,
            lat = lat,
            lon = lon,
            radiusMeters = bubbleRadius,
            dwellMillis = if (needsRefresh) STATIONARY_MILLIS.toInt() else null,
            monitorExit = true,
        )
        return out
    }

    /**
     * Resolves a Play Services `GEOFENCE_TRANSITION_DWELL` event to a promptable restaurant,
     * applying ignore list, 3-hour cooldown, and 60-minute recent-meal suppression. When an
     * accurate triggering fix is present, prefers the exact closest restaurant so overlapping
     * urban geofences pick the venue the user is actually inside.
     */
    fun evaluateGeofenceDwell(
        region: RestaurantRegion?,
        triggeredPlaceIds: List<Long>,
        triggerLat: Double?,
        triggerLon: Double?,
        triggerAccuracyMeters: Float?,
        nowMillis: Long,
        lastPromptedAt: Long?,
        lastMealActionAt: Long?,
        ignoredPlaceIds: Set<Long>,
    ): RestaurantPlace? {
        if (region == null || triggeredPlaceIds.isEmpty()) return null
        if (lastPromptedAt != null && nowMillis - lastPromptedAt in 0 until COOLDOWN_MILLIS) return null
        if (lastMealActionAt != null && nowMillis - lastMealActionAt in 0 until RECENT_MEAL_SUPPRESS_MILLIS) return null
        val eligibleIds = triggeredPlaceIds.filterTo(LinkedHashSet()) { it !in ignoredPlaceIds }
        if (eligibleIds.isEmpty()) return null
        val eligiblePlaces = region.places.filter { it.id in eligibleIds }
        if (eligiblePlaces.isEmpty()) return null
        if (triggerLat != null && triggerLon != null && triggerAccuracyMeters != null) {
            val exact = findNearestPlace(eligiblePlaces, triggerLat, triggerLon, triggerAccuracyMeters)
            if (exact != null) return exact
            // If triggering coordinates are finite, pick the triggered geofence closest to them.
            if (triggerLat.isFinite() && triggerLon.isFinite()) {
                return eligiblePlaces.minByOrNull { distanceMeters(triggerLat, triggerLon, it.lat, it.lon) }
            }
        }
        return eligiblePlaces.firstOrNull()
    }

    /** Finds the closest cached region covering [lat]/[lon] (even if expired, for offline matching). */
    fun findCoveringRegion(
        regions: List<CachedRegionMeta>,
        lat: Double,
        lon: Double,
    ): CachedRegionMeta? {
        if (!lat.isFinite() || !lon.isFinite()) return null
        return regions
            .map { meta -> meta to distanceMeters(meta.centerLat, meta.centerLon, lat, lon) }
            .filter { (meta, dist) -> dist <= meta.radiusMeters }
            .minWithOrNull(compareBy<Pair<CachedRegionMeta, Double>> { it.second }.thenByDescending { it.first.fetchedAtMillis })
            ?.first
    }

    /** Returns true when no non-expired cached region covers [currentLat]/[currentLon] inside its refetch edge. */
    fun needsRegionRefresh(
        regions: List<CachedRegionMeta>,
        currentLat: Double,
        currentLon: Double,
        nowMillis: Long,
    ): Boolean {
        if (!currentLat.isFinite() || !currentLon.isFinite()) return false
        return regions.none { meta ->
            val fresh = nowMillis - meta.fetchedAtMillis in 0 until CACHE_TTL_MILLIS
            val maxDistance = minOf(REFETCH_EDGE_METERS, meta.radiusMeters * 0.65)
            fresh && distanceMeters(meta.centerLat, meta.centerLon, currentLat, currentLon) <= maxDistance
        }
    }

    /** Inserts or replaces [updated] in the LRU list and returns `(kept, evicted)`. */
    fun upsertRegionMeta(
        existing: List<CachedRegionMeta>,
        updated: CachedRegionMeta,
        maxRegions: Int = MAX_CACHED_REGIONS,
    ): Pair<List<CachedRegionMeta>, List<CachedRegionMeta>> {
        val merged = (existing.filterNot { it.key == updated.key } + updated)
            .sortedByDescending { it.lastUsedAtMillis }
        val kept = merged.take(maxRegions)
        val evicted = merged.drop(maxRegions)
        return kept to evicted
    }

    /** Marks [key] as most recently used in the cached region index. */
    fun touchRegionMeta(
        existing: List<CachedRegionMeta>,
        key: String,
        nowMillis: Long,
    ): List<CachedRegionMeta> = existing
        .map { if (it.key == key) it.copy(lastUsedAtMillis = nowMillis) else it }
        .sortedByDescending { it.lastUsedAtMillis }

    /** Encodes the 3-area LRU index into compact line-delimited text. */
    fun encodeRegionIndex(regions: List<CachedRegionMeta>): String = buildString {
        append(INDEX_VERSION)
        for (r in regions) {
            append('\n')
            append(r.key)
            append(',')
            append(r.centerLat)
            append(',')
            append(r.centerLon)
            append(',')
            append(r.radiusMeters)
            append(',')
            append(r.fetchedAtMillis)
            append(',')
            append(r.lastUsedAtMillis)
            append(',')
            append(r.placeCount)
        }
    }

    /** Decodes a region index written by [encodeRegionIndex], returning empty on corrupt input. */
    fun decodeRegionIndex(text: String?): List<CachedRegionMeta> {
        if (text.isNullOrBlank()) return emptyList()
        val lines = text.lineSequence().iterator()
        if (!lines.hasNext() || lines.next() != INDEX_VERSION) return emptyList()
        val out = mutableListOf<CachedRegionMeta>()
        while (lines.hasNext() && out.size < MAX_CACHED_REGIONS) {
            val line = lines.next()
            if (line.isBlank()) continue
            val parts = line.split(',')
            if (parts.size != 7) continue
            val key = parts[0].trim()
            val lat = parts[1].toDoubleOrNull() ?: continue
            val lon = parts[2].toDoubleOrNull() ?: continue
            val radius = parts[3].toDoubleOrNull() ?: continue
            val fetchedAt = parts[4].toLongOrNull() ?: continue
            val lastUsedAt = parts[5].toLongOrNull() ?: continue
            val count = parts[6].toIntOrNull() ?: continue
            if (key.isEmpty() || count < 0) continue
            out += CachedRegionMeta(key, lat, lon, radius, fetchedAt, lastUsedAt, count)
        }
        return out.sortedByDescending { it.lastUsedAtMillis }
    }

    /**
     * Tracks whether the user has stopped moving so regional maps only download and retry
     * while stationary, never while driving or riding a train. Keeps [StationaryAnchor.latestLat]/
     * [StationaryAnchor.latestLon] updated on every valid fix so venue checks never match an
     * earlier spot the user already walked past.
     */
    fun updateStationary(
        previous: StationaryAnchor?,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        nowMillis: Long,
    ): StationaryDecision {
        if (!lat.isFinite() || !lon.isFinite()) {
            return StationaryDecision(previous, isStationary = false, moved = false)
        }
        if (accuracyMeters.isNaN() || accuracyMeters < 0f || accuracyMeters > MAX_STATIONARY_ACCURACY_METERS) {
            val kept = previous?.takeIf { nowMillis - it.lastSeenMillis in 0..MAX_STATIONARY_GAP_MILLIS }
            return StationaryDecision(kept, isStationary = false, moved = false)
        }
        if (previous != null && nowMillis - previous.lastSeenMillis in 0..MAX_STATIONARY_GAP_MILLIS) {
            val dist = distanceMeters(previous.originLat, previous.originLon, lat, lon)
            if (dist <= STATIONARY_RADIUS_METERS) {
                val updated = previous.copy(
                    latestLat = lat,
                    latestLon = lon,
                    latestAccuracyMeters = accuracyMeters,
                    lastSeenMillis = nowMillis,
                )
                val stopped = nowMillis - previous.firstSeenMillis >= STATIONARY_MILLIS
                return StationaryDecision(updated, isStationary = stopped, moved = false)
            }
            return StationaryDecision(
                nextAnchor = StationaryAnchor(
                    originLat = lat,
                    originLon = lon,
                    latestLat = lat,
                    latestLon = lon,
                    latestAccuracyMeters = accuracyMeters,
                    firstSeenMillis = nowMillis,
                    lastSeenMillis = nowMillis,
                ),
                isStationary = false,
                moved = true,
            )
        }
        return StationaryDecision(
            nextAnchor = StationaryAnchor(
                originLat = lat,
                originLon = lon,
                latestLat = lat,
                latestLon = lon,
                latestAccuracyMeters = accuracyMeters,
                firstSeenMillis = nowMillis,
                lastSeenMillis = nowMillis,
            ),
            isStationary = false,
            moved = false,
        )
    }

    /**
     * Returns [StationaryAnchor.firstSeenMillis] only when the user has remained within
     * [MATCH_RADIUS_METERS] of their original stop point; if they walked further within the
     * 150 m stationary radius, returns null so venue dwell starts fresh at their latest spot.
     */
    fun seedFirstSeenForLatest(anchor: StationaryAnchor): Long? {
        val drift = distanceMeters(anchor.originLat, anchor.originLon, anchor.latestLat, anchor.latestLon)
        return if (drift <= MATCH_RADIUS_METERS) anchor.firstSeenMillis else null
    }

    /**
     * Returns true when a stopped download or retry is allowed for [targetCoarseKey].
     * Moving to a different coarse area clears the previous failure's backoff.
     */
    fun canAttemptRefresh(
        lastFailureAtMillis: Long?,
        consecutiveFailures: Int,
        failedCoarseKey: String?,
        targetCoarseKey: String,
        nowMillis: Long,
    ): Boolean {
        if (lastFailureAtMillis == null || consecutiveFailures <= 0) return true
        if (failedCoarseKey != null && failedCoarseKey != targetCoarseKey) return true
        val backoff = RETRY_BACKOFF_MILLIS[(consecutiveFailures - 1).coerceIn(0, RETRY_BACKOFF_MILLIS.lastIndex)]
        return nowMillis - lastFailureAtMillis !in 0 until backoff
    }

    /** Returns the delay before the next stopped retry, or null once all stopped retries are exhausted. */
    fun retryDelayMillis(consecutiveFailures: Int): Long? {
        if (consecutiveFailures !in 1..RETRY_BACKOFF_MILLIS.size) return null
        return RETRY_BACKOFF_MILLIS[consecutiveFailures - 1]
    }

    /**
     * Builds a compact 5-column Overpass CSV query (`::type`, `::id`, `::lat`, `::lon`, `name`)
     * so even a 10 km circle in central London (~15k venues) transfers in ~250 KB gzipped.
     */
    fun overpassQuery(center: GeoPoint, radiusMeters: Int = REGION_RADIUS_METERS): String {
        val lat = String.format(Locale.US, "%.4f", center.lat)
        val lon = String.format(Locale.US, "%.4f", center.lon)
        return "[out:csv(::type,::id,::lat,::lon,name;false;\"\\t\")][timeout:25];(" +
            "nwr[\"amenity\"~\"^(restaurant|cafe|fast_food|pub|food_court|biergarten)$\"][\"name\"]" +
            "(around:$radiusMeters,$lat,$lon);" +
            ");out center;"
    }

    /** Parses an Overpass tab-separated CSV response (`type`, `id`, `lat`, `lon`, `name`) into deduplicated places. */
    fun parseOverpassCsv(csv: String): List<RestaurantPlace> {
        val seen = LinkedHashMap<Long, RestaurantPlace>()
        for (rawLine in csv.lineSequence()) {
            if (seen.size >= MAX_PLACES) break
            val line = rawLine.trimEnd('\r')
            if (line.isBlank()) continue
            val cols = parseCsvLine(line, '\t')
            if (cols.size < 5) continue
            val type = cols[0].trim()
            val id = cols[1].trim().toLongOrNull() ?: continue
            val lat = cols[2].trim().toDoubleOrNull() ?: continue
            val lon = cols[3].trim().toDoubleOrNull() ?: continue
            val name = sanitizeName(cols[4])
            if (name.isEmpty()) continue
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val typeTag = when (type) {
                "way" -> 1L
                "relation" -> 2L
                else -> 0L
            }
            val uniqueId = (typeTag shl 56) or (id and 0x00FF_FFFF_FFFF_FFFFL)
            seen.putIfAbsent(uniqueId, RestaurantPlace(uniqueId, name, lat, lon))
        }
        return seen.values.toList()
    }

    /** Minimal RFC-4180 delimiter-separated line parser (handles quoted fields containing tabs or doubled quotes). */
    private fun parseCsvLine(line: String, sep: Char): List<String> {
        val fields = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        var inQuotes = false
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' -> {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i++
                    }
                }
                inQuotes -> {
                    sb.append(c)
                    i++
                }
                c == '"' && sb.isEmpty() -> {
                    inQuotes = true
                    i++
                }
                c == sep -> {
                    fields += sb.toString()
                    sb.setLength(0)
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        fields += sb.toString()
        return fields
    }

    /** Encodes a [RestaurantRegion] into compact line-delimited text suitable for GZIP storage. */
    fun encodeRegion(region: RestaurantRegion): String = buildString {
        append(CACHE_VERSION)
        append(',')
        append(region.centerLat)
        append(',')
        append(region.centerLon)
        append(',')
        append(region.radiusMeters)
        append(',')
        append(region.fetchedAtMillis)
        for (p in region.places) {
            append('\n')
            append(p.id)
            append('\t')
            append(p.lat)
            append('\t')
            append(p.lon)
            append('\t')
            append(sanitizeName(p.name))
        }
    }

    /** Decodes a region previously written by [encodeRegion], returning null if corrupt or unsupported. */
    fun decodeRegion(text: String): RestaurantRegion? {
        val lines = text.lineSequence().iterator()
        if (!lines.hasNext()) return null
        val header = lines.next().split(',')
        if (header.size != 5 || header[0] != CACHE_VERSION) return null
        val centerLat = header[1].toDoubleOrNull() ?: return null
        val centerLon = header[2].toDoubleOrNull() ?: return null
        val radius = header[3].toDoubleOrNull() ?: return null
        val fetchedAt = header[4].toLongOrNull() ?: return null
        val places = mutableListOf<RestaurantPlace>()
        while (lines.hasNext() && places.size < MAX_PLACES) {
            val line = lines.next()
            if (line.isEmpty()) continue
            val parts = line.split('\t', limit = 4)
            if (parts.size != 4) continue
            val id = parts[0].toLongOrNull() ?: continue
            val lat = parts[1].toDoubleOrNull() ?: continue
            val lon = parts[2].toDoubleOrNull() ?: continue
            val name = parts[3].trim()
            if (name.isEmpty()) continue
            places += RestaurantPlace(id, name, lat, lon)
        }
        return RestaurantRegion(centerLat, centerLon, radius, fetchedAt, places)
    }

    /** Finds the nearest cached restaurant within [MATCH_RADIUS_METERS], or null if none or fix is too noisy. */
    fun findNearestPlace(
        places: List<RestaurantPlace>,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
    ): RestaurantPlace? {
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (accuracyMeters.isNaN() || accuracyMeters < 0f || accuracyMeters > MAX_ACCURACY_METERS) return null
        // Quick bounding-box pre-filter (~0.0005 deg ≈ 55 m latitude) avoids trig on thousands of places.
        val latWindow = 0.0005
        val lonWindow = latWindow / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        var best: RestaurantPlace? = null
        var bestDist = MATCH_RADIUS_METERS
        for (place in places) {
            if (abs(place.lat - lat) > latWindow || abs(place.lon - lon) > lonWindow) continue
            val d = distanceMeters(lat, lon, place.lat, place.lon)
            if (d <= bestDist) {
                bestDist = d
                best = place
            }
        }
        return best
    }

    /**
     * Evaluates a new location fix against the offline cache, dwell state, cooldowns, and ignored places.
     * When [seedFirstSeenMillis] is provided (e.g. a map just finished downloading while stopped at the
     * exact same venue), a newly matched dwell inherits that earlier arrival time if within [MAX_DWELL_GAP_MILLIS].
     */
    fun evaluate(
        region: RestaurantRegion?,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        nowMillis: Long,
        currentDwell: RestaurantDwell?,
        lastPromptedAt: Long?,
        lastMealActionAt: Long?,
        ignoredPlaceIds: Set<Long>,
        seedFirstSeenMillis: Long? = null,
        dwellMillis: Long = DWELL_MILLIS,
    ): Decision {
        if (region == null) return Decision(null, null)
        val effectiveDwellMillis = dwellMillis.coerceIn(MIN_DWELL_MINUTES * 60_000L, MAX_DWELL_MINUTES * 60_000L)
        // Transient noisy fix: keep an in-progress dwell alive if still within the gap window.
        if (accuracyMeters.isNaN() || accuracyMeters < 0f || accuracyMeters > MAX_ACCURACY_METERS) {
            val kept = currentDwell?.takeIf { nowMillis - it.lastSeenMillis in 0..MAX_DWELL_GAP_MILLIS }
            return Decision(kept, null)
        }
        val matched = findNearestPlace(region.places, lat, lon, accuracyMeters)
        if (matched == null || matched.id in ignoredPlaceIds) {
            return Decision(null, null)
        }
        if (lastPromptedAt != null && nowMillis - lastPromptedAt in 0 until COOLDOWN_MILLIS) {
            return Decision(null, null)
        }
        if (lastMealActionAt != null && nowMillis - lastMealActionAt in 0 until RECENT_MEAL_SUPPRESS_MILLIS) {
            return Decision(null, null)
        }
        if (currentDwell != null &&
            currentDwell.placeId == matched.id &&
            nowMillis - currentDwell.lastSeenMillis in 0..MAX_DWELL_GAP_MILLIS
        ) {
            return if (nowMillis - currentDwell.firstSeenMillis >= effectiveDwellMillis) {
                Decision(nextDwell = null, prompt = matched)
            } else {
                Decision(nextDwell = currentDwell.copy(lastSeenMillis = nowMillis), prompt = null)
            }
        }
        val firstSeen = seedFirstSeenMillis
            ?.takeIf { nowMillis - it in 0..MAX_DWELL_GAP_MILLIS }
            ?: nowMillis
        if (nowMillis - firstSeen >= effectiveDwellMillis) {
            return Decision(nextDwell = null, prompt = matched)
        }
        return Decision(
            nextDwell = RestaurantDwell(
                placeId = matched.id,
                placeName = matched.name,
                firstSeenMillis = firstSeen,
                lastSeenMillis = nowMillis,
            ),
            prompt = null,
        )
    }

    private fun sanitizeName(name: String): String =
        name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
}
