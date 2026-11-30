package app.rangemo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.RangemoLog

/** When the user last acted on or snoozed the urgent low alarm (SPEC.md §4.8). */
object UrgentLowAck {
    private const val PREFS = "urgent_low"
    private const val KEY = "acknowledged_at"
    private const val KEY_SNOOZED = "snoozed_at"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY, 0L).takeIf { it > 0 }

    fun snoozedAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SNOOZED, 0L).takeIf { it > 0 }

    fun set(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, at).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY).remove(KEY_SNOOZED).remove(KEY_SINCE).apply()

    private const val KEY_SINCE = "alerting_since"

    /** When the current unacknowledged alarm first sounded, or null. */
    fun alertingSince(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SINCE, 0L).takeIf { it > 0 }

    fun startAlerting(context: Context, at: Long) {
        if (alertingSince(context) == null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SINCE, at).apply()
        }
    }

    /** Treated or Ease-off: quiet for the configured low snooze, and the next alarm starts a new count. */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY, at).remove(KEY_SINCE).apply()

    /** Snooze 5 min or swipe: quiet for 5 minutes without acting. */
    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_SINCE).apply()
}

/** Snooze 5 min on the urgent low alarm, or the alarm swiped away: quiet it for 5 minutes. */
class UrgentLowAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TEST_OK) {
            val id = intent.getIntExtra(EXTRA_TEST_ID, StatusNotifier.ID_URGENT_TEST)
            RangemoLog.event("alerts: test alert %s stopped", id)
            StatusNotifier(context).cancel(id)
            return
        }
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if (intent.action == ACTION_DISMISSED && System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS) {
            // Removed because its reading went stale, not by the user: the next reading may sound again.
            RangemoLog.event("urgent low: timed out with its reading; not a snooze")
            return
        }
        if (context.repository.state.value.swipeSnoozeMinutes == 0) {
            RangemoLog.event("urgent low: swipe snooze is off; keeping alert active")
            context.repository.onSwipeDismissIgnored(StatusNotifier.ID_URGENT)
            return
        }
        RangemoLog.event("urgent low: snoozed by swipe")
        val now = System.currentTimeMillis()
        UrgentLowAck.snooze(context, now)
        context.repository.recordAlertSnoozed("Urgent low", context.repository.state.value.swipeSnoozeMinutes, now)
        StatusNotifier(context).cancelUrgentLow()
    }

    companion object {
        const val ACTION_DISMISSED = "app.rangemo.URGENT_LOW_DISMISSED"
        const val ACTION_TEST_OK = "app.rangemo.URGENT_LOW_TEST_OK"
        const val EXTRA_EXPIRES = "expires"
        const val EXTRA_TEST_ID = "test_id"

        /** The timeout's broadcast can arrive a moment before the expiry Rangemo worked out. */
        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
