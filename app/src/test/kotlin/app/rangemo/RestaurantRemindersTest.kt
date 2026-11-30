package app.rangemo

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.GeoPoint
import app.rangemo.core.GeofenceSpec
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.RestaurantArrival
import app.rangemo.core.RestaurantPlace
import com.google.android.gms.location.Geofence
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RestaurantRemindersTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: Application
    private lateinit var fakeGeofences: FakeGeofenceDriver
    private val base = 1_700_000_000_000L
    private val cafe = RestaurantPlace(id = 101L, name = "Café Sol", lat = 51.5074, lon = -0.1278)

    private class FakeGeofenceDriver(
        var available: Boolean = true,
        var failNextRegistration: Boolean = false,
    ) : RestaurantGeofenceDriver {
        val registeredHistory = mutableListOf<List<GeofenceSpec>>()
        var removeCount = 0
        var lastIsActive: (() -> Boolean)? = null
        var lastOnFailure: (() -> Unit)? = null

        override fun isAvailable(context: Context): Boolean = available

        override fun replaceGeofences(
            context: Context,
            specs: List<GeofenceSpec>,
            isActive: () -> Boolean,
            onFailure: () -> Unit,
        ) {
            lastIsActive = isActive
            lastOnFailure = onFailure
            if (failNextRegistration) {
                failNextRegistration = false
                onFailure()
                return
            }
            registeredHistory += specs
        }

        override fun removeGeofences(context: Context) {
            removeCount++
        }
    }

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        fakeGeofences = FakeGeofenceDriver()
        RestaurantReminders.clearMemoryCache()
        RestaurantReminders.regionFetcher = OverpassClient::fetchPlaces
        RestaurantReminders.geofenceDriver = fakeGeofences
    }

    @After fun tearDown() {
        RestaurantReminders.suspend(app)
        RestaurantReminders.clearMemoryCache()
        RestaurantReminders.regionFetcher = OverpassClient::fetchPlaces
        RestaurantReminders.geofenceDriver = PlayServicesGeofenceDriver
    }

    private fun grantLocation(background: Boolean = true) {
        val perms = if (background) {
            arrayOf(
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            )
        } else {
            arrayOf(
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
        }
        shadowOf(app).grantPermissions(*perms)
    }

    private fun activeWork(): List<WorkInfo> = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWork("restaurant-cache")
        .get()
        .filter { !it.state.isFinished }

    private fun activeRetryWork(): List<WorkInfo> = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWork(RestaurantReminders.WORK_CACHE_RETRY)
        .get()
        .filter { !it.state.isFinished }

    @Test fun `OverpassClient fetches CSV and falls back to secondary mirror on 429`() {
        var firstHits = 0
        var secondBody = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/primary") { ex ->
            firstHits++
            ex.sendResponseHeaders(429, -1)
            ex.close()
        }
        server.createContext("/mirror") { ex ->
            secondBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val csv = "node\t101\t51.5074\t-0.1278\tCafé Sol\nway\t202\t51.5085\t-0.1278\tBistro".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, csv.size.toLong())
            ex.responseBody.use { it.write(csv) }
        }
        server.createContext("/fail") { ex ->
            ex.sendResponseHeaders(503, -1)
            ex.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val places = OverpassClient.fetchPlaces(
                GeoPoint(51.50, -0.15),
                endpoints = listOf("http://127.0.0.1:1/unreachable", "$baseUrl/primary", "$baseUrl/mirror"),
            )
            assertEquals(1, firstHits)
            assertTrue(secondBody.startsWith("data="))
            assertEquals(2, places.size)
            assertEquals("Café Sol", places[0].name)

            var threw = false
            try {
                OverpassClient.fetchPlaces(GeoPoint(51.50, -0.15), endpoints = listOf("$baseUrl/fail"))
            } catch (_: IOException) {
                threw = true
            }
            assertTrue(threw)

            // Corrupt cached GZIP file is handled gracefully without crashing.
            File(app.filesDir, "restaurant_region_corrupt.tsv.gz").writeText("not-gzip")
            assertNull(RestaurantReminders.loadRegion(app, "corrupt"))
        } finally {
            server.stop(0)
        }
    }

    @Test fun `statusSummary reflects off, permission states, multi-area cache, and errors`() {
        assertEquals("After 15 minutes at a restaurant.", RestaurantReminders.statusSummary(app))

        RestaurantReminders.set(app, true, now = base)
        assertEquals("Needs location permission.", RestaurantReminders.statusSummary(app))

        grantLocation(background = false)
        assertTrue(RestaurantReminders.statusSummary(app).contains("all the time"))

        grantLocation(background = true)
        assertEquals("Waiting for location to download nearby map.", RestaurantReminders.statusSummary(app))

        RestaurantReminders.regionFetcher = { throw IOException("offline") }
        assertFalse(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))
        assertTrue(RestaurantReminders.statusSummary(app).contains("Couldn't reach OpenStreetMap"))

        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base + 1_000L))
        assertEquals("1 places cached nearby.", RestaurantReminders.statusSummary(app))

        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.70, -0.15), initialSeed = true, nowMillis = base + 2_000L))
        assertEquals("2 places cached across 2 areas.", RestaurantReminders.statusSummary(app))
    }

    @Test fun `dynamic geofences prompt on venue DWELL, recenter on bubble EXIT, and download on stopped-bubble DWELL`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))

        // First fix registers dynamic geofences (Café Sol DWELL + exit bubble).
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = base + 10_000L)
        assertTrue(fakeGeofences.registeredHistory.isNotEmpty())
        val specs = fakeGeofences.registeredHistory.last()
        assertEquals(2, specs.size)
        assertEquals("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}", specs[0].id)
        assertEquals(RestaurantArrival.BUBBLE_GEOFENCE_ID, specs[1].id)

        // Play Services fires GEOFENCE_TRANSITION_DWELL for Café Sol -> prompts immediately!
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}"),
            triggerLat = cafe.lat,
            triggerLon = cafe.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base + 4 * 60_000L,
        )
        assertEquals("At Café Sol?", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.title"))

        // Exiting the bubble far away outside cached areas cancels pending work and registers a 500 m stopped bubble.
        val beforeCount = fakeGeofences.registeredHistory.size
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_EXIT,
            requestIds = listOf(RestaurantArrival.BUBBLE_GEOFENCE_ID),
            triggerLat = 52.46,
            triggerLon = -0.15,
            triggerAccuracyMeters = 20f,
            nowMillis = base + 30 * 60_000L,
        )
        assertEquals(beforeCount + 1, fakeGeofences.registeredHistory.size)
        val outsideBubble = fakeGeofences.registeredHistory.last()
        assertEquals(1, outsideBubble.size)
        assertEquals(RestaurantArrival.STOPPED_BUBBLE_RADIUS_METERS, outsideBubble[0].radiusMeters, 0.01f)
        assertTrue(activeWork().isEmpty())

        // Dwelling inside the outside-cache stopped bubble triggers one regional map download.
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf(RestaurantArrival.BUBBLE_GEOFENCE_ID),
            triggerLat = 52.46,
            triggerLon = -0.15,
            triggerAccuracyMeters = 18f,
            nowMillis = base + 32 * 60_000L,
        )
        assertEquals(1, activeWork().size)

        // Bubble DWELL inside an already-fresh cached area re-syncs geofences without queuing a download.
        WorkManager.getInstance(app).cancelUniqueWork("restaurant-cache").result.get()
        val beforeFreshSync = fakeGeofences.registeredHistory.size
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf(RestaurantArrival.BUBBLE_GEOFENCE_ID),
            triggerLat = cafe.lat,
            triggerLon = cafe.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base + 33 * 60_000L,
        )
        assertTrue(fakeGeofences.registeredHistory.size > beforeFreshSync)
        assertTrue(activeWork().isEmpty())

        // Venue DWELL with null triggeringLocation still resolves against the most recent cached region.
        StatusNotifier(app).cancelRestaurantPrompt()
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}"),
            triggerLat = null,
            triggerLon = null,
            triggerAccuracyMeters = null,
            nowMillis = base + 4 * 60 * 60_000L,
        )
        assertEquals("At Café Sol?", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.title"))

        // ENTER transitions are ignored cleanly.
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_ENTER,
            requestIds = listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}"),
            triggerLat = cafe.lat,
            triggerLon = cafe.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base + 4 * 60 * 60_000L + 1_000L,
        )

        // Geofence registration failure or unavailability falls back cleanly without crashing.
        fakeGeofences.failNextRegistration = true
        RestaurantReminders.onLocation(app, 52.48, -0.15, 15f, nowMillis = base + 34 * 60_000L)
        RestaurantReminders.onGeofenceUnavailable(app)
        RestaurantGeofenceReceiver().onReceive(app, Intent("other"))
        RestaurantGeofenceReceiver().onReceive(app, Intent(RestaurantReminders.ACTION_GEOFENCE))
        RestaurantGeofenceReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_GEOFENCE)
                .putExtra("gms_error_code", com.google.android.gms.location.GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE),
        )

        // Verify cachedPlaceCount and missing-permission restore path.
        assertEquals(1, RestaurantReminders.cachedPlaceCount(app))
        assertNull(RestaurantReminders.lastError(app))
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        RestaurantReminders.restore(app, now = base + 36 * 60_000L)
        grantLocation(background = true)

        // Ignoring and clearing places while active re-syncs geofences at the current anchor.
        val countBeforeIgnore = fakeGeofences.registeredHistory.size
        RestaurantReminders.ignorePlace(app, cafe.id)
        assertTrue(fakeGeofences.registeredHistory.size > countBeforeIgnore)
        RestaurantReminders.clearIgnoredPlaces(app)

        // End-to-end RestaurantGeofenceReceiver delivery with a serialized Play Services Geofence parcel.
        val parcelGeofence = PlayServicesGeofenceDriver.buildGeofence(
            GeofenceSpec("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}", cafe.lat, cafe.lon, 65f, RestaurantArrival.DWELL_MILLIS.toInt(), false, cafe.id),
        ) as android.os.Parcelable
        val parcel = android.os.Parcel.obtain()
        val bytes = try {
            parcelGeofence.writeToParcel(parcel, 0)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
        val triggerLoc = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = cafe.lat
            longitude = cafe.lon
            accuracy = 15f
        }
        RestaurantGeofenceReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_GEOFENCE)
                .putExtra("com.google.android.location.intent.extra.transition", Geofence.GEOFENCE_TRANSITION_DWELL)
                .putExtra("com.google.android.location.intent.extra.geofence_list", arrayListOf(bytes))
                .putExtra("com.google.android.location.intent.extra.triggering_location", triggerLoc),
        )

        // Suspending removes geofences.
        val removesBefore = fakeGeofences.removeCount
        RestaurantReminders.suspend(app)
        assertEquals(removesBefore + 1, fakeGeofences.removeCount)
    }

    @Test fun `startTracking rejects stale lastKnownLocation, seeds from fresh fix, and PlayServicesGeofenceDriver builds valid requests`() {
        grantLocation(background = true)
        val lm = app.getSystemService(LocationManager::class.java)
        val stale = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = 50.0
            longitude = -1.0
            accuracy = 15f
            time = base - 2 * 60 * 60_000L
        }
        shadowOf(lm).setLastKnownLocation(LocationManager.FUSED_PROVIDER, stale)

        // Stale lastKnownLocation (>15 min) must NOT arm geofences around the old spot or enqueue a download.
        RestaurantReminders.set(app, true, now = base)
        assertTrue(fakeGeofences.registeredHistory.isEmpty())
        assertTrue(activeWork().isEmpty())

        // Noisy fresh lastKnownLocation (>200 m) and noisy fallback fix must NOT switch to geofence-only tracking either.
        val noisy = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = 50.5
            longitude = -0.5
            accuracy = 800f
            time = base - 30_000L
        }
        shadowOf(lm).setLastKnownLocation(LocationManager.FUSED_PROVIDER, noisy)
        RestaurantReminders.restore(app, now = base)
        RestaurantReminders.onLocation(app, 50.5, -0.5, 800f, nowMillis = base + 5_000L)
        assertTrue(fakeGeofences.registeredHistory.isEmpty())
        assertTrue(activeWork().isEmpty())

        // Fresh lastKnownLocation (<=15 min) enqueues initial seed and arms stopped bubble.
        val fresh = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = cafe.lat
            longitude = cafe.lon
            accuracy = 15f
            time = base - 60_000L
        }
        shadowOf(lm).setLastKnownLocation(LocationManager.FUSED_PROVIDER, fresh)
        RestaurantReminders.restore(app, now = base)
        assertEquals(1, activeWork().size)
        assertEquals(1, fakeGeofences.registeredHistory.last().size)
        assertEquals(RestaurantArrival.BUBBLE_GEOFENCE_ID, fakeGeofences.registeredHistory.last()[0].id)

        // Verify PlayServicesGeofenceDriver request builders cover DWELL+EXIT, DWELL-only, and EXIT-only specs.
        val specs = listOf(
            GeofenceSpec("rangemo:place:1", cafe.lat, cafe.lon, 65f, dwellMillis = RestaurantArrival.DWELL_MILLIS.toInt(), monitorExit = false, placeId = 1L),
            GeofenceSpec(RestaurantArrival.BUBBLE_GEOFENCE_ID, cafe.lat, cafe.lon, 500f, dwellMillis = 60_000, monitorExit = true),
            GeofenceSpec("rangemo:exit", cafe.lat, cafe.lon, 1500f, dwellMillis = null, monitorExit = true),
        )
        val request = PlayServicesGeofenceDriver.buildRequest(specs)
        assertEquals(3, request.geofences.size)
        assertEquals(listOf("rangemo:place:1", RestaurantArrival.BUBBLE_GEOFENCE_ID, "rangemo:exit"), request.geofences.map { it.requestId })
        PlayServicesGeofenceDriver.isAvailable(app)
        PlayServicesGeofenceDriver.replaceGeofences(app, specs, isActive = { true }) {}
        PlayServicesGeofenceDriver.removeGeofences(app)

        // Late async geofence failure after disabling must be ignored and must not restart fallback updates.
        val lateIsActive = fakeGeofences.lastIsActive
        val lateOnFailure = fakeGeofences.lastOnFailure
        assertNotNull(lateIsActive)
        assertNotNull(lateOnFailure)
        assertTrue(lateIsActive!!.invoke())
        RestaurantReminders.set(app, false, now = base + 1_000L)
        assertFalse(lateIsActive.invoke())
        lateOnFailure!!.invoke()
        val pending = android.app.PendingIntent.getBroadcast(
            app,
            60,
            Intent(app, RestaurantLocationReceiver::class.java).setAction(RestaurantReminders.ACTION_LOCATION),
            android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_NO_CREATE,
        )
        assertNull(pending)
    }

    @Test fun `failed download schedules delayed stopped retry and bubble EXIT cancels it`() {
        val now = System.currentTimeMillis()
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = now - 20 * 60_000L)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = now - 20 * 60_000L))

        // Stop in a new city -> download fails -> schedules a delayed stopped retry.
        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now - 2 * 60_000L)
        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now)
        RestaurantReminders.regionFetcher = { throw IOException("503") }
        val coarse = RestaurantArrival.coarseCenter(52.46, -0.15)
        assertFalse(RestaurantReminders.refreshRegionBlocking(app, coarse, initialSeed = false, nowMillis = now))
        assertEquals(1, activeRetryWork().size)

        // Exiting the stopped bubble cancels the delayed retry immediately!
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_EXIT,
            requestIds = listOf(RestaurantArrival.BUBBLE_GEOFENCE_ID),
            triggerLat = 52.50,
            triggerLon = -0.15,
            triggerAccuracyMeters = 20f,
            nowMillis = now + 60_000L,
        )
        assertTrue(activeRetryWork().isEmpty())
    }

    @Test fun `location fix arriving mid-download still arms geofences and evaluates arrival`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        val newPlace = RestaurantPlace(id = 505L, name = "Mid-Download Diner", lat = 52.4600, lon = -0.1500)
        val tStart = base + 10 * 60_000L
        RestaurantReminders.onLocation(app, newPlace.lat, newPlace.lon, 12f, nowMillis = tStart)
        // Simulate a newer location fix arriving while regionFetcher is in flight (lastSeenMillis > download start).
        RestaurantReminders.regionFetcher = {
            RestaurantReminders.onLocation(app, newPlace.lat, newPlace.lon, 12f, nowMillis = tStart + 15 * 60_000L)
            listOf(newPlace)
        }
        val beforeGeofences = fakeGeofences.registeredHistory.size
        assertTrue(
            RestaurantReminders.refreshRegionBlocking(
                app,
                RestaurantArrival.coarseCenter(newPlace.lat, newPlace.lon),
                initialSeed = true,
                nowMillis = tStart + 60_000L,
            ),
        )
        assertTrue(fakeGeofences.registeredHistory.size > beforeGeofences)
        assertEquals(2, fakeGeofences.registeredHistory.last().size)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals("At Mid-Download Diner?", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.title"))
    }

    @Test fun `restore updates persisted anchor from fresh startup fix and venue DWELL refreshes expired cache`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        val oldPlace = RestaurantPlace(id = 601L, name = "Old Café", lat = 51.5074, lon = -0.1278)
        val newPlace = RestaurantPlace(id = 602L, name = "New Bistro", lat = 51.5300, lon = -0.1278)
        RestaurantReminders.regionFetcher = { listOf(oldPlace, newPlace) }

        // Persist an anchor at oldPlace, then move 2.5 km north before process restart.
        RestaurantReminders.onLocation(app, oldPlace.lat, oldPlace.lon, 15f, nowMillis = base)
        val lm = app.getSystemService(LocationManager::class.java)
        val movedFix = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = newPlace.lat
            longitude = newPlace.lon
            accuracy = 15f
            time = base + 5 * 60_000L
        }
        shadowOf(lm).setLastKnownLocation(LocationManager.FUSED_PROVIDER, movedFix)
        RestaurantReminders.restore(app, now = base + 5 * 60_000L)

        // When the map finishes downloading, geofences must center on newPlace (not oldPlace) and never prompt for oldPlace.
        assertTrue(
            RestaurantReminders.refreshRegionBlocking(
                app,
                RestaurantArrival.coarseCenter(newPlace.lat, newPlace.lon),
                initialSeed = true,
                nowMillis = base + 6 * 60_000L,
            ),
        )
        val bubble = fakeGeofences.registeredHistory.last().last()
        assertEquals(newPlace.lat, bubble.lat, 1e-4)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))

        // After the 7-day TTL expires, a venue DWELL confirms a stop and enqueues a refresh for the expired area!
        val afterExpiry = base + RestaurantArrival.CACHE_TTL_MILLIS + 10 * 60_000L
        WorkManager.getInstance(app).cancelUniqueWork("restaurant-cache").result.get()
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${newPlace.id}"),
            triggerLat = newPlace.lat,
            triggerLon = newPlace.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = afterExpiry,
        )
        assertEquals(1, activeWork().size)
        assertEquals("At New Bistro?", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.title"))
    }

    @Test fun `walking past a cafe and stopping 100 m away never falsely prompts when new area map lands`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))

        val newCityCafe = RestaurantPlace(id = 404L, name = "Station Café", lat = 52.4600, lon = -0.1500)
        RestaurantReminders.regionFetcher = { listOf(newCityCafe) }
        val t0 = base + 5 * 60 * 60_000L
        // First fix passes right by Station Café; 2 min later user stops 100 m north of it (still inside 150 m stationary radius).
        RestaurantReminders.onLocation(app, newCityCafe.lat, newCityCafe.lon, 15f, nowMillis = t0)
        RestaurantReminders.onLocation(app, newCityCafe.lat + 0.0009, newCityCafe.lon, 15f, nowMillis = t0 + 2 * 60_000L)

        // Map finishes downloading at t0 + 16 min -> must evaluate latest fix (100 m away), NOT the earlier origin at Station Café!
        assertTrue(
            RestaurantReminders.refreshRegionBlocking(
                app,
                RestaurantArrival.coarseCenter(newCityCafe.lat, newCityCafe.lon),
                initialSeed = false,
                nowMillis = t0 + 16 * 60_000L,
            ),
        )
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
    }

    @Test fun `3-region LRU cache evicts oldest region file from disk`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }

        val centers = listOf(
            GeoPoint(51.50, -0.15),
            GeoPoint(51.70, -0.15),
            GeoPoint(51.90, -0.15),
            GeoPoint(52.10, -0.15),
        )
        centers.forEachIndexed { idx, c ->
            assertTrue(RestaurantReminders.refreshRegionBlocking(app, c, initialSeed = true, nowMillis = base + idx * 10_000L))
        }
        val index = RestaurantReminders.cachedRegionIndex(app)
        assertEquals(3, index.size)
        val evictedKey = RestaurantArrival.regionKey(centers[0])
        assertFalse(index.any { it.key == evictedKey })
        assertFalse(File(app.filesDir, "restaurant_region_$evictedKey.tsv.gz").exists())
        val keptKey = RestaurantArrival.regionKey(centers[3])
        assertTrue(File(app.filesDir, "restaurant_region_$keptKey.tsv.gz").exists())
    }

    @Test fun `traveling never downloads or retries, moving cancels queued work, stopping downloads once`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))

        RestaurantReminders.onLocation(app, 52.40, -0.15, 15f, nowMillis = base + 10 * 60_000L)
        RestaurantReminders.onLocation(app, 52.43, -0.15, 15f, nowMillis = base + 12 * 60_000L)
        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = base + 14 * 60_000L)
        assertTrue(activeWork().isEmpty())

        RestaurantReminders.onLocation(app, 52.4601, -0.15, 15f, nowMillis = base + 16 * 60_000L)
        assertEquals(1, activeWork().size)

        RestaurantReminders.onLocation(app, 52.49, -0.15, 15f, nowMillis = base + 18 * 60_000L)
        assertTrue(activeWork().isEmpty())

        var fetched = 0
        RestaurantReminders.regionFetcher = { fetched++; listOf(cafe) }
        assertTrue(
            RestaurantReminders.refreshRegionBlocking(
                app,
                RestaurantArrival.coarseCenter(52.46, -0.15),
                initialSeed = false,
                nowMillis = base + 19 * 60_000L,
            ),
        )
        assertEquals(0, fetched)
    }

    @Test fun `failed download backs off while stopped and retries only after backoff`() {
        val now = System.currentTimeMillis()
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = now - 20 * 60_000L)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = now - 20 * 60_000L))

        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now - 2 * 60_000L)
        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now)
        assertEquals(1, activeWork().size)

        RestaurantReminders.regionFetcher = { throw IOException("503") }
        val coarse = RestaurantArrival.coarseCenter(52.46, -0.15)
        val worker = TestListenableWorkerBuilder<RestaurantCacheWorker>(app)
            .setInputData(workDataOf(RestaurantReminders.WORK_LAT to coarse.lat, RestaurantReminders.WORK_LON to coarse.lon))
            .build()
        val result = runBlocking { worker.doWork() }
        assertEquals(ListenableWorker.Result.failure(), result)
        WorkManager.getInstance(app).cancelUniqueWork("restaurant-cache").result.get()

        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now + 2 * 60_000L)
        assertTrue(activeWork().isEmpty())

        RestaurantReminders.onLocation(app, 52.46, -0.15, 15f, nowMillis = now + 6 * 60_000L)
        assertEquals(1, activeWork().size)
    }

    @Test fun `fallback dwell prompts with Bolus and Ignore place, seeded arrival prompts at same spot, and meal activity suppresses`() {
        fakeGeofences.available = false
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))

        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = base + 60_000L)
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = base + 16 * 60_000L)
        val posted = nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)
        assertNotNull(posted)
        assertEquals("At Café Sol?", posted.extras.getString("android.title"))
        assertEquals("Tap Bolus when your food arrives.", posted.extras.getString("android.text"))
        assertEquals(0, posted.flags and Notification.FLAG_ONGOING_EVENT)
        assertEquals(listOf("Bolus", "In 10 min", "Ignore place"), posted.actions.map { it.title.toString() })

        RestaurantIgnoreReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_IGNORE)
                .putExtra(RestaurantReminders.EXTRA_PLACE_ID, cafe.id)
                .putExtra(RestaurantReminders.EXTRA_PLACE_NAME, cafe.name),
        )
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        assertEquals(1, RestaurantReminders.ignoredCount(app))
        assertEquals("Ignored Café Sol", ShadowToast.getTextOfLatestToast())

        RestaurantReminders.clearIgnoredPlaces(app)
        assertEquals(0, RestaurantReminders.ignoredCount(app))

        // Seeded arrival at the exact same venue spot prompts immediately when the map lands after 15 min.
        val newCityPlace = RestaurantPlace(id = 303L, name = "Harbor Grill", lat = 52.4600, lon = -0.1500)
        RestaurantReminders.regionFetcher = { listOf(newCityPlace) }
        val t0 = base + 5 * 60 * 60_000L
        RestaurantReminders.onLocation(app, newCityPlace.lat, newCityPlace.lon, 12f, nowMillis = t0)
        RestaurantReminders.onLocation(app, newCityPlace.lat, newCityPlace.lon, 12f, nowMillis = t0 + 2 * 60_000L)
        assertTrue(
            RestaurantReminders.refreshRegionBlocking(
                app,
                RestaurantArrival.coarseCenter(newCityPlace.lat, newCityPlace.lon),
                initialSeed = false,
                nowMillis = t0 + 15 * 60_000L,
            ),
        )
        assertEquals("At Harbor Grill?", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.title"))

        // Recent meal activity (including notification Bolus corrective actions) suppresses prompts for 60 minutes.
        StatusNotifier(app).cancelRestaurantPrompt()
        val tMeal = base + 10 * 60 * 60_000L
        app.repository.recordCorrectiveAction(CorrectiveActionKind.BOLUS, now = tMeal)
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 10f, nowMillis = tMeal + 10 * 60_000L)
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 10f, nowMillis = tMeal + 26 * 60_000L)
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
    }

    @Test fun `receivers, restore, and Follower mode suspension behave safely`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))

        val loc = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = cafe.lat
            longitude = cafe.lon
            accuracy = 15f
        }
        RestaurantLocationReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_LOCATION).putExtra(LocationManager.KEY_LOCATION_CHANGED, loc),
        )
        RestaurantLocationReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_LOCATION)
                .putParcelableArrayListExtra(LocationManager.KEY_LOCATIONS, arrayListOf(loc)),
        )
        RestaurantLocationReceiver().onReceive(app, Intent("other"))
        RestaurantIgnoreReceiver().onReceive(app, Intent("other"))

        RestaurantReminders.restore(app, now = base)
        app.follower.enterFollowerModeUnpaired()
        val worker = TestListenableWorkerBuilder<RestaurantCacheWorker>(app)
            .setInputData(workDataOf(RestaurantReminders.WORK_LAT to 51.5, RestaurantReminders.WORK_LON to -0.15))
            .build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 10f, nowMillis = base + 60_000L)
        RestaurantReminders.onGeofenceTransition(
            app, Geofence.GEOFENCE_TRANSITION_DWELL, listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}"),
            cafe.lat, cafe.lon, 10f, nowMillis = base + 60_000L,
        )
        StatusNotifier(app).showRestaurantPrompt(cafe.id, cafe.name)
        assertNull(shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        assertTrue(activeWork().isEmpty())
        app.follower.switchToPrimary()

        val badWorker = TestListenableWorkerBuilder<RestaurantCacheWorker>(app).build()
        assertEquals(ListenableWorker.Result.failure(), runBlocking { badWorker.doWork() })
    }

    @Test fun `SettingsScreen shows RestaurantDisclosureDialog before enabling`() {
        var enabledCalls = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    restaurantArrivalOn = false,
                    restaurantLocationAllowed = false,
                    onRestaurantArrivalOn = { if (it) enabledCalls++ },
                    initialDialog = "meal_reminder",
                )
            }
        }
        compose.onNodeWithText("Restaurant arrival").performScrollTo().performClick()
        compose.onNodeWithText("Location for restaurant arrival").assertIsDisplayed()
        compose.onNodeWithText("Continue").performClick()
        assertEquals(1, enabledCalls)
    }

    @Test fun `MealReminderDialog exposes background location Allow and ignored places Clear`() {
        var allowBgCalls = 0
        var clearIgnoredCalls = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    restaurantArrivalOn = true,
                    restaurantSummary = "12 places cached nearby.",
                    restaurantNeedsBackground = true,
                    restaurantLocationAllowed = true,
                    ignoredRestaurantCount = 2,
                    onAllowRestaurantBackground = { allowBgCalls++ },
                    onClearIgnoredRestaurants = { clearIgnoredCalls++ },
                    initialDialog = "meal_reminder",
                )
            }
        }
        compose.onNodeWithText("Allow").performScrollTo().performClick()
        compose.onNodeWithText("Clear").performScrollTo().performClick()
        assertEquals(1, allowBgCalls)
        assertEquals(1, clearIgnoredCalls)
    }

    @Test fun `configurable dwell time and prompt message persist, resync geofences, and apply to notifications`() {
        assertEquals(15, RestaurantReminders.dwellMinutes(app))
        assertEquals("After 15 minutes at a restaurant.", RestaurantReminders.statusSummary(app))
        assertEquals(5, RestaurantReminders.setDwellMinutes(app, 2))
        assertEquals("After 5 minutes at a restaurant.", RestaurantReminders.statusSummary(app))
        assertEquals(30, RestaurantReminders.setDwellMinutes(app, 99))
        assertEquals(20, RestaurantReminders.setDwellMinutes(app, 20))
        assertEquals(20, RestaurantReminders.dwellMinutes(app))

        assertNull(RestaurantReminders.promptMessage(app))
        assertEquals(RestaurantArrival.DEFAULT_PROMPT_MESSAGE, RestaurantReminders.resolvedPromptMessage(app))
        assertEquals("Bolus when food arrives!", RestaurantReminders.setPromptMessage(app, "  Bolus when\nfood arrives!  "))
        assertEquals("Bolus when food arrives!", RestaurantReminders.promptMessage(app))
        assertEquals("Bolus when food arrives!", RestaurantReminders.resolvedPromptMessage(app))

        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.regionFetcher = { listOf(cafe) }
        assertTrue(RestaurantReminders.refreshRegionBlocking(app, GeoPoint(51.50, -0.15), initialSeed = true, nowMillis = base))
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = base + 10_000L)
        assertEquals(20 * 60_000, fakeGeofences.registeredHistory.last().first().dwellMillis)

        // Changing dwell time while active immediately re-registers geofences with the new delay.
        val countBefore = fakeGeofences.registeredHistory.size
        RestaurantReminders.setDwellMinutes(app, 10)
        assertEquals(countBefore + 1, fakeGeofences.registeredHistory.size)
        assertEquals(10 * 60_000, fakeGeofences.registeredHistory.last().first().dwellMillis)

        // Geofence DWELL posts the customized notification message.
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        RestaurantReminders.onGeofenceTransition(
            context = app,
            transition = Geofence.GEOFENCE_TRANSITION_DWELL,
            requestIds = listOf("${RestaurantArrival.VENUE_GEOFENCE_PREFIX}${cafe.id}"),
            triggerLat = cafe.lat,
            triggerLon = cafe.lon,
            triggerAccuracyMeters = 15f,
            nowMillis = base + 15 * 60_000L,
        )
        assertEquals("Bolus when food arrives!", nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.text"))

        // Blank message resets cleanly to default; fallback dwell respects custom 5-min wait time.
        assertNull(RestaurantReminders.setPromptMessage(app, "   "))
        assertEquals(RestaurantArrival.DEFAULT_PROMPT_MESSAGE, RestaurantReminders.resolvedPromptMessage(app))
        fakeGeofences.available = false
        RestaurantReminders.setDwellMinutes(app, 5)
        StatusNotifier(app).cancelRestaurantPrompt()
        val tFallback = base + 5 * 60 * 60_000L
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = tFallback)
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = tFallback + 4 * 60_000L)
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        RestaurantReminders.onLocation(app, cafe.lat, cafe.lon, 15f, nowMillis = tFallback + 5 * 60_000L)
        assertEquals(
            RestaurantArrival.DEFAULT_PROMPT_MESSAGE,
            nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)?.extras?.getString("android.text"),
        )
    }

    @Test fun `restaurant prompt snooze schedules alarm, fires after 10 min, restores across restarts, and cancels on bolus or ignore`() {
        grantLocation(background = true)
        RestaurantReminders.set(app, true, now = base)
        RestaurantReminders.setPromptMessage(app, "Dose when plates land.")
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        fun snoozeAlarms() = alarms.scheduledAlarms.filter {
            shadowOf(it.operation).savedIntent.component?.className == RestaurantSnoozeReceiver::class.java.name
        }

        // Post prompt, then tap "In 10 min" via RestaurantSnoozeReceiver.
        StatusNotifier(app).showRestaurantPrompt(cafe.id, cafe.name, RestaurantReminders.resolvedPromptMessage(app))
        assertNotNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        RestaurantSnoozeReceiver().onReceive(
            app,
            Intent(RestaurantReminders.ACTION_SNOOZE)
                .putExtra(RestaurantReminders.EXTRA_PLACE_ID, cafe.id)
                .putExtra(RestaurantReminders.EXTRA_PLACE_NAME, cafe.name)
                .putExtra(RestaurantReminders.EXTRA_SNOOZE_MINUTES, 10),
        )
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        assertEquals(1, snoozeAlarms().size)

        // Restoring keeps a fresh snooze armed; firing it posts the prompt again with custom message.
        RestaurantReminders.restoreSnooze(app, now = System.currentTimeMillis())
        assertEquals(1, snoozeAlarms().size)
        RestaurantSnoozeReceiver().onReceive(app, Intent(RestaurantReminders.ACTION_SNOOZE_FIRE))
        val reposted = nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT)
        assertNotNull(reposted)
        assertEquals("At Café Sol?", reposted.extras.getString("android.title"))
        assertEquals("Dose when plates land.", reposted.extras.getString("android.text"))

        // Recording a bolus cancels a pending snooze so it never fires after eating.
        RestaurantReminders.snooze(app, cafe.id, cafe.name, 10, now = base)
        assertEquals(1, snoozeAlarms().size)
        RestaurantReminders.recordMealActivity(app, now = base + 3 * 60_000L)
        assertTrue(snoozeAlarms().isEmpty())
        RestaurantReminders.fireSnooze(app, now = base + 10 * 60_000L)
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))

        // Ignoring the place cancels a pending snooze; stale snoozes and disabled/follower states drop safely.
        RestaurantReminders.snooze(app, cafe.id, cafe.name, 10, now = base + 60 * 60_000L)
        RestaurantReminders.ignorePlace(app, cafe.id)
        assertTrue(snoozeAlarms().isEmpty())
        RestaurantReminders.clearIgnoredPlaces(app)

        RestaurantReminders.snooze(app, cafe.id, cafe.name, 10, now = base + 2 * 60 * 60_000L)
        RestaurantReminders.restoreSnooze(app, now = base + 4 * 60 * 60_000L)
        assertTrue(snoozeAlarms().isEmpty())

        RestaurantReminders.snooze(app, cafe.id, cafe.name, 10, now = base + 5 * 60 * 60_000L)
        app.follower.enterFollowerModeUnpaired()
        RestaurantReminders.fireSnooze(app, now = base + 5 * 60 * 60_000L + 10 * 60_000L)
        assertNull(nm.getNotification(StatusNotifier.ID_RESTAURANT_PROMPT))
        RestaurantReminders.snooze(app, cafe.id, cafe.name, 10, now = base + 5 * 60 * 60_000L)
        app.follower.switchToPrimary()

        // Receiver ignores unrelated or malformed intents cleanly.
        RestaurantSnoozeReceiver().onReceive(app, Intent("other"))
        RestaurantSnoozeReceiver().onReceive(app, Intent(RestaurantReminders.ACTION_SNOOZE))
    }

    @Test fun `MealReminderDialog lets users configure restaurant wait time and reminder message`() {
        var pickedMinutes: Int? = null
        var savedMessage: String? = "UNCHANGED"
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    restaurantArrivalOn = true,
                    restaurantSummary = "12 places cached nearby.",
                    restaurantDwellMinutes = 15,
                    restaurantPromptMessage = null,
                    restaurantLocationAllowed = true,
                    onRestaurantDwellMinutes = { pickedMinutes = it },
                    onRestaurantPromptMessage = { savedMessage = it },
                    initialDialog = "meal_reminder",
                )
            }
        }
        compose.onNodeWithText("20 min").performScrollTo().performClick()
        assertEquals(20, pickedMinutes)
        compose.onNodeWithText("Reminder message").performScrollTo().performTextReplacement("Bolus when food arrives")
        compose.onNodeWithText("Close").performClick()
        assertEquals("Bolus when food arrives", savedMessage)
    }
}
