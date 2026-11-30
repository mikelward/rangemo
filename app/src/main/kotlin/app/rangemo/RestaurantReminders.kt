package app.rangemo

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.rangemo.core.CachedRegionMeta
import app.rangemo.core.GeoPoint
import app.rangemo.core.GeofenceSpec
import app.rangemo.core.RestaurantArrival
import app.rangemo.core.RestaurantDwell
import app.rangemo.core.RestaurantPlace
import app.rangemo.core.RestaurantRegion
import app.rangemo.core.StationaryAnchor
import app.rangemo.core.RangemoLog
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Abstraction over Play Services geofencing so unit tests stay deterministic and hermetic. */
internal interface RestaurantGeofenceDriver {
    fun isAvailable(context: Context): Boolean
    fun replaceGeofences(
        context: Context,
        specs: List<GeofenceSpec>,
        isActive: () -> Boolean,
        onFailure: () -> Unit,
    )
    fun removeGeofences(context: Context)
}

/** Play Services [com.google.android.gms.location.GeofencingClient] implementation (exempt from background throttling). */
internal object PlayServicesGeofenceDriver : RestaurantGeofenceDriver {
    private const val REQUEST_CODE_GEOFENCE = 63

    override fun isAvailable(context: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (e: Exception) {
        RangemoLog.failure(e, "restaurants: Play Services check failed")
        false
    }

    internal fun buildGeofence(spec: GeofenceSpec): Geofence {
        val transitions = when {
            spec.dwellMillis != null && spec.monitorExit ->
                Geofence.GEOFENCE_TRANSITION_DWELL or Geofence.GEOFENCE_TRANSITION_EXIT
            spec.dwellMillis != null -> Geofence.GEOFENCE_TRANSITION_DWELL
            else -> Geofence.GEOFENCE_TRANSITION_EXIT
        }
        return Geofence.Builder()
            .setRequestId(spec.id)
            .setCircularRegion(spec.lat, spec.lon, spec.radiusMeters)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(transitions)
            .apply { spec.dwellMillis?.let { setLoiteringDelay(it) } }
            .build()
    }

    internal fun buildRequest(specs: List<GeofenceSpec>): GeofencingRequest = GeofencingRequest.Builder()
        .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_DWELL)
        .addGeofences(specs.map(::buildGeofence))
        .build()

    override fun replaceGeofences(
        context: Context,
        specs: List<GeofenceSpec>,
        isActive: () -> Boolean,
        onFailure: () -> Unit,
    ) {
        if (!isActive() || !RestaurantReminders.foregroundPermitted(context) || specs.isEmpty()) return
        val pending = geofencePendingIntent(context, create = true) ?: return
        val client = LocationServices.getGeofencingClient(context.applicationContext)
        val request = buildRequest(specs)
        client.removeGeofences(pending).addOnCompleteListener {
            if (!isActive()) return@addOnCompleteListener
            try {
                client.addGeofences(request, pending)
                    .addOnSuccessListener {
                        if (!isActive()) {
                            removeGeofences(context)
                            return@addOnSuccessListener
                        }
                        RangemoLog.event("restaurants: registered %s geofences", specs.size)
                    }
                    .addOnFailureListener { e ->
                        if (!isActive()) return@addOnFailureListener
                        RangemoLog.failure(e, "restaurants: geofence registration failed; using fallback")
                        onFailure()
                    }
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "restaurants: geofence permission denied")
                if (isActive()) onFailure()
            }
        }
    }

    override fun removeGeofences(context: Context) {
        val pending = geofencePendingIntent(context, create = false) ?: return
        try {
            LocationServices.getGeofencingClient(context.applicationContext).removeGeofences(pending)
        } catch (e: Exception) {
            RangemoLog.failure(e, "restaurants: couldn't remove geofences")
        }
        pending.cancel()
    }

    private fun geofencePendingIntent(context: Context, create: Boolean): PendingIntent? {
        val flags = PendingIntent.FLAG_MUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE_GEOFENCE,
            Intent(context.applicationContext, RestaurantGeofenceReceiver::class.java)
                .setAction(RestaurantReminders.ACTION_GEOFENCE),
            flags,
        )
    }
}

/**
 * Offline restaurant-arrival pre-bolus reminders (`SPEC.md` §4.22).
 *
 * Opt-in (off by default, Primary mode only). Keeps an on-device LRU cache of up to 3 regional
 * areas (10 km radius around a ~5.5 km coarse grid center) from OpenStreetMap Overpass. Uses
 * Play Services dynamic geofencing (nearest 60 restaurants + 1 exit/stopped bubble) so arrival
 * detection works reliably in ~15 minutes when Rangemo is closed without a foreground service,
 * with automatic fallback to balanced-power `LocationManager` updates on devices without Play
 * Services. Downloads and retries happen only when stopped outside cached areas.
 */
object RestaurantReminders {
    private const val PREFS = "restaurant_reminders"
    private const val CACHE_PREFIX = "restaurant_region_"
    private const val CACHE_SUFFIX = ".tsv.gz"
    private const val WORK_CACHE = "restaurant-cache"
    internal const val WORK_CACHE_RETRY = "restaurant-cache-retry"
    const val ACTION_LOCATION = "app.rangemo.RESTAURANT_LOCATION"
    const val ACTION_GEOFENCE = "app.rangemo.RESTAURANT_GEOFENCE"
    const val ACTION_IGNORE = "app.rangemo.RESTAURANT_IGNORE"
    const val ACTION_SNOOZE = "app.rangemo.RESTAURANT_SNOOZE"
    const val ACTION_SNOOZE_FIRE = "app.rangemo.RESTAURANT_SNOOZE_FIRE"
    const val EXTRA_PLACE_ID = "place_id"
    const val EXTRA_PLACE_NAME = "place_name"
    const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
    private const val KEY_ON = "on"
    private const val KEY_DWELL_MINUTES = "dwell_minutes"
    private const val KEY_PROMPT_MESSAGE = "prompt_message"
    private const val KEY_LAST_PROMPTED = "last_prompted_at"
    private const val KEY_LAST_MEAL_ACTION = "last_meal_action_at"
    private const val KEY_SNOOZE_AT = "snooze_at"
    private const val KEY_SNOOZE_SET_AT = "snooze_set_at"
    private const val KEY_SNOOZE_PLACE_ID = "snooze_place_id"
    private const val KEY_SNOOZE_PLACE_NAME = "snooze_place_name"
    private const val KEY_DWELL_ID = "dwell_place_id"
    private const val KEY_DWELL_NAME = "dwell_place_name"
    private const val KEY_DWELL_FIRST = "dwell_first_seen"
    private const val KEY_DWELL_LAST = "dwell_last_seen"
    private const val KEY_ANCHOR_ORIGIN_LAT = "anchor_origin_lat"
    private const val KEY_ANCHOR_ORIGIN_LON = "anchor_origin_lon"
    private const val KEY_ANCHOR_LATEST_LAT = "anchor_latest_lat"
    private const val KEY_ANCHOR_LATEST_LON = "anchor_latest_lon"
    private const val KEY_ANCHOR_LATEST_ACC = "anchor_latest_acc"
    private const val KEY_ANCHOR_FIRST = "anchor_first_seen"
    private const val KEY_ANCHOR_LAST = "anchor_last_seen"
    private const val KEY_IGNORED = "ignored_place_ids"
    private const val KEY_REGION_INDEX = "region_index"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_LAST_FAILURE_AT = "last_failure_at"
    private const val KEY_FAILURE_COUNT = "failure_count"
    private const val KEY_FAILED_KEY = "failed_region_key"
    private const val REQUEST_CODE_LOCATION = 60
    private const val REQUEST_CODE_PASSIVE = 64
    private const val REQUEST_CODE_SNOOZE_FIRE = 66
    private const val UPDATE_INTERVAL_MILLIS = 2 * 60_000L
    private const val MIN_UPDATE_INTERVAL_MILLIS = 60_000L
    private const val LRU_TOUCH_INTERVAL_MILLIS = 60 * 60_000L
    internal const val WORK_LAT = "coarse_lat"
    internal const val WORK_LON = "coarse_lon"
    internal const val WORK_INITIAL = "initial_seed"

