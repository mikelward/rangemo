package app.rangemo

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import app.rangemo.core.RangemoLog
import app.rangemo.widget.WidgetUpdates

/**
 * Checks and recovery hooks that keep Rangemo's listener, alarms and alerts
 * running reliably across Doze, reboots, updates and long stretches without
 * opening the app (SPEC.md §4.17).
 */
object Reliability {
    /** Whether Rangemo is exempt from battery optimizations (no manifest permission needed). */
    fun batteryUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** Whether the alarm volume stream used by urgent low alarms is muted. */
    fun alarmVolumeMuted(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0

    /** Whether Android's "Pause app activity if unused" / permission auto-revoke is off for Rangemo. */
    fun unusedAppRestrictionsDisabled(context: Context): Boolean =
        context.packageManager.isAutoRevokeWhitelisted

    /**
     * Whether Do Not Disturb currently blocks alarms (Total Silence, or Priority
     * mode with Alarms disabled). Uses [NotificationManager.getConsolidatedNotificationPolicy]
     * so no notification policy access permission is needed.
     */
    fun dndBlocksAlarms(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return when (manager.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_NONE -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> {
                if (manager.getNotificationChannel(StatusNotifier.CHANNEL_URGENT)?.canBypassDnd() == true) {
                    return false
                }
                val consolidated: NotificationManager.Policy? = manager.consolidatedNotificationPolicy
                val policy = consolidated ?: try {
                    manager.notificationPolicy
                } catch (e: SecurityException) {
                    RangemoLog.failure(e, "reliability: couldn't read notification policy")
                    null
                }
                policy != null && (policy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) == 0
            }
            else -> false
        }
    }

    /**
     * Whether this device supports Android 16+ Live Updates (promoted
     * notifications) and exposes a settings screen to enable them. Some Android 16
     * builds omit the Live Updates settings activity altogether (so
     * `canPostPromotedNotifications()` always returns false with no toggle).
     */
    fun liveUpdatesSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        return intent.resolveActivity(context.packageManager) != null
    }

    /**
     * Whether Android 16+ Live Updates (promoted notifications) are allowed;
     * true when the device doesn't support Live Updates or has no setting to
     * turn them on, so Rangemo never nags about an unavailable setting (SPEC.md §4.3).
     */
    fun liveUpdatesAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return true
        if (context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()) return true
        return !liveUpdatesSupported(context)
    }

    /** Asks the system to bind [CamapsListener] again when access is granted but it is disconnected. */
    fun requestListenerRebind(context: Context) {
        try {
            NotificationListenerService.requestRebind(ComponentName(context, CamapsListener::class.java))
        } catch (e: RuntimeException) {
            RangemoLog.failure(e, "reliability: couldn't request notification listener rebind")
        }
    }

    /** Re-arms all scheduled alarms and calendar watches after a reboot, update, or permission change. */
    fun restoreAlarms(context: Context) {
        if (context.follower.isFollowerMode()) {
            ActiveModeExpiry.schedule(context, context.repository.state.value.activeMode)
            WidgetUpdates.scheduleStale(context, context.repository.state.value)
            context.follower.pollNow()
            return
        }
        MealReminders.schedule(context)
        MealReminders.restoreSnooze(context)
        CalendarMealReminders.restore(context)
        RestaurantReminders.restore(context)
        WeeklyReports.schedule(context)
        Recheck.restore(context, context.repository.state.value.treatments)
        SwipeSnooze.restore(context, context.repository.state.value.swipeSnoozeMinutes)
        ActiveModeExpiry.schedule(context, context.repository.state.value.activeMode)
        WidgetUpdates.scheduleStale(context, context.repository.state.value)
        SignalWatch.run(context)
    }

    /** Restores alarms and nudges the notification listener if access is granted but not yet bound. */
    fun restoreAfterBootOrUpdate(context: Context) {
        restoreAlarms(context)
        if (context.follower.isFollowerMode()) return
        val access = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(context, CamapsListener::class.java))
        if (access && !context.repository.state.value.listenerConnected) {
            RangemoLog.event("reliability: notification access granted but listener not connected; requesting rebind")
            requestListenerRebind(context)
        }
    }
}

/**
 * Re-arms alarms and nudges [CamapsListener] after a phone reboot or app update,
 * so Rangemo doesn't wait for the user to open it (SPEC.md §4.17).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            RangemoLog.warning("reliability: ignoring unexpected %s", action)
            return
        }
        RangemoLog.event("reliability: %s; restoring alarms and listener", action)
        Reliability.restoreAfterBootOrUpdate(context)
    }
}
