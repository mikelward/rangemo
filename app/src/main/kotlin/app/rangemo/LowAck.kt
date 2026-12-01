package app.rangemo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.RangemoLog

/** When the user last acted on, snoozed, or heard the low alarm (SPEC.md §4.8). */
object LowAck {
    private const val PREFS = "low_alert"
    private const val KEY_ACK = "acknowledged_at"
    private const val KEY_SNOOZED = "snoozed_at"
    private const val KEY_ALERTED = "last_alerted_at"
    private const val KEY_EASE_OFF = "ease_off_at"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ACK, 0L).takeIf { it > 0 }

    fun snoozedAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SNOOZED, 0L).takeIf { it > 0 }

    fun lastAlerted(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ALERTED, 0L).takeIf { it > 0 }

    fun lastEaseOff(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_EASE_OFF, 0L).takeIf { it > 0 }

    fun recordAlert(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ALERTED, at).remove(KEY_SNOOZED).apply()

    fun clearLastAlerted(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ALERTED).apply()

    fun recordEaseOff(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_EASE_OFF, at).apply()

    /** Treated or Ease-off: quiet Low for the configured low snooze (without suppressing Urgent Low). */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ACK, at).remove(KEY_ALERTED).remove(KEY_SNOOZED).apply()

    /** Swipe to snooze: quiet Low for the configured swipe snooze (without suppressing Urgent Low). */
    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_ALERTED).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACK).remove(KEY_SNOOZED).remove(KEY_ALERTED).apply()
}

/** Swiping the low alarm away: quiet Low for the configured swipe snooze. */
class LowAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if (intent.action == ACTION_DISMISSED && System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS) {
            // Removed because its reading went stale, not by the user: the next reading may sound again.
            RangemoLog.event("low: timed out with its reading; not a snooze")
            return
        }
        context.repository.onAlertSwiped(StatusNotifier.ID_LOW)
    }

    companion object {
        const val ACTION_DISMISSED = "app.rangemo.LOW_DISMISSED"
        const val EXTRA_EXPIRES = "expires"

        /** The timeout's broadcast can arrive a moment before the expiry Rangemo worked out. */
        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
