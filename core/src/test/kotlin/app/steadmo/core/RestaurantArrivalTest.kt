package app.steadmo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestaurantArrivalTest {
    private val cafe = RestaurantPlace(id = 101L, name = "Café Sol", lat = 51.5074, lon = -0.1278)
    private val bistro = RestaurantPlace(id = 202L, name = "Corner Bistro", lat = 51.5085, lon = -0.1278)
    private val base = 1_700_000_000_000L
    private val region = RestaurantRegion(
        centerLat = 51.50,
        centerLon = -0.15,
        radiusMeters = 10_000.0,
        fetchedAtMillis = base,
        places = listOf(cafe, bistro),
    )
    private val homeMeta = CachedRegionMeta(
        key = RestaurantArrival.regionKey(GeoPoint(51.50, -0.15)),
        centerLat = 51.50,
        centerLon = -0.15,
        radiusMeters = 10_000.0,
        fetchedAtMillis = base,
        lastUsedAtMillis = base,
        placeCount = 2,
    )
    private val workMeta = CachedRegionMeta(
        key = RestaurantArrival.regionKey(GeoPoint(51.70, -0.15)),
        centerLat = 51.70,
        centerLon = -0.15,
        radiusMeters = 10_000.0,
        fetchedAtMillis = base,
        lastUsedAtMillis = base + 1_000L,
        placeCount = 5,
    )

    @Test fun `coarseCenter snaps coordinates to 0_05 degree grid`() {
        val c = RestaurantArrival.coarseCenter(51.51234, -0.12789)
        assertEquals(51.5, c.lat, 1e-6)
        assertEquals(-0.15, c.lon, 1e-6)
        assertEquals("1030_-3", RestaurantArrival.regionKey(c))
        val q = RestaurantArrival.overpassQuery(c)
        assertTrue(q.contains("around:10000,51.5000,-0.1500"))
        assertTrue(q.contains("restaurant|cafe|fast_food|pub|food_court|biergarten"))
    }

    @Test fun `planGeofences picks nearest 60 non-ignored venues plus exit bubble, or stopped bubble outside cache`() {
        assertTrue(RestaurantArrival.planGeofences(region, Double.NaN, -0.12, emptySet()).isEmpty())

        // Outside cached areas -> single 500 m EXIT + DWELL(1 min) bubble.
        val outside = RestaurantArrival.planGeofences(null, 52.46, -0.15, emptySet())
        assertEquals(1, outside.size)
        assertEquals(RestaurantArrival.BUBBLE_GEOFENCE_ID, outside[0].id)
        assertEquals(RestaurantArrival.STOPPED_BUBBLE_RADIUS_METERS, outside[0].radiusMeters, 0.01f)
        assertEquals(RestaurantArrival.STATIONARY_MILLIS.toInt(), outside[0].dwellMillis)
        assertTrue(outside[0].monitorExit)

        // Small cached area -> all non-ignored venues + max exit bubble.
        val small = RestaurantArrival.planGeofences(region, cafe.lat, cafe.lon, ignoredPlaceIds = setOf(bistro.id))
        assertEquals(2, small.size)
        assertEquals(cafe.id, RestaurantArrival.parseVenueGeofenceId(small[0].id))
        assertEquals(15 * 60_000, small[0].dwellMillis)
        assertNull(RestaurantArrival.parseVenueGeofenceId(small[1].id))
        assertEquals(RestaurantArrival.BUBBLE_GEOFENCE_ID, small[1].id)
        assertEquals(RestaurantArrival.MAX_BUBBLE_RADIUS_METERS, small[1].radiusMeters, 0.01f)
        assertNull(small[1].dwellMillis)
        assertTrue(small[1].monitorExit)

        // Expired or near-edge cached area keeps DWELL enabled on the exit bubble so stopped refresh still triggers.
        val expiring = RestaurantArrival.planGeofences(region, cafe.lat, cafe.lon, emptySet(), needsRefresh = true)
        assertEquals(RestaurantArrival.STATIONARY_MILLIS.toInt(), expiring.last().dwellMillis)
        assertTrue(expiring.last().monitorExit)

        // Dense metro area (>60 venues) -> caps at 60 nearest + sized exit bubble inside [250 m, 1500 m].
        val densePlaces = (1..80).map { i ->
            RestaurantPlace(id = i.toLong(), name = "Place $i", lat = 51.5074 + i * 0.0001, lon = -0.1278)
        }
        val denseRegion = region.copy(places = densePlaces)
        val densePlan = RestaurantArrival.planGeofences(denseRegion, 51.5074, -0.1278, emptySet())
        assertEquals(RestaurantArrival.MAX_VENUE_GEOFENCES + 1, densePlan.size)
        assertEquals(1L, densePlan.first().placeId)
        assertEquals(60L, densePlan[59].placeId)
        // Ultra-dense area (60 venues within 100 m) -> exit bubble stays inside the 100 m coverage (~80 m).
        val ultraDense = (1..80).map { i ->
            RestaurantPlace(id = i.toLong(), name = "Stall $i", lat = 51.5074 + i * 0.000015, lon = -0.1278)
        }
        val ultraPlan = RestaurantArrival.planGeofences(region.copy(places = ultraDense), 51.5074, -0.1278, emptySet())
        val ultraBubble = ultraPlan.last()
        assertEquals(RestaurantArrival.BUBBLE_GEOFENCE_ID, ultraBubble.id)
        assertTrue(ultraBubble.radiusMeters in RestaurantArrival.MIN_BUBBLE_RADIUS_METERS..100f)
    }

    @Test fun `evaluateGeofenceDwell picks exact venue in overlapping clusters and enforces guards`() {
        val nextDoor = RestaurantPlace(id = 303L, name = "Next Door Deli", lat = 51.5076, lon = -0.1278)
        val cluster = region.copy(places = listOf(cafe, nextDoor, bistro))

        // Overlapping geofences: accurate triggering fix picks exact nearest among confirmed DWELL venues.
        val picked = RestaurantArrival.evaluateGeofenceDwell(
            region = cluster,
            triggeredPlaceIds = listOf(cafe.id, nextDoor.id),
            triggerLat = nextDoor.lat,
            triggerLon = nextDoor.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base,
            lastPromptedAt = null,
            lastMealActionAt = null,
            ignoredPlaceIds = emptySet(),
        )
        assertEquals(nextDoor, picked)

        // When only cafe triggered DWELL, a fix closer to nextDoor must NOT bypass nextDoor's 15-min dwell.
        val onlyCafe = RestaurantArrival.evaluateGeofenceDwell(
            region = cluster,
            triggeredPlaceIds = listOf(cafe.id),
            triggerLat = nextDoor.lat,
            triggerLon = nextDoor.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base,
            lastPromptedAt = null,
            lastMealActionAt = null,
            ignoredPlaceIds = emptySet(),
        )
        assertEquals(cafe, onlyCafe)

        // Coarse triggering fix falls back to closest triggered geofence.
        val coarsePick = RestaurantArrival.evaluateGeofenceDwell(
            region = cluster,
            triggeredPlaceIds = listOf(cafe.id, bistro.id),
            triggerLat = bistro.lat,
            triggerLon = bistro.lon,
            triggerAccuracyMeters = 120f,
            nowMillis = base,
            lastPromptedAt = null,
            lastMealActionAt = null,
            ignoredPlaceIds = emptySet(),
        )
        assertEquals(bistro, coarsePick)

        // Missing triggering location falls back to first eligible triggered place.
        val noLocPick = RestaurantArrival.evaluateGeofenceDwell(
            region = cluster,
            triggeredPlaceIds = listOf(cafe.id),
            triggerLat = null,
            triggerLon = null,
            triggerAccuracyMeters = null,
            nowMillis = base,
            lastPromptedAt = null,
            lastMealActionAt = null,
            ignoredPlaceIds = emptySet(),
        )
        assertEquals(cafe, noLocPick)

        // Ignored place, cooldown, recent meal, empty list, and null region are all suppressed.
        assertNull(
            RestaurantArrival.evaluateGeofenceDwell(
                cluster, listOf(cafe.id), cafe.lat, cafe.lon, 10f, base,
                lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = setOf(cafe.id),
            ),
        )
        assertNull(
            RestaurantArrival.evaluateGeofenceDwell(
                cluster, listOf(cafe.id), cafe.lat, cafe.lon, 10f, base + 60_000L,
                lastPromptedAt = base, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            ),
        )
        assertNull(
            RestaurantArrival.evaluateGeofenceDwell(
                cluster, listOf(cafe.id), cafe.lat, cafe.lon, 10f, base + 60_000L,
                lastPromptedAt = null, lastMealActionAt = base, ignoredPlaceIds = emptySet(),
            ),
        )
        assertNull(
            RestaurantArrival.evaluateGeofenceDwell(
                null, listOf(cafe.id), cafe.lat, cafe.lon, 10f, base,
                lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            ),
        )
    }

    @Test fun `3-region LRU cache covers multiple areas, refreshes on expiry or edge, and evicts oldest`() {
        assertTrue(RestaurantArrival.needsRegionRefresh(emptyList(), 51.5074, -0.1278, base))
        assertFalse(RestaurantArrival.needsRegionRefresh(listOf(homeMeta, workMeta), 51.5074, -0.1278, base + 60_000L))
        assertFalse(RestaurantArrival.needsRegionRefresh(listOf(homeMeta, workMeta), 51.705, -0.145, base + 60_000L))
        assertTrue(RestaurantArrival.needsRegionRefresh(listOf(homeMeta), 51.5074, -0.1278, base + RestaurantArrival.CACHE_TTL_MILLIS))
        // Move ~10 km north of home (still ~12 km south of work) -> outside both refetch edges.
        assertTrue(RestaurantArrival.needsRegionRefresh(listOf(homeMeta, workMeta), 51.59, -0.15, base + 60_000L))
        assertFalse(RestaurantArrival.needsRegionRefresh(listOf(homeMeta), Double.NaN, -0.15, base))

        assertEquals(homeMeta, RestaurantArrival.findCoveringRegion(listOf(homeMeta, workMeta), 51.5074, -0.1278))
        assertEquals(workMeta, RestaurantArrival.findCoveringRegion(listOf(homeMeta, workMeta), 51.705, -0.145))
        assertNull(RestaurantArrival.findCoveringRegion(listOf(homeMeta, workMeta), 52.50, -0.15))
        assertNull(RestaurantArrival.findCoveringRegion(listOf(homeMeta), Double.NaN, -0.15))

        val third = homeMeta.copy(key = "1050_-3", centerLat = 52.50, lastUsedAtMillis = base + 2_000L)
        val fourth = homeMeta.copy(key = "1060_-3", centerLat = 53.00, lastUsedAtMillis = base + 3_000L)
        val (after3, evicted3) = RestaurantArrival.upsertRegionMeta(listOf(homeMeta, workMeta), third)
        assertEquals(3, after3.size)
        assertTrue(evicted3.isEmpty())

        // Touch home so work becomes the least recently used, then insert fourth -> evicts work.
        val touched = RestaurantArrival.touchRegionMeta(after3, homeMeta.key, base + 2_500L)
        val (after4, evicted4) = RestaurantArrival.upsertRegionMeta(touched, fourth)
        assertEquals(3, after4.size)
        assertEquals(listOf(workMeta), evicted4)
        assertEquals(listOf(fourth.key, homeMeta.key, third.key), after4.map { it.key })

        // Index round-trip and corrupt-input rejection.
        val encoded = RestaurantArrival.encodeRegionIndex(after4)
        assertEquals(after4, RestaurantArrival.decodeRegionIndex(encoded))
        assertTrue(RestaurantArrival.decodeRegionIndex(null).isEmpty())
        assertTrue(RestaurantArrival.decodeRegionIndex("bad-version\n1,2,3,4,5,6,7").isEmpty())
        assertTrue(RestaurantArrival.decodeRegionIndex("idx1\nshort,line").isEmpty())
    }

    @Test fun `updateStationary tracks latest fix separately from origin and guards seeded arrival`() {
        // First fix at Café Sol establishes anchor.
        val s1 = RestaurantArrival.updateStationary(null, cafe.lat, cafe.lon, 20f, base)
        assertNotNull(s1.nextAnchor)
        assertFalse(s1.isStationary)
        assertFalse(s1.moved)

        // Walking 100 m past the café (still within 150 m stationary radius): latestLat/Lon updates,
        // so seedFirstSeenForLatest returns null instead of crediting Café Sol's arrival time!
        val sWalked100m = RestaurantArrival.updateStationary(
            s1.nextAnchor, cafe.lat + 0.0009, cafe.lon, 15f, base + 2 * 60_000L,
        )
        assertTrue(sWalked100m.isStationary)
        assertEquals(cafe.lat, sWalked100m.nextAnchor!!.originLat, 1e-6)
        assertEquals(cafe.lat + 0.0009, sWalked100m.nextAnchor!!.latestLat, 1e-6)
        assertNull(RestaurantArrival.seedFirstSeenForLatest(sWalked100m.nextAnchor!!))

        // Driving 2 km away -> moved=true, resets anchor, not stationary.
        val sMove = RestaurantArrival.updateStationary(sWalked100m.nextAnchor, 51.5254, -0.1278, 20f, base + 4 * 60_000L)
        assertTrue(sMove.moved)
        assertFalse(sMove.isStationary)
        assertEquals(base + 4 * 60_000L, sMove.nextAnchor?.firstSeenMillis)

        // Noisy fix (>200 m) preserves anchor without marking stationary or moved.
        val sNoisy = RestaurantArrival.updateStationary(sMove.nextAnchor, 51.53, -0.1278, 350f, base + 5 * 60_000L)
        assertEquals(sMove.nextAnchor, sNoisy.nextAnchor)
        assertFalse(sNoisy.isStationary)
        assertFalse(sNoisy.moved)

        // Stay within 15 m for 2 min -> stationary AND seedFirstSeenForLatest returns firstSeenMillis.
        val sStopped = RestaurantArrival.updateStationary(sNoisy.nextAnchor, 51.5255, -0.1278, 18f, base + 6 * 60_000L)
        assertTrue(sStopped.isStationary)
        assertEquals(base + 4 * 60_000L, RestaurantArrival.seedFirstSeenForLatest(sStopped.nextAnchor!!))

        // Gap > 45 min starts a fresh anchor without falsely claiming stationary.
        val sGap = RestaurantArrival.updateStationary(sStopped.nextAnchor, 51.5255, -0.1278, 15f, base + 60 * 60_000L)
        assertFalse(sGap.isStationary)
        assertFalse(sGap.moved)
        assertEquals(base + 60 * 60_000L, sGap.nextAnchor?.firstSeenMillis)

        // Non-finite coords leave state unchanged.
        val sNan = RestaurantArrival.updateStationary(sGap.nextAnchor, Double.NaN, -0.12, 15f, base + 61 * 60_000L)
        assertEquals(sGap.nextAnchor, sNan.nextAnchor)
    }

    @Test fun `canAttemptRefresh backs off while stopped in same area and resets in a new area`() {
        assertTrue(RestaurantArrival.canAttemptRefresh(null, 0, null, "1030_-3", base))
        assertFalse(RestaurantArrival.canAttemptRefresh(base, 1, "1030_-3", "1030_-3", base + 4 * 60_000L))
        assertTrue(RestaurantArrival.canAttemptRefresh(base, 1, "1030_-3", "1030_-3", base + 5 * 60_000L))
        assertFalse(RestaurantArrival.canAttemptRefresh(base, 2, "1030_-3", "1030_-3", base + 9 * 60_000L))
        assertTrue(RestaurantArrival.canAttemptRefresh(base, 2, "1030_-3", "1030_-3", base + 10 * 60_000L))
        assertFalse(RestaurantArrival.canAttemptRefresh(base, 5, "1030_-3", "1030_-3", base + 19 * 60_000L))
        assertTrue(RestaurantArrival.canAttemptRefresh(base, 5, "1030_-3", "1030_-3", base + 20 * 60_000L))
        assertTrue(RestaurantArrival.canAttemptRefresh(base, 5, "1030_-3", "1031_-3", base + 1_000L))
        assertNull(RestaurantArrival.retryDelayMillis(0))
        assertEquals(5 * 60_000L, RestaurantArrival.retryDelayMillis(1))
        assertEquals(10 * 60_000L, RestaurantArrival.retryDelayMillis(2))
        assertEquals(20 * 60_000L, RestaurantArrival.retryDelayMillis(3))
        assertNull(RestaurantArrival.retryDelayMillis(4))
        assertTrue(RestaurantArrival.RETRY_BACKOFF_MILLIS.sum() < RestaurantArrival.MAX_STATIONARY_GAP_MILLIS)
    }

    @Test fun `parseOverpassCsv handles nodes, ways, relations, quoted names, and skips header or malformed rows`() {
        val csv = listOf(
            "@type\t@id\t@lat\t@lon\tname",
            "node\t10\t51.5074\t-0.1278\tCafé Sol",
            "way\t10\t51.5085\t-0.1278\t\"Corner \"\"Bistro\"\"\tLondon\"",
            "relation\t11\t51.5090\t-0.1280\tThe Crown",
            "node\t12\t51.5095\t-0.1280\t   ",
            "node\t13\t\t\tNo Coords",
            "node\t14\t99.0\t-0.1280\tOut Of Range",
        ).joinToString("\n")
        val parsed = RestaurantArrival.parseOverpassCsv(csv)
        assertEquals(3, parsed.size)
        assertEquals("Café Sol", parsed[0].name)
        assertEquals("Corner \"Bistro\" London", parsed[1].name)
        assertEquals("The Crown", parsed[2].name)
        assertTrue(parsed[0].id != parsed[1].id)
    }

    @Test fun `encodeRegion and decodeRegion round-trip and reject corrupt input`() {
        val encoded = RestaurantArrival.encodeRegion(region)
        val decoded = RestaurantArrival.decodeRegion(encoded)
        assertEquals(region, decoded)
        assertNull(RestaurantArrival.decodeRegion(""))
        assertNull(RestaurantArrival.decodeRegion("v2,51.5,-0.15,10000,1000"))
        assertNull(RestaurantArrival.decodeRegion("v1,bad,-0.15,10000,1000"))
    }

    @Test fun `evaluate requires 15 minutes of dwell and supports seeded arrival after fresh download`() {
        val d1 = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base,
            currentDwell = null, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(d1.prompt)
        assertEquals(cafe.id, d1.nextDwell?.placeId)

        val dNoisy = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 120f, base + 90_000L,
            currentDwell = d1.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(dNoisy.prompt)
        assertEquals(d1.nextDwell, dNoisy.nextDwell)

        val d2 = RestaurantArrival.evaluate(
            region, cafe.lat + 0.00005, cafe.lon, 12f, base + 14 * 60_000L,
            currentDwell = dNoisy.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(d2.prompt)
        assertNotNull(d2.nextDwell)

        val d3 = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 12f, base + 15 * 60_000L,
            currentDwell = d2.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertEquals(cafe, d3.prompt)
        assertNull(d3.nextDwell)

        val dSeed = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base + 10 * 60_000L,
            currentDwell = null, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            seedFirstSeenMillis = base,
        )
        assertNull(dSeed.prompt)
        assertEquals(base, dSeed.nextDwell?.firstSeenMillis)

        val dSeedPrompt = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base + 15 * 60_000L,
            currentDwell = null, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            seedFirstSeenMillis = base,
        )
        assertEquals(cafe, dSeedPrompt.prompt)
        assertNull(dSeedPrompt.nextDwell)

        val dCool = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 10f, base + 60 * 60_000L,
            currentDwell = d2.nextDwell, lastPromptedAt = base + 15 * 60_000L, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(dCool.prompt)
        assertNull(dCool.nextDwell)

        val dMeal = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 10f, base + 20 * 60_000L,
            currentDwell = d2.nextDwell, lastPromptedAt = null, lastMealActionAt = base + 5 * 60_000L, ignoredPlaceIds = emptySet(),
        )
        assertNull(dMeal.prompt)

        val dIgnored = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 10f, base + 10 * 60_000L,
            currentDwell = null, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = setOf(cafe.id),
        )
        assertNull(dIgnored.prompt)
        assertNull(dIgnored.nextDwell)

        val dLeft = RestaurantArrival.evaluate(
            region, 51.5200, -0.1278, 10f, base + 4 * 60_000L,
            currentDwell = d2.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(dLeft.prompt)
        assertNull(dLeft.nextDwell)

        // Gap > 45 min resets dwell instead of immediately prompting.
        val dGap = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 10f, base + 60 * 60_000L,
            currentDwell = d1.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(dGap.prompt)
        assertEquals(base + 60 * 60_000L, dGap.nextDwell?.firstSeenMillis)

        val dNull = RestaurantArrival.evaluate(
            null, cafe.lat, cafe.lon, 10f, base,
            currentDwell = d1.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
        )
        assertNull(dNull.prompt)
        assertNull(dNull.nextDwell)
    }

    @Test fun `configurable dwell minutes, prompt message normalization, and snooze guard enforce bounds`() {
        assertEquals(listOf(5, 10, 15, 20, 25, 30), RestaurantArrival.DWELL_MINUTE_OPTIONS)
        assertEquals(5, RestaurantArrival.clampDwellMinutes(1))
        assertEquals(15, RestaurantArrival.clampDwellMinutes(15))
        assertEquals(30, RestaurantArrival.clampDwellMinutes(60))
        assertEquals(5 * 60_000L, RestaurantArrival.dwellMillis(2))
        assertEquals(20 * 60_000L, RestaurantArrival.dwellMillis(20))
        assertEquals(30 * 60_000L, RestaurantArrival.dwellMillis(90))

        // planGeofences applies custom dwellMillis (clamped to 5..30 min).
        val customPlan = RestaurantArrival.planGeofences(region, cafe.lat, cafe.lon, emptySet(), dwellMillis = 25 * 60_000L)
        assertEquals(25 * 60_000, customPlan.first().dwellMillis)
        val clampedLow = RestaurantArrival.planGeofences(region, cafe.lat, cafe.lon, emptySet(), dwellMillis = 60_000L)
        assertEquals(5 * 60_000, clampedLow.first().dwellMillis)

        // evaluate respects custom dwellMillis (e.g. 5 min).
        val start = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base,
            currentDwell = null, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            dwellMillis = 5 * 60_000L,
        )
        val at4m = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base + 4 * 60_000L,
            currentDwell = start.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            dwellMillis = 5 * 60_000L,
        )
        assertNull(at4m.prompt)
        val at5m = RestaurantArrival.evaluate(
            region, cafe.lat, cafe.lon, 15f, base + 5 * 60_000L,
            currentDwell = at4m.nextDwell, lastPromptedAt = null, lastMealActionAt = null, ignoredPlaceIds = emptySet(),
            dwellMillis = 5 * 60_000L,
        )
        assertEquals(cafe, at5m.prompt)

        // Prompt message normalization falls back to default when blank and collapses line breaks.
        assertNull(RestaurantArrival.normalizePromptMessage("   \n  "))
        assertEquals(RestaurantArrival.DEFAULT_PROMPT_MESSAGE, RestaurantArrival.resolvePromptMessage(null))
        assertEquals(RestaurantArrival.DEFAULT_PROMPT_MESSAGE, RestaurantArrival.resolvePromptMessage("   "))
        assertEquals("Bolus when food lands", RestaurantArrival.resolvePromptMessage("  Bolus when\nfood lands  "))

        // shouldFireSnooze enforces ignored places, lateness, and meal activity since snoozing.
        val snoozeAt = base + 10 * 60_000L
        assertTrue(RestaurantArrival.shouldFireSnooze(snoozeAt, snoozeAt, cafe.id, emptySet(), lastMealActionAt = base - 1_000L, snoozeSetAtMillis = base))
        assertFalse(RestaurantArrival.shouldFireSnooze(snoozeAt, snoozeAt, cafe.id, setOf(cafe.id), null, base))
        assertFalse(RestaurantArrival.shouldFireSnooze(snoozeAt, snoozeAt + RestaurantArrival.SNOOZE_LATE_MILLIS + 1L, cafe.id, emptySet(), null, base))
        assertFalse(RestaurantArrival.shouldFireSnooze(snoozeAt, snoozeAt, cafe.id, emptySet(), lastMealActionAt = base + 5 * 60_000L, snoozeSetAtMillis = base))
    }
}