    @Volatile
    private var cachedRegionKey: String? = null

    @Volatile
    private var cachedRegion: RestaurantRegion? = null

    @Volatile
    private var geofencesRegistered: Boolean = false

    private val trackingGeneration = AtomicLong(0L)

    /** Replaced in unit tests so Overpass requests stay hermetic. */
    @Volatile
    internal var regionFetcher: (GeoPoint) -> List<RestaurantPlace> = OverpassClient::fetchPlaces

    /** Replaced in unit tests so Play Services geofencing can be verified hermetically. */
    @Volatile
    internal var geofenceDriver: RestaurantGeofenceDriver = PlayServicesGeofenceDriver

    /**
     * False in the Play build, which leaves out the location permissions until Play allows
     * background location for it (docs/play-store/README.md); everything here then stays off.
     */
    val AVAILABLE: Boolean = BuildConfig.RESTAURANT_ARRIVAL

    fun enabled(context: Context): Boolean = AVAILABLE && prefs(context).getBoolean(KEY_ON, false)

    fun dwellMinutes(context: Context): Int =
        RestaurantArrival.clampDwellMinutes(prefs(context).getInt(KEY_DWELL_MINUTES, RestaurantArrival.DEFAULT_DWELL_MINUTES))

    /** Updates the wait time (5–30 min) and refreshes active geofences with the new dwell delay. */
    fun setDwellMinutes(context: Context, minutes: Int): Int {
        val clamped = RestaurantArrival.clampDwellMinutes(minutes)
        prefs(context).edit().putInt(KEY_DWELL_MINUTES, clamped).apply()
        RangemoLog.event("restaurants: dwell set to %s min", clamped)
        resyncGeofencesAtAnchor(context)
        return clamped
    }

    /** Custom restaurant reminder message, or null when using Rangemo's default wording. */
    fun promptMessage(context: Context): String? =
        RestaurantArrival.normalizePromptMessage(prefs(context).getString(KEY_PROMPT_MESSAGE, null))

    /** Effective notification body shown on restaurant arrival prompts. */
    fun resolvedPromptMessage(context: Context): String =
        RestaurantArrival.resolvePromptMessage(promptMessage(context))

    /** Saves a custom restaurant reminder message (blank resets to default). */
    fun setPromptMessage(context: Context, message: String?): String? {
        val normalized = RestaurantArrival.normalizePromptMessage(message)
        val edit = prefs(context).edit()
        if (normalized == null) edit.remove(KEY_PROMPT_MESSAGE) else edit.putString(KEY_PROMPT_MESSAGE, normalized)
        edit.apply()
        RangemoLog.event("restaurants: prompt message %s", if (normalized == null) "reset to default" else "customized")
        return normalized
    }

    fun foregroundPermitted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun backgroundPermitted(context: Context): Boolean =
        foregroundPermitted(context) &&
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun cachedRegionIndex(context: Context): List<CachedRegionMeta> =
        RestaurantArrival.decodeRegionIndex(prefs(context).getString(KEY_REGION_INDEX, null))

    fun cachedPlaceCount(context: Context): Int = cachedRegionIndex(context).sumOf { it.placeCount }

    fun lastError(context: Context): String? = prefs(context).getString(KEY_LAST_ERROR, null)

    fun ignoredCount(context: Context): Int = ignoredPlaceIds(context).size

    /** Concise status line for the Meal reminder dialog. */
    fun statusSummary(context: Context): String {
        val index = cachedRegionIndex(context)
        val totalPlaces = index.sumOf { it.placeCount }
        return when {
            !enabled(context) -> "After ${dwellMinutes(context)} minutes at a restaurant."
            !foregroundPermitted(context) -> "Needs location permission."
            !backgroundPermitted(context) -> "Allow location all the time to work when Rangemo is closed."
            totalPlaces > 0 && index.size > 1 -> "$totalPlaces places cached across ${index.size} areas."
            totalPlaces > 0 -> "$totalPlaces places cached nearby."
            lastError(context) != null -> "Waiting to download nearby map (${lastError(context)})."
            else -> "Waiting for location to download nearby map."
        }
    }

    /** Turns restaurant arrival reminders on or off (Primary mode only). */
    fun set(context: Context, on: Boolean, now: Long = System.currentTimeMillis()) {
        RangemoLog.event("restaurants: %s", if (on) "on" else "off")
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (!on || context.follower.isFollowerMode()) {
            suspend(context)
            return
        }
        startTracking(context, now)
    }

    /** Re-arms geofencing or fallback location tracking after reboot, update, or returning to Primary mode. */
    fun restore(context: Context, now: Long = System.currentTimeMillis()) {
        if (!enabled(context) || context.follower.isFollowerMode()) {
            suspend(context)
            return
        }
        restoreSnooze(context, now)
        if (!foregroundPermitted(context)) {
            RangemoLog.event("restaurants: location permission missing; not tracking")
            return
        }
        startTracking(context, now)
    }

