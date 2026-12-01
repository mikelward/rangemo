package app.rangemo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.rangemo.core.RangemoLog

/** When the user last acted on, snoozed, or heard the very high alarm (SPEC.md §4.18). */
object VeryHighAck {
    private const val PREFS = "very_high_alert"
    private const val KEY_ACK = "acknowledged_at"
    private const val KEY_SNOOZED = "snoozed_at"
    private const val KEY_ALERTED = "last_alerted_at"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ACK, 0L).takeIf { it > 0 }

    fun snoozedAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SNOOZED, 0L).takeIf { it > 0 }

    fun lastAlerted(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ALERTED, 0L).takeIf { it > 0 }

    fun recordAlert(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ALERTED, at).remove(KEY_SNOOZED).apply()

    fun clearLastAlerted(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ALERTED).apply()

    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ACK, at).remove(KEY_ALERTED).remove(KEY_SNOOZED).apply()

    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_ALERTED).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACK).remove(KEY_SNOOZED).remove(KEY_ALERTED).apply()
}

/** When the user last acted on, snoozed, or heard the stuck-high alert (SPEC.md §4.18). */
object HighAck {
    private const val PREFS = "high_alert"
    private const val KEY_ACK = "acknowledged_at"
    private const val KEY_SNOOZED = "snoozed_at"
    private const val KEY_BUTTON_SNOOZED = "button_snoozed_at"
    private const val KEY_ALERTED = "last_alerted_at"
    private const val KEY_BOOST = "boost_at"
    private const val KEY_EPISODE_STEP = "episode_step"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ACK, 0L).takeIf { it > 0 }

    fun snoozedAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SNOOZED, 0L).takeIf { it > 0 }

    fun buttonSnoozedAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_BUTTON_SNOOZED, 0L).takeIf { it > 0 }

    fun lastAlerted(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ALERTED, 0L).takeIf { it > 0 }

    fun lastBoost(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_BOOST, 0L).takeIf { it > 0 }

    /** Which progressive troubleshooting step (0 = none yet, 1 = site, 2 = tubing/insulin/ketones) applies in this high episode. */
    fun episodeStep(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_EPISODE_STEP, 0)

    fun recordEpisodeStep(context: Context, step: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_EPISODE_STEP, step).apply()

    fun recordAlert(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ALERTED, at).remove(KEY_SNOOZED).remove(KEY_BUTTON_SNOOZED).apply()

    fun clearLastAlerted(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ALERTED).apply()

    fun recordBoost(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_BOOST, at).apply()

    /** Boost or Treated: quiet Stuck high for the configured high snooze (without blocking Very high). */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ACK, at).remove(KEY_ALERTED).remove(KEY_SNOOZED).remove(KEY_BUTTON_SNOOZED).apply()

    /** Swipe to snooze: quiet Stuck high for the configured swipe snooze (without blocking Very high). */
    fun snooze(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SNOOZED, at).remove(KEY_ALERTED).apply()

    /** Snooze 60 min button: quiet Stuck high for 60 minutes (without blocking Very high). */
    fun snoozeForButton(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_BUTTON_SNOOZED, at).remove(KEY_ALERTED).remove(KEY_SNOOZED).apply()

    fun clear(context: Context, resetEpisode: Boolean = true) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_ACK).remove(KEY_SNOOZED).remove(KEY_BUTTON_SNOOZED).remove(KEY_ALERTED)
            .apply { if (resetEpisode) remove(KEY_EPISODE_STEP) }
            .apply()
}

/**
 * Handles the "Changed" and "Wait" buttons (configured high snooze without opening CamAPS FX)
 * and swiping away (short swipe snooze) on Very high and Stuck high notifications
 * (SPEC.md §4.18).
 */
class HighAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == ACTION_VERY_HIGH_CHANGED || action == ACTION_HIGH_CHANGED) {
            val id = if (action == ACTION_VERY_HIGH_CHANGED) StatusNotifier.ID_VERY_HIGH else StatusNotifier.ID_HIGH
            val said = context.repository.onHighChanged(id)
            Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
            return
        }
        if (action == ACTION_HIGH_WAIT) {
            val said = context.repository.onHighWait()
            Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
            return
        }
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if ((action == ACTION_VERY_HIGH_DISMISSED || action == ACTION_HIGH_DISMISSED) &&
            System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS
        ) {
            RangemoLog.event("high: %s timed out with its reading; not a snooze", action)
            return
        }
        if (context.repository.state.value.swipeSnoozeMinutes == 0) {
            RangemoLog.event("high: swipe snooze is off; keeping alert active")
            when (action) {
                ACTION_VERY_HIGH_DISMISSED -> context.repository.onSwipeDismissIgnored(StatusNotifier.ID_VERY_HIGH)
                ACTION_HIGH_DISMISSED -> context.repository.onSwipeDismissIgnored(StatusNotifier.ID_HIGH)
            }
            return
        }
        val now = System.currentTimeMillis()
        val snoozeMinutes = context.repository.state.value.swipeSnoozeMinutes
        when (action) {
            ACTION_VERY_HIGH_DISMISSED -> {
                RangemoLog.event("very high: snoozed by swipe")
                VeryHighAck.snooze(context, now)
                context.repository.recordAlertSnoozed("Very high", snoozeMinutes, now)
                StatusNotifier(context).cancelVeryHigh()
            }
            ACTION_HIGH_DISMISSED -> {
                RangemoLog.event("high: snoozed by swipe")
                HighAck.snooze(context, now)
                context.repository.recordAlertSnoozed("Stuck high", snoozeMinutes, now)
                StatusNotifier(context).cancelHigh()
            }
            else -> RangemoLog.warning("high: ignoring unexpected %s", action)
        }
    }

    companion object {
        const val ACTION_VERY_HIGH_DISMISSED = "app.rangemo.VERY_HIGH_DISMISSED"
        const val ACTION_HIGH_DISMISSED = "app.rangemo.HIGH_DISMISSED"
        const val ACTION_VERY_HIGH_CHANGED = "app.rangemo.VERY_HIGH_CHANGED"
        const val ACTION_HIGH_CHANGED = "app.rangemo.HIGH_CHANGED"
        const val ACTION_HIGH_WAIT = "app.rangemo.HIGH_WAIT"
        const val EXTRA_EXPIRES = "expires"

        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
