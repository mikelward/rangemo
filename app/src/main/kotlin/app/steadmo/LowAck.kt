package app.steadmo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.steadmo.core.SteadmoLog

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
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ALERTED, at).apply()

    fun clearLastAlerted(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ALERTED).apply()

    fun recordEaseOff(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_EASE_OFF, at).apply()

    /** Treated or Ease-off: quiet Low for the configured low snooze (without suppressing Urgent Low). */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ACK, at).remove(KEY_ALERTED).apply()

    /** Snooze 5 min or swipe: quiet Low for 5 minutes (without suppressing Urgent Low). */
    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_ALERTED).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACK).remove(KEY_SNOOZED).remove(KEY_ALERTED).apply()
}

/** Snooze 5 min on the low alarm, or the alarm swiped away: quiet Low for 5 minutes. */
class LowAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if (intent.action == ACTION_DISMISSED && System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS) {
            // Removed because its reading went stale, not by the user: the next reading may sound again.
            SteadmoLog.event("low: timed out with its reading; not a snooze")
            return
        }
        if (context.repository.state.value.swipeSnoozeMinutes == 0) {
            SteadmoLog.event("low: swipe snooze is off; keeping alert active")
            context.repository.onSwipeDismissIgnored(StatusNotifier.ID_LOW)
            return
        }
        SteadmoLog.event("low: snoozed by swipe")
        val now = System.currentTimeMillis()
        LowAck.snooze(context, now)
        context.repository.recordAlertSnoozed("Low", context.repository.state.value.swipeSnoozeMinutes, now)
        StatusNotifier(context).cancelLow()
    }

    companion object {
        const val ACTION_DISMISSED = "app.steadmo.LOW_DISMISSED"
        const val EXTRA_EXPIRES = "expires"

        /** The timeout's broadcast can arrive a moment before the expiry Steadmo worked out. */
        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