    /** Suspends geofences, location updates, cache worker, snooze, dwell/anchor state, and notifications without erasing the setting. */
    fun suspend(context: Context) {
        trackingGeneration.incrementAndGet()
        geofencesRegistered = false
        geofenceDriver.removeGeofences(context)
        stopActiveLocationUpdates(context)
        stopPassiveLocationUpdates(context)
        cancelCacheWork(context)
        cancelSnooze(context)
        saveDwell(context, null)
        saveAnchor(context, null)
        StatusNotifier(context).cancelRestaurantPrompt()
    }

    /** Records a Bolus tap or other meal prompt so restaurant arrival stays quiet for an hour. */
    fun recordMealActivity(context: Context, now: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_MEAL_ACTION, now).apply()
        cancelSnooze(context)
    }

    /** Snoozes the current restaurant prompt so it reminds again after [minutes] (default 10 min). */
    fun snooze(
        context: Context,
        placeId: Long,
        placeName: String,
        minutes: Int = RestaurantArrival.SNOOZE_MINUTES,
        now: Long = System.currentTimeMillis(),
        notifier: StatusNotifier = StatusNotifier(context),
    ) {
        notifier.cancelRestaurantPrompt()
        if (!enabled(context) || context.follower.isFollowerMode() || placeId in ignoredPlaceIds(context) || placeName.isBlank()) {
            cancelSnooze(context)
            return
        }
        val snoozeMinutes = minutes.coerceAtLeast(1)
        val at = now + snoozeMinutes * 60_000L
        prefs(context).edit()
            .putLong(KEY_SNOOZE_AT, at)
            .putLong(KEY_SNOOZE_SET_AT, now)
            .putLong(KEY_SNOOZE_PLACE_ID, placeId)
            .putString(KEY_SNOOZE_PLACE_NAME, placeName)
            .apply()
        Alarms.set(context, at, snoozeFirePending(context))
        RangemoLog.event("restaurants: snoozed for %s min", snoozeMinutes)
    }

    /** Fires a previously snoozed restaurant prompt if still enabled, unignored, fresh, and without a newer bolus. */
    fun fireSnooze(
        context: Context,
        now: Long = System.currentTimeMillis(),
        notifier: StatusNotifier = StatusNotifier(context),
    ) {
        val p = prefs(context)
        val at = p.getLong(KEY_SNOOZE_AT, -1L)
        val setAt = p.getLong(KEY_SNOOZE_SET_AT, 0L)
        val placeId = p.getLong(KEY_SNOOZE_PLACE_ID, -1L)
        val placeName = p.getString(KEY_SNOOZE_PLACE_NAME, null)
        clearSnoozePrefs(context)
        if (at < 0L || placeId < 0L || placeName.isNullOrBlank()) return
        if (!enabled(context) || context.follower.isFollowerMode()) {
            RangemoLog.event("restaurants: snooze dropped (off or follower mode)")
            return
        }
        val lastMeal = p.getLong(KEY_LAST_MEAL_ACTION, 0L).takeIf { it > 0L }
        if (!RestaurantArrival.shouldFireSnooze(at, now, placeId, ignoredPlaceIds(context), lastMeal, setAt)) {
            RangemoLog.event("restaurants: skipping snoozed prompt")
            return
        }
        p.edit().putLong(KEY_LAST_PROMPTED, now).apply()
        RangemoLog.event("restaurants: snooze fired; prompting bolus")
        notifier.showRestaurantPrompt(placeId, placeName, resolvedPromptMessage(context))
    }

    /** Re-arms a saved restaurant snooze across reboot or exact-alarm permission changes. */
    fun restoreSnooze(context: Context, now: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val at = p.getLong(KEY_SNOOZE_AT, -1L)
        val setAt = p.getLong(KEY_SNOOZE_SET_AT, 0L)
        val placeId = p.getLong(KEY_SNOOZE_PLACE_ID, -1L)
        val placeName = p.getString(KEY_SNOOZE_PLACE_NAME, null)
        if (at < 0L) return
        val lastMeal = p.getLong(KEY_LAST_MEAL_ACTION, 0L).takeIf { it > 0L }
        val keep = enabled(context) &&
            !context.follower.isFollowerMode() &&
            placeId >= 0L &&
            !placeName.isNullOrBlank() &&
            RestaurantArrival.shouldFireSnooze(at, now, placeId, ignoredPlaceIds(context), lastMeal, setAt)
        if (!keep) {
            RangemoLog.event("restaurants: dropping saved snooze")
            cancelSnooze(context)
            return
        }
        RangemoLog.event("restaurants: restoring snooze for %s", at)
        Alarms.set(context, at, snoozeFirePending(context))
    }

    /** Cancels any pending restaurant snooze alarm and clears saved snooze state. */
    fun cancelSnooze(context: Context) {
        PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE_SNOOZE_FIRE,
            Intent(context.applicationContext, RestaurantSnoozeReceiver::class.java).setAction(ACTION_SNOOZE_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )?.let { pending ->
            context.getSystemService(AlarmManager::class.java).cancel(pending)
            pending.cancel()
        }
        clearSnoozePrefs(context)
    }

    private fun clearSnoozePrefs(context: Context) {
        prefs(context).edit()
            .remove(KEY_SNOOZE_AT)
            .remove(KEY_SNOOZE_SET_AT)
            .remove(KEY_SNOOZE_PLACE_ID)
            .remove(KEY_SNOOZE_PLACE_NAME)
            .apply()
    }

    private fun snoozeFirePending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE_SNOOZE_FIRE,
            Intent(context.applicationContext, RestaurantSnoozeReceiver::class.java).setAction(ACTION_SNOOZE_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Permanently ignores a venue (e.g. a café downstairs from home or work) and refreshes active geofences. */
    fun ignorePlace(context: Context, placeId: Long) {
        val updated = ignoredPlaceIds(context) + placeId
        prefs(context).edit()
            .putStringSet(KEY_IGNORED, updated.map(Long::toString).toSet())
            .apply()
        saveDwell(context, null)
        cancelSnooze(context)
        StatusNotifier(context).cancelRestaurantPrompt()
        RangemoLog.event("restaurants: ignored place (total %s)", updated.size)
        resyncGeofencesAtAnchor(context)
    }

    /** Clears all ignored venues so they can prompt again and refreshes active geofences. */
    fun clearIgnoredPlaces(context: Context) {
        prefs(context).edit().remove(KEY_IGNORED).apply()
        RangemoLog.event("restaurants: cleared ignored places")
        resyncGeofencesAtAnchor(context)
    }

    /**
     * Handles a Play Services geofence transition (`GEOFENCE_TRANSITION_DWELL` or `GEOFENCE_TRANSITION_EXIT`):
     * - Venue `DWELL`: prompts pre-bolus offline (respecting ignore list, cooldown, and recent meal activity).
     * - Bubble `EXIT`: cancels any pending map download while traveling and re-centers dynamic geofences.
     * - Stopped-bubble `DWELL` (outside cached areas): triggers one regional map download for the stopped spot.
     */
    @Synchronized
    fun onGeofenceTransition(
        context: Context,
        transition: Int,
        requestIds: List<String>,
        triggerLat: Double?,
        triggerLon: Double?,
        triggerAccuracyMeters: Float?,
        nowMillis: Long = System.currentTimeMillis(),
        notifier: StatusNotifier = StatusNotifier(context),
    ) {
        if (!enabled(context) || context.follower.isFollowerMode()) {
            suspend(context)
            return
        }
        val hasBubble = RestaurantArrival.BUBBLE_GEOFENCE_ID in requestIds
        val venueIds = requestIds.mapNotNull(RestaurantArrival::parseVenueGeofenceId)

        if (transition == Geofence.GEOFENCE_TRANSITION_EXIT && hasBubble) {
            cancelCacheWork(context)
            val lat = triggerLat?.takeIf(Double::isFinite)
            val lon = triggerLon?.takeIf(Double::isFinite)
            if (lat != null && lon != null) {
                val acc = triggerAccuracyMeters?.takeIf { it.isFinite() && it >= 0f } ?: 30f
                val stationary = RestaurantArrival.updateStationary(loadAnchor(context), lat, lon, acc, nowMillis)
                saveAnchor(context, stationary.nextAnchor)
                val index = cachedRegionIndex(context)
                val covering = RestaurantArrival.findCoveringRegion(index, lat, lon)
                val region = covering?.let { meta ->
                    touchRegionIfNeeded(context, index, meta, nowMillis)
                    loadRegion(context, meta.key)
                }
                syncGeofences(context, region, lat, lon, nowMillis)
            }
            return
        }

        if (transition != Geofence.GEOFENCE_TRANSITION_DWELL) return

        val lat = triggerLat?.takeIf(Double::isFinite)
        val lon = triggerLon?.takeIf(Double::isFinite)
        val index = cachedRegionIndex(context)
        if (hasBubble && lat != null && lon != null) {
            val acc = triggerAccuracyMeters?.takeIf { it.isFinite() && it >= 0f } ?: 30f
            val prev = loadAnchor(context)
            val anchor = StationaryAnchor(
                originLat = prev?.originLat ?: lat,
                originLon = prev?.originLon ?: lon,
                latestLat = lat,
                latestLon = lon,
                latestAccuracyMeters = acc,
                firstSeenMillis = prev?.firstSeenMillis ?: (nowMillis - RestaurantArrival.STATIONARY_MILLIS),
                lastSeenMillis = nowMillis,
            )
            saveAnchor(context, anchor)
            if (RestaurantArrival.needsRegionRefresh(index, lat, lon, nowMillis)) {
                maybeEnqueueRefresh(context, lat, lon, nowMillis)
            } else {
                val covering = RestaurantArrival.findCoveringRegion(index, lat, lon)
                val region = covering?.let { loadRegion(context, it.key) }
                syncGeofences(context, region, lat, lon, nowMillis)
            }
        }

        if (venueIds.isEmpty()) return
        // Venue DWELL also confirms a 15-min stop: refresh if the covering area is expired or near its edge.
        if (!hasBubble && lat != null && lon != null && RestaurantArrival.needsRegionRefresh(index, lat, lon, nowMillis)) {
            val acc = triggerAccuracyMeters?.takeIf { it.isFinite() && it >= 0f } ?: 30f
            val stationary = RestaurantArrival.updateStationary(loadAnchor(context), lat, lon, acc, nowMillis)
            saveAnchor(context, stationary.nextAnchor)
            maybeEnqueueRefresh(context, lat, lon, nowMillis)
        }
        val region = if (lat != null && lon != null) {
            RestaurantArrival.findCoveringRegion(index, lat, lon)?.let { meta ->
                touchRegionIfNeeded(context, index, meta, nowMillis)
                loadRegion(context, meta.key)
            }
        } else {
            index.firstOrNull()?.let { loadRegion(context, it.key) }
        }
        val p = prefs(context)
        val matched = RestaurantArrival.evaluateGeofenceDwell(
            region = region,
            triggeredPlaceIds = venueIds,
            triggerLat = lat,
            triggerLon = lon,
            triggerAccuracyMeters = triggerAccuracyMeters,
            nowMillis = nowMillis,
            lastPromptedAt = p.getLong(KEY_LAST_PROMPTED, 0L).takeIf { it > 0L },
            lastMealActionAt = p.getLong(KEY_LAST_MEAL_ACTION, 0L).takeIf { it > 0L },
            ignoredPlaceIds = ignoredPlaceIds(context),
        ) ?: return
        p.edit().putLong(KEY_LAST_PROMPTED, nowMillis).apply()
        RangemoLog.event("restaurants: geofence dwell matched; prompting bolus")
        notifier.showRestaurantPrompt(matched.id, matched.name, resolvedPromptMessage(context))
    }

    /** Processes a location fix offline against the 3-area LRU cache and stopped-only refresh rules. */
    @Synchronized
    fun onLocation(
        context: Context,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        nowMillis: Long = System.currentTimeMillis(),
        notifier: StatusNotifier = StatusNotifier(context),
    ) {
        if (!enabled(context) || context.follower.isFollowerMode()) {
            suspend(context)
            return
        }
        val stationary = RestaurantArrival.updateStationary(
            previous = loadAnchor(context),
            lat = lat,
            lon = lon,
            accuracyMeters = accuracyMeters,
            nowMillis = nowMillis,
        )
        saveAnchor(context, stationary.nextAnchor)
        if (stationary.moved) {
            cancelCacheWork(context)
        }

        val index = cachedRegionIndex(context)
        if (stationary.isStationary && RestaurantArrival.needsRegionRefresh(index, lat, lon, nowMillis)) {
            maybeEnqueueRefresh(context, lat, lon, nowMillis)
        }

        val covering = RestaurantArrival.findCoveringRegion(index, lat, lon)
        val region = covering?.let { meta ->
            touchRegionIfNeeded(context, index, meta, nowMillis)
            loadRegion(context, meta.key)
        }
        val usableFix = accuracyMeters.isFinite() &&
            accuracyMeters in 0f..RestaurantArrival.MAX_STATIONARY_ACCURACY_METERS
        if (usableFix && (!geofencesRegistered || stationary.moved) && geofenceDriver.isAvailable(context)) {
            syncGeofences(context, region, lat, lon, nowMillis)
        }
        evaluateAndPrompt(context, region, lat, lon, accuracyMeters, nowMillis, seedFirstSeenMillis = null, notifier = notifier)
    }

    /**
     * Downloads and caches restaurants around a coarse center into the 3-area LRU cache.
     * Skips the download if the user has already moved away from that coarse cell (except
     * during initial opt-in seeding when no areas are cached yet).
     */
    internal fun refreshRegionBlocking(
        context: Context,
        coarse: GeoPoint,
        initialSeed: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
        notifier: StatusNotifier = StatusNotifier(context),
    ): Boolean {
        if (!enabled(context) || context.follower.isFollowerMode()) return true
        val targetKey = RestaurantArrival.regionKey(coarse)
        val existingIndex = cachedRegionIndex(context)
        val anchor = loadAnchor(context)
        if (!initialSeed && existingIndex.isNotEmpty()) {
            val stillThere = anchor != null &&
                nowMillis - anchor.lastSeenMillis in 0..RestaurantArrival.MAX_STATIONARY_GAP_MILLIS &&
                RestaurantArrival.regionKey(RestaurantArrival.coarseCenter(anchor.latestLat, anchor.latestLon)) == targetKey
            if (!stillThere) {
                RangemoLog.event("restaurants: moved before map refresh; skipping")
                return true
            }
        }
        return try {
            val places = regionFetcher(coarse)
            val region = RestaurantRegion(
                centerLat = coarse.lat,
                centerLon = coarse.lon,
                radiusMeters = RestaurantArrival.REGION_RADIUS_METERS.toDouble(),
                fetchedAtMillis = nowMillis,
                places = places,
            )
            saveRegion(context, targetKey, region)
            val meta = CachedRegionMeta(
                key = targetKey,
                centerLat = coarse.lat,
                centerLon = coarse.lon,
                radiusMeters = region.radiusMeters,
                fetchedAtMillis = nowMillis,
                lastUsedAtMillis = nowMillis,
                placeCount = places.size,
            )
            val (kept, evicted) = RestaurantArrival.upsertRegionMeta(existingIndex, meta)
            saveRegionIndex(context, kept)
            for (old in evicted) {
                regionFile(context, old.key).delete()
                if (cachedRegionKey == old.key) {
                    cachedRegionKey = null
                    cachedRegion = null
                }
            }
            prefs(context).edit()
                .remove(KEY_LAST_ERROR)
                .remove(KEY_LAST_FAILURE_AT)
                .remove(KEY_FAILURE_COUNT)
                .remove(KEY_FAILED_KEY)
                .apply()
            cancelRetryWork(context)
            RangemoLog.event("restaurants: cached %s places (%s areas)", places.size, kept.size)
            val currentAnchor = loadAnchor(context)
            if (currentAnchor != null) {
                val evalNow = maxOf(nowMillis, currentAnchor.lastSeenMillis)
                val inRegion = RestaurantArrival.distanceMeters(
                    region.centerLat,
                    region.centerLon,
                    currentAnchor.latestLat,
                    currentAnchor.latestLon,
                ) <= region.radiusMeters
                if (inRegion && evalNow - currentAnchor.lastSeenMillis in 0..RestaurantArrival.MAX_DWELL_GAP_MILLIS) {
                    syncGeofences(context, region, currentAnchor.latestLat, currentAnchor.latestLon, evalNow)
                    // Always match against the latest fix, never the earlier stationary origin.
                    evaluateAndPrompt(
                        context = context,
                        region = region,
                        lat = currentAnchor.latestLat,
                        lon = currentAnchor.latestLon,
                        accuracyMeters = currentAnchor.latestAccuracyMeters,
                        nowMillis = evalNow,
                        seedFirstSeenMillis = RestaurantArrival.seedFirstSeenForLatest(currentAnchor),
                        notifier = notifier,
                    )
                }
            }
            true
        } catch (e: Exception) {
            RangemoLog.failure(e, "restaurants: couldn't refresh regional map")
            val p = prefs(context)
            val prevCount = if (p.getString(KEY_FAILED_KEY, null) == targetKey) p.getInt(KEY_FAILURE_COUNT, 0) else 0
            val nextCount = prevCount + 1
            p.edit()
                .putString(KEY_LAST_ERROR, "Couldn't reach OpenStreetMap")
                .putLong(KEY_LAST_FAILURE_AT, nowMillis)
                .putInt(KEY_FAILURE_COUNT, nextCount)
                .putString(KEY_FAILED_KEY, targetKey)
                .apply()
            RestaurantArrival.retryDelayMillis(nextCount)?.let { delay ->
                enqueueStoppedRetry(context, coarse, initialSeed, delay)
            }
            false
        }
    }

    @Synchronized
    private fun evaluateAndPrompt(
        context: Context,
        region: RestaurantRegion?,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        nowMillis: Long,
        seedFirstSeenMillis: Long?,
        notifier: StatusNotifier,
    ) {
        val p = prefs(context)
        val decision = RestaurantArrival.evaluate(
            region = region,
            lat = lat,
            lon = lon,
            accuracyMeters = accuracyMeters,
            nowMillis = nowMillis,
            currentDwell = loadDwell(context),
            lastPromptedAt = p.getLong(KEY_LAST_PROMPTED, 0L).takeIf { it > 0L },
            lastMealActionAt = p.getLong(KEY_LAST_MEAL_ACTION, 0L).takeIf { it > 0L },
            ignoredPlaceIds = ignoredPlaceIds(context),
            seedFirstSeenMillis = seedFirstSeenMillis,
            dwellMillis = RestaurantArrival.dwellMillis(dwellMinutes(context)),
        )
        saveDwell(context, decision.nextDwell)
        val matched = decision.prompt ?: return
        p.edit().putLong(KEY_LAST_PROMPTED, nowMillis).apply()
        RangemoLog.event("restaurants: dwell matched; prompting bolus")
        notifier.showRestaurantPrompt(matched.id, matched.name, resolvedPromptMessage(context))
    }

    @Synchronized
    internal fun loadRegion(context: Context, key: String): RestaurantRegion? {
        if (cachedRegionKey == key && cachedRegion != null) return cachedRegion
        val file = regionFile(context, key)
        if (!file.exists()) return null
        return try {
            val text = GZIPInputStream(file.inputStream().buffered()).use { it.readBytes().toString(Charsets.UTF_8) }
            RestaurantArrival.decodeRegion(text)?.also {
                cachedRegionKey = key
                cachedRegion = it
            }
        } catch (e: Exception) {
            RangemoLog.failure(e, "restaurants: couldn't read cached map")
            null
        }
    }

    @Synchronized
    internal fun saveRegion(context: Context, key: String, region: RestaurantRegion) {
        val target = regionFile(context, key)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            GZIPOutputStream(tmp.outputStream().buffered()).use { out ->
                out.write(RestaurantArrival.encodeRegion(region).toByteArray(Charsets.UTF_8))
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            cachedRegionKey = key
            cachedRegion = region
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    @Synchronized
    internal fun clearMemoryCache() {
        cachedRegionKey = null
        cachedRegion = null
        geofencesRegistered = false
    }

    internal fun onGeofenceUnavailable(context: Context) {
        if (!enabled(context) || context.follower.isFollowerMode()) return
        geofencesRegistered = false
        RangemoLog.warning("restaurants: geofencing unavailable; falling back to location updates")
        startFallbackLocationUpdates(context)
    }

    private fun startTracking(context: Context, now: Long) {
        if (!foregroundPermitted(context)) return
        startPassiveLocationUpdates(context)
        val last = freshLastKnownLocation(context, now)
        val index = cachedRegionIndex(context)
        if (last != null) {
            val stationary = RestaurantArrival.updateStationary(
                previous = loadAnchor(context),
                lat = last.latitude,
                lon = last.longitude,
                accuracyMeters = last.accuracy,
                nowMillis = now,
            )
            saveAnchor(context, stationary.nextAnchor)
            if (stationary.moved) {
                cancelCacheWork(context)
            }
            if (index.isEmpty()) {
                enqueueCacheRefresh(context, RestaurantArrival.coarseCenter(last.latitude, last.longitude), initialSeed = true)
            }
            val region = RestaurantArrival.findCoveringRegion(index, last.latitude, last.longitude)
                ?.let { loadRegion(context, it.key) }
            if (geofenceDriver.isAvailable(context)) {
                syncGeofences(context, region, last.latitude, last.longitude, now)
                return
            }
        }
        startFallbackLocationUpdates(context)
    }

    private fun syncGeofences(
        context: Context,
        region: RestaurantRegion?,
        lat: Double,
        lon: Double,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!enabled(context) || context.follower.isFollowerMode()) return
        if (!foregroundPermitted(context) || !geofenceDriver.isAvailable(context)) return
        val needsRefresh = RestaurantArrival.needsRegionRefresh(cachedRegionIndex(context), lat, lon, nowMillis)
        val specs = RestaurantArrival.planGeofences(
            region = region,
            lat = lat,
            lon = lon,
            ignoredPlaceIds = ignoredPlaceIds(context),
            needsRefresh = needsRefresh,
            dwellMillis = RestaurantArrival.dwellMillis(dwellMinutes(context)),
        )
        if (specs.isEmpty()) return
        stopActiveLocationUpdates(context)
        val gen = trackingGeneration.get()
        val isActive = {
            trackingGeneration.get() == gen &&
                enabled(context) &&
                !context.follower.isFollowerMode()
        }
        geofencesRegistered = true
        geofenceDriver.replaceGeofences(context, specs, isActive = isActive) {
            if (!isActive()) return@replaceGeofences
            geofencesRegistered = false
            startFallbackLocationUpdates(context)
        }
    }

    private fun resyncGeofencesAtAnchor(context: Context) {
        if (!enabled(context) || context.follower.isFollowerMode() || !geofenceDriver.isAvailable(context)) return
        val anchor = loadAnchor(context) ?: return
        val index = cachedRegionIndex(context)
        val region = RestaurantArrival.findCoveringRegion(index, anchor.latestLat, anchor.latestLon)
            ?.let { loadRegion(context, it.key) }
        syncGeofences(context, region, anchor.latestLat, anchor.latestLon)
    }

    private fun startPassiveLocationUpdates(context: Context) {
        if (!enabled(context) || context.follower.isFollowerMode() || !foregroundPermitted(context)) return
        val lm = context.getSystemService(LocationManager::class.java)
        if (!lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) return
        val request = LocationRequest.Builder(UPDATE_INTERVAL_MILLIS)
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MILLIS)
            .setMinUpdateDistanceMeters(20f)
            .setQuality(LocationRequest.QUALITY_LOW_POWER)
            .build()
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_PASSIVE,
            Intent(context, RestaurantLocationReceiver::class.java).setAction(ACTION_LOCATION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        try {
            lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, request, pending)
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "restaurants: passive location permission denied")
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "restaurants: couldn't start passive location updates")
        }
    }

    private fun stopPassiveLocationUpdates(context: Context) {
        val lm = context.getSystemService(LocationManager::class.java)
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_PASSIVE,
            Intent(context, RestaurantLocationReceiver::class.java).setAction(ACTION_LOCATION),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_NO_CREATE,
        )?.let { pending ->
            try {
                lm.removeUpdates(pending)
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "restaurants: couldn't remove passive location updates")
            }
            pending.cancel()
        }
    }

    private fun startFallbackLocationUpdates(context: Context) {
        if (!enabled(context) || context.follower.isFollowerMode() || !foregroundPermitted(context)) return
        val lm = context.getSystemService(LocationManager::class.java)
        val provider = when {
            lm.allProviders.contains(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.allProviders.contains(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.allProviders.contains(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        } ?: run {
            RangemoLog.warning("restaurants: no location provider available")
            return
        }
        val request = LocationRequest.Builder(UPDATE_INTERVAL_MILLIS)
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MILLIS)
            .setMinUpdateDistanceMeters(0f)
            .setQuality(LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
            .build()
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_LOCATION,
            Intent(context, RestaurantLocationReceiver::class.java).setAction(ACTION_LOCATION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        try {
            lm.requestLocationUpdates(provider, request, pending)
            RangemoLog.event("restaurants: fallback tracking started via %s", provider)
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "restaurants: location permission denied")
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "restaurants: couldn't start location tracking")
        }
    }

    private fun stopActiveLocationUpdates(context: Context) {
        val lm = context.getSystemService(LocationManager::class.java)
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_LOCATION,
            Intent(context, RestaurantLocationReceiver::class.java).setAction(ACTION_LOCATION),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_NO_CREATE,
        )?.let { pending ->
            try {
                lm.removeUpdates(pending)
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "restaurants: couldn't remove location updates")
            }
            pending.cancel()
        }
    }

    /** Returns the newest last-known fix only if it is within [RestaurantArrival.MAX_LAST_KNOWN_AGE_MILLIS]. */
    private fun freshLastKnownLocation(context: Context, now: Long): Location? {
        if (!foregroundPermitted(context)) return null
        val lm = context.getSystemService(LocationManager::class.java)
        return listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER,
        ).mapNotNull { provider ->
            try {
                if (lm.allProviders.contains(provider)) lm.getLastKnownLocation(provider) else null
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "restaurants: couldn't read last known location")
                null
            }
        }
            .filter {
                it.time > 0L &&
                    now - it.time in 0..RestaurantArrival.MAX_LAST_KNOWN_AGE_MILLIS &&
                    it.accuracy.isFinite() &&
                    it.accuracy in 0f..RestaurantArrival.MAX_STATIONARY_ACCURACY_METERS
            }
            .maxByOrNull { it.time }
    }

    private fun maybeEnqueueRefresh(context: Context, lat: Double, lon: Double, nowMillis: Long) {
        val coarse = RestaurantArrival.coarseCenter(lat, lon)
        val targetKey = RestaurantArrival.regionKey(coarse)
        val p = prefs(context)
        val allowed = RestaurantArrival.canAttemptRefresh(
            lastFailureAtMillis = p.getLong(KEY_LAST_FAILURE_AT, 0L).takeIf { it > 0L },
            consecutiveFailures = p.getInt(KEY_FAILURE_COUNT, 0),
            failedCoarseKey = p.getString(KEY_FAILED_KEY, null),
            targetCoarseKey = targetKey,
            nowMillis = nowMillis,
        )
        if (allowed) {
            enqueueCacheRefresh(context, coarse, initialSeed = false)
        }
    }

    private fun regionFile(context: Context, key: String): File =
        File(context.applicationContext.filesDir, "$CACHE_PREFIX$key$CACHE_SUFFIX")

    private fun saveRegionIndex(context: Context, regions: List<CachedRegionMeta>) {
        prefs(context).edit()
            .putString(KEY_REGION_INDEX, RestaurantArrival.encodeRegionIndex(regions))
            .apply()
    }

    private fun touchRegionIfNeeded(
        context: Context,
        index: List<CachedRegionMeta>,
        meta: CachedRegionMeta,
        nowMillis: Long,
    ) {
        val isFront = index.firstOrNull()?.key == meta.key
        if (isFront && nowMillis - meta.lastUsedAtMillis in 0 until LRU_TOUCH_INTERVAL_MILLIS) return
        saveRegionIndex(context, RestaurantArrival.touchRegionMeta(index, meta.key, nowMillis))
    }

    private fun enqueueCacheRefresh(context: Context, coarse: GeoPoint, initialSeed: Boolean) {
        if (!WorkManager.isInitialized()) return
        cancelRetryWork(context)
        val req = OneTimeWorkRequestBuilder<RestaurantCacheWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setInputData(
                workDataOf(
                    WORK_LAT to coarse.lat,
                    WORK_LON to coarse.lon,
                    WORK_INITIAL to initialSeed,
                ),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_CACHE, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * Schedules a single delayed retry while stopped (5, 10, or 20 min) so Play Services
     * geofence-only tracking retries after a transient Overpass error without polling; moving
     * away (bubble EXIT or fallback movement) cancels this work immediately.
     */
    private fun enqueueStoppedRetry(context: Context, coarse: GeoPoint, initialSeed: Boolean, delayMillis: Long) {
        if (!WorkManager.isInitialized()) return
        val req = OneTimeWorkRequestBuilder<RestaurantCacheWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    WORK_LAT to coarse.lat,
                    WORK_LON to coarse.lon,
                    WORK_INITIAL to initialSeed,
                ),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_CACHE_RETRY, ExistingWorkPolicy.REPLACE, req)
    }

    private fun cancelRetryWork(context: Context) {
        if (WorkManager.isInitialized()) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_CACHE_RETRY)
        }
    }

    private fun cancelCacheWork(context: Context) {
        if (WorkManager.isInitialized()) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(WORK_CACHE)
            wm.cancelUniqueWork(WORK_CACHE_RETRY)
        }
    }

    private fun loadAnchor(context: Context): StationaryAnchor? {
        val p = prefs(context)
        val first = p.getLong(KEY_ANCHOR_FIRST, 0L)
        val last = p.getLong(KEY_ANCHOR_LAST, 0L)
        if (first <= 0L || last <= 0L) return null
        val originLat = Double.fromBits(p.getLong(KEY_ANCHOR_ORIGIN_LAT, Double.NaN.toRawBits()))
        val originLon = Double.fromBits(p.getLong(KEY_ANCHOR_ORIGIN_LON, Double.NaN.toRawBits()))
        val latestLat = Double.fromBits(p.getLong(KEY_ANCHOR_LATEST_LAT, Double.NaN.toRawBits()))
        val latestLon = Double.fromBits(p.getLong(KEY_ANCHOR_LATEST_LON, Double.NaN.toRawBits()))
        if (!originLat.isFinite() || !originLon.isFinite() || !latestLat.isFinite() || !latestLon.isFinite()) return null
        val acc = p.getFloat(KEY_ANCHOR_LATEST_ACC, 0f)
        return StationaryAnchor(originLat, originLon, latestLat, latestLon, acc, first, last)
    }

    private fun saveAnchor(context: Context, anchor: StationaryAnchor?) {
        val edit = prefs(context).edit()
        if (anchor == null) {
            edit.remove(KEY_ANCHOR_ORIGIN_LAT)
                .remove(KEY_ANCHOR_ORIGIN_LON)
                .remove(KEY_ANCHOR_LATEST_LAT)
                .remove(KEY_ANCHOR_LATEST_LON)
                .remove(KEY_ANCHOR_LATEST_ACC)
                .remove(KEY_ANCHOR_FIRST)
                .remove(KEY_ANCHOR_LAST)
        } else {
            edit.putLong(KEY_ANCHOR_ORIGIN_LAT, anchor.originLat.toRawBits())
                .putLong(KEY_ANCHOR_ORIGIN_LON, anchor.originLon.toRawBits())
                .putLong(KEY_ANCHOR_LATEST_LAT, anchor.latestLat.toRawBits())
                .putLong(KEY_ANCHOR_LATEST_LON, anchor.latestLon.toRawBits())
                .putFloat(KEY_ANCHOR_LATEST_ACC, anchor.latestAccuracyMeters)
                .putLong(KEY_ANCHOR_FIRST, anchor.firstSeenMillis)
                .putLong(KEY_ANCHOR_LAST, anchor.lastSeenMillis)
        }
        edit.apply()
    }

    private fun loadDwell(context: Context): RestaurantDwell? {
        val p = prefs(context)
        val id = p.getLong(KEY_DWELL_ID, -1L)
        if (id < 0L) return null
        val name = p.getString(KEY_DWELL_NAME, null) ?: return null
        val first = p.getLong(KEY_DWELL_FIRST, 0L)
        val last = p.getLong(KEY_DWELL_LAST, 0L)
        if (first <= 0L || last <= 0L) return null
        return RestaurantDwell(id, name, first, last)
    }

    private fun saveDwell(context: Context, dwell: RestaurantDwell?) {
        val edit = prefs(context).edit()
        if (dwell == null) {
            edit.remove(KEY_DWELL_ID)
                .remove(KEY_DWELL_NAME)
                .remove(KEY_DWELL_FIRST)
                .remove(KEY_DWELL_LAST)
        } else {
            edit.putLong(KEY_DWELL_ID, dwell.placeId)
                .putString(KEY_DWELL_NAME, dwell.placeName)
                .putLong(KEY_DWELL_FIRST, dwell.firstSeenMillis)
                .putLong(KEY_DWELL_LAST, dwell.lastSeenMillis)
        }
        edit.apply()
    }

    private fun ignoredPlaceIds(context: Context): Set<Long> =
        prefs(context).getStringSet(KEY_IGNORED, null).orEmpty().mapNotNull(String::toLongOrNull).toSet()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Downloads regional eating venues from public OpenStreetMap Overpass mirrors ($0/mo, no API key). */
