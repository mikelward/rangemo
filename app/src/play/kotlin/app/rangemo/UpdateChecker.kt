package app.rangemo

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.widget.Toast
import app.rangemo.core.RangemoLog
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Checks Google Play In-App Updates on every app open in `play` builds (SPEC.md §4.15, §5).
 *
 * The overflow menu hides "Get latest version" unless Play reports an update is available,
 * at which point both the overflow button and the menu item show the red dot and tapping
 * launches Google Play's in-app update flow (falling back to Play Store listing).
 */
@Suppress("UNUSED_PARAMETER")
open class UpdateChecker(
    context: Context,
    scope: CoroutineScope,
    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(context.applicationContext),
) {
    private val _updateAvailable = MutableStateFlow(false)
    open val updateAvailable: StateFlow<Boolean> = _updateAvailable.asStateFlow()

    /** Play builds only show "Get latest version" when Play reports an update is available. */
    open val alwaysShowMenuItem: Boolean get() = false

    private val lock = Any()
    private var inFlight = false
    private var skipNext = false

    @Volatile
    private var latestInfo: AppUpdateInfo? = null

    /** Called when the app comes to the foreground; skips the immediate restart after a config change. */
    open fun onAppOpen() {
        val skipped = synchronized(lock) {
            if (skipNext) {
                skipNext = false
                true
            } else {
                false
            }
        }
        if (!skipped) check()
    }

    /** Marks the next [onAppOpen] as a configuration-change recreation so we don't re-query Play. */
    open fun skipNextOpen() {
        synchronized(lock) { skipNext = true }
    }

    /** Queries Google Play for an available update if a check is not already in flight. */
    open fun check() {
        synchronized(lock) {
            skipNext = false
            if (inFlight) return
            inFlight = true
        }
        try {
            appUpdateManager.appUpdateInfo
                .addOnSuccessListener { info ->
                    synchronized(lock) { inFlight = false }
                    val availability = info.updateAvailability()
                    val available = availability == UpdateAvailability.UPDATE_AVAILABLE ||
                        availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
                    latestInfo = if (available) info else null
                    _updateAvailable.value = available
                    RangemoLog.event(
                        "update: Play availability %s, available %s",
                        availability,
                        available,
                    )
                }
                .addOnFailureListener { e ->
                    synchronized(lock) { inFlight = false }
                    RangemoLog.failure(e, "update: Play check failed")
                }
        } catch (e: RuntimeException) {
            synchronized(lock) { inFlight = false }
            RangemoLog.failure(e, "update: Play check couldn't start")
        }
    }

    /**
     * Starts Google Play's immediate in-app update flow when available, falling back to
     * Rangemo's Google Play Store listing if immediate in-app updates are unavailable or fail.
     */
    open fun openUpdate(activity: Activity) {
        val info = latestInfo
        if (info != null && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
            try {
                val started = appUpdateManager.startUpdateFlowForResult(
                    info,
                    activity,
                    AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                    REQUEST_CODE_UPDATE,
                )
                if (started) {
                    RangemoLog.event("update: started Play immediate in-app update")
                    return
                }
            } catch (e: IntentSender.SendIntentException) {
                RangemoLog.failure(e, "update: Play in-app update intent failed; falling back to Play Store")
            } catch (e: RuntimeException) {
                RangemoLog.failure(e, "update: Play in-app update failed; falling back to Play Store")
            }
        }
        openPlayStoreListing(activity)
    }

    private fun openPlayStoreListing(activity: Activity) {
        val pkg = activity.packageName
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
        try {
            RangemoLog.event("update: opening Play Store listing")
            activity.startActivity(marketIntent)
            return
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "update: Play Store app unavailable; opening web listing")
        }
        try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")),
            )
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "update: couldn't open Play Store web listing")
            Toast.makeText(activity, "Couldn't open Google Play.", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val REQUEST_CODE_UPDATE = 9401
    }
}
