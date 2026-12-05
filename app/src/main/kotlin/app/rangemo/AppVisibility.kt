package app.rangemo

import android.app.Activity
import android.app.Application
import android.os.Bundle
import app.rangemo.core.RangemoLog

/**
 * Whether one of Rangemo's screens is in front (started and not stopped), so a sounding
 * alarm can sound less often while the user is looking at the app (SPEC.md §4.8).
 */
object AppVisibility : Application.ActivityLifecycleCallbacks {
    private var started = 0

    val visible: Boolean get() = started > 0

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) RangemoLog.event("app: in front")
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0) RangemoLog.event("app: in the background")
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