internal object OverpassClient {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
    private val DEFAULT_ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )

    fun fetchPlaces(
        coarse: GeoPoint,
        endpoints: List<String> = DEFAULT_ENDPOINTS,
    ): List<RestaurantPlace> {
        val query = RestaurantArrival.overpassQuery(coarse)
        val body = "data=${URLEncoder.encode(query, Charsets.UTF_8)}".toByteArray(Charsets.UTF_8)
        var lastError: IOException? = null
        for ((idx, endpoint) in endpoints.withIndex()) {
            val conn = (URI(endpoint).toURL().openConnection() as HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                conn.setRequestProperty("User-Agent", "Rangemo/${BuildConfig.VERSION_NAME} (Android)")
                conn.setRequestProperty("Accept", "text/csv, text/plain")
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    RangemoLog.warning("restaurants: Overpass mirror #%s returned HTTP %s", idx + 1, code)
                    lastError = IOException("Overpass HTTP $code")
                    continue
                }
                val bytes = readBounded(conn.inputStream, MAX_RESPONSE_BYTES)
                return RestaurantArrival.parseOverpassCsv(bytes.toString(Charsets.UTF_8))
            } catch (e: IOException) {
                RangemoLog.failure(e, "restaurants: Overpass mirror #%s failed", idx + 1)
                lastError = e
            } finally {
                conn.disconnect()
            }
        }
        throw lastError ?: IOException("Overpass request failed")
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray = stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Overpass response exceeded $maxBytes bytes")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
}

