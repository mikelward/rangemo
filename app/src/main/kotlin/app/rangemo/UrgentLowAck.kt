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
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (prefs.getLong(KEY_SINCE, 0L) <= 0L) putLong(KEY_SINCE, at)
            remove(KEY_SNOOZED)
        }.apply()
    }

    /** Treated or Ease-off: quiet for the configured low snooze, and the next alarm starts a new count. */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY, at).remove(KEY_SINCE).remove(KEY_SNOOZED).apply()

    /** Snooze or swipe: quiet for the configured swipe snooze without acting. */
    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_SINCE).apply()
}

/** Snooze on the urgent low alarm, or the alarm swiped away: quiet it for the configured swipe snooze. */
class UrgentLowAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TEST_OK) {
            val id = intent.getIntExtra(EXTRA_TEST_ID, StatusNotifier.ID_URGENT_TEST)
            RangemoLog.event("alerts: test alert %s stopped", id)
            StatusNotifier(context).cancel(id)
            return
        }
        if (intent.action == ACTION_WAIT) {
            val id = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
            val said = context.repository.onAlertWait(id)
            if (said.isNotEmpty()) android.widget.Toast.makeText(context, said, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if (intent.action == ACTION_DISMISSED && System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS) {
            // Removed because its reading went stale, not by the user: the next reading may sound again.
            RangemoLog.event("urgent low: timed out with its reading; not a snooze")
            return
        }
        context.repository.onAlertSwiped(StatusNotifier.ID_URGENT)
    }

    companion object {
        const val ACTION_DISMISSED = "app.rangemo.URGENT_LOW_DISMISSED"
        const val ACTION_TEST_OK = "app.rangemo.URGENT_LOW_TEST_OK"
        const val ACTION_WAIT = "app.rangemo.ALERT_WAIT"
        const val EXTRA_EXPIRES = "expires"
        const val EXTRA_TEST_ID = "test_id"
        const val EXTRA_NOTIFICATION_ID = "notification_id"

        /** The timeout's broadcast can arrive a moment before the expiry Rangemo worked out. */
        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
