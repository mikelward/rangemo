package app.rangemo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.RangemoLog

/**
 * Wakes Rangemo up when a swipe snooze ends (SPEC.md §4.8, §4.18), so an
 * alert that was swiped away re-sounds after the configured 1–5 minutes even
 * before the next 5-minute CGM reading arrives.
 */
object SwipeSnooze {
    const val EXTRA_ID = "notification_id"
    private const val ACTION = "app.rangemo.SWIPE_SNOOZE_EXPIRED"

    val ALERT_IDS = listOf(
        StatusNotifier.ID_URGENT,
        StatusNotifier.ID_LOW,
        StatusNotifier.ID_VERY_HIGH,
        StatusNotifier.ID_HIGH,
    )

    /** Schedules a re-alert check for [id] at [atMillis], using an alarm-clock alarm when allowed so Doze can't delay it. */
    fun schedule(context: Context, id: Int, atMillis: Long) {
        val operation = pending(context, id)
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (alarms.canScheduleExactAlarms()) {
            try {
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, openApp(context)), operation)
                return
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "swipe snooze: exact alarms revoked; setting an inexact one")
            }
        }
        Alarms.set(context, atMillis, operation)
    }

    /** Cancels any pending swipe-snooze wake-up for [id]. */
    fun cancel(context: Context, id: Int) {
        val existing = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BASE + id,
            Intent(context, SwipeSnoozeReceiver::class.java).setAction(ACTION).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(existing)
        existing.cancel()
    }

    /** Cancels all pending swipe-snooze wake-ups. */
    fun cancelAll(context: Context) {
        ALERT_IDS.forEach { cancel(context, it) }
    }

    /**
     * Re-arms any in-flight swipe snoozes after a reboot, app update, exact-alarm
     * permission change, or swipe-snooze duration change.
     */
    fun restore(context: Context, swipeSnoozeMinutes: Int, now: Long = System.currentTimeMillis()) {
        if (swipeSnoozeMinutes <= 0) {
            cancelAll(context)
            return
        }
        val durationMillis = swipeSnoozeMinutes * 60_000L
        val entries = listOf(
            StatusNotifier.ID_URGENT to UrgentLowAck.snoozedAt(context),
            StatusNotifier.ID_LOW to LowAck.snoozedAt(context),
            StatusNotifier.ID_VERY_HIGH to VeryHighAck.snoozedAt(context),
            StatusNotifier.ID_HIGH to HighAck.snoozedAt(context),
        )
        for ((id, snoozedAt) in entries) {
            val at = snoozedAt?.plus(durationMillis)
            if (at != null && at > now) {
                RangemoLog.event("swipe snooze: restoring alarm %s for %s", id, at)
                schedule(context, id, at)
            } else {
                cancel(context, id)
            }
        }
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context,
        98,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun pending(context: Context, id: Int) = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE_BASE + id,
        Intent(context, SwipeSnoozeReceiver::class.java).setAction(ACTION).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private const val REQUEST_CODE_BASE = 200
}

/** Fires when a swipe snooze ends so the alert sounds again if the user hasn't acted yet. */
class SwipeSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(SwipeSnooze.EXTRA_ID, -1)
        if (id < 0) {
            RangemoLog.warning("swipe snooze: no notification id; ignoring")
            return
        }
        RangemoLog.event("swipe snooze: expired for %s", id)
        context.repository.onSwipeSnoozeExpired(id)
    }
}