/** Receives Play Services dynamic geofence transitions (`DWELL` for venues/stopped bubble, `EXIT` to re-center). */
class RestaurantGeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RestaurantReminders.ACTION_GEOFENCE) return
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            RangemoLog.warning("restaurants: geofence error %s", event.errorCode)
            if (event.errorCode == GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE) {
                RestaurantReminders.onGeofenceUnavailable(context.applicationContext)
            }
            return
        }
        val requestIds = event.triggeringGeofences?.map { it.requestId }.orEmpty()
        if (requestIds.isEmpty()) return
        val loc = event.triggeringLocation
        RestaurantReminders.onGeofenceTransition(
            context = context.applicationContext,
            transition = event.geofenceTransition,
            requestIds = requestIds,
            triggerLat = loc?.latitude,
            triggerLon = loc?.longitude,
            triggerAccuracyMeters = loc?.accuracy,
        )
    }
}

/** Receives passive or fallback location updates for offline restaurant dwell checks. */
class RestaurantLocationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RestaurantReminders.ACTION_LOCATION) return
        val location = intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java)
            ?: intent.getParcelableArrayListExtra(LocationManager.KEY_LOCATIONS, Location::class.java)?.lastOrNull()
            ?: return
        RestaurantReminders.onLocation(
            context = context.applicationContext,
            lat = location.latitude,
            lon = location.longitude,
            accuracyMeters = location.accuracy,
        )
    }
}

/** Handles tapping "Ignore place" on a restaurant bolus prompt. */
class RestaurantIgnoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RestaurantReminders.ACTION_IGNORE) return
        val placeId = intent.getLongExtra(RestaurantReminders.EXTRA_PLACE_ID, -1L)
        if (placeId < 0L) return
        RestaurantReminders.ignorePlace(context.applicationContext, placeId)
        val name = intent.getStringExtra(RestaurantReminders.EXTRA_PLACE_NAME).orEmpty().trim()
        val msg = if (name.isNotEmpty()) "Ignored $name" else "Place ignored"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
}

/** Handles tapping "In 10 min" on a restaurant reminder and firing the snoozed reminder alarm. */
class RestaurantSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            RestaurantReminders.ACTION_SNOOZE -> {
                val placeId = intent.getLongExtra(RestaurantReminders.EXTRA_PLACE_ID, -1L)
                val name = intent.getStringExtra(RestaurantReminders.EXTRA_PLACE_NAME).orEmpty().trim()
                val minutes = intent.getIntExtra(RestaurantReminders.EXTRA_SNOOZE_MINUTES, RestaurantArrival.SNOOZE_MINUTES)
                if (placeId < 0L || name.isEmpty()) return
                RestaurantReminders.snooze(context.applicationContext, placeId, name, minutes)
            }
            RestaurantReminders.ACTION_SNOOZE_FIRE -> {
                RestaurantReminders.fireSnooze(context.applicationContext)
            }
        }
    }
}

/**
 * Downloads a 10 km OpenStreetMap restaurant cache around a coarse grid center.
 * On failure, [RestaurantReminders.refreshRegionBlocking] schedules a bounded delayed retry
 * (5, 10, 20 min) that is cancelled immediately if the user moves away (bubble EXIT or movement).
 */
class RestaurantCacheWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!RestaurantReminders.enabled(applicationContext) || applicationContext.follower.isFollowerMode()) {
            RestaurantReminders.suspend(applicationContext)
            return Result.success()
        }
        val lat = inputData.getDouble(RestaurantReminders.WORK_LAT, Double.NaN)
        val lon = inputData.getDouble(RestaurantReminders.WORK_LON, Double.NaN)
        val initialSeed = inputData.getBoolean(RestaurantReminders.WORK_INITIAL, false)
        if (!lat.isFinite() || !lon.isFinite()) return Result.failure()
        val ok = withContext(Dispatchers.IO) {
            RestaurantReminders.refreshRegionBlocking(applicationContext, GeoPoint(lat, lon), initialSeed = initialSeed)
        }
        return if (ok) Result.success() else Result.failure()
    }
}
