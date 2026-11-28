package app.steadmo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.steadmo.core.SteadmoLog

/** When the user last acknowledged or heard the very high alarm (OK, Boost, or swipe; SPEC.md §4.18). */
object VeryHighAck {
    private const val PREFS = "very_high_alert"
    private const val KEY_ACK = "acknowledged_at"
    private const val KEY_ALERTED = "last_alerted_at"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ACK, 0L).takeIf { it > 0 }

    fun lastAlerted(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ALERTED, 0L).takeIf { it > 0 }

    fun recordAlert(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ALERTED, at).apply()

    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ACK, at).remove(KEY_ALERTED).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ACK).remove(KEY_ALERTED).apply()
}

/** When the user last acknowledged or heard the stuck-high alert (SPEC.md §4.18). */
object HighAck {
    private const val PREFS = "high_alert"
    private const val KEY_ACK = "acknowledged_at"
    private const val KEY_ALERTED = "last_alerted_at"

    fun get(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ACK, 0L).takeIf { it > 0 }

    fun lastAlerted(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_ALERTED, 0L).takeIf { it > 0 }

    fun recordAlert(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ALERTED, at).apply()

    /** OK, Boost or swipe: quiet Stuck high for 60 minutes (without blocking Very high). */
    fun acknowledge(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ACK, at).remove(KEY_ALERTED).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ACK).remove(KEY_ALERTED).apply()
}

/** OK or swipe on the Very high or Stuck high notifications (SPEC.md §4.18). */
class HighAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val expires = intent.getLongExtra(EXTRA_EXPIRES, Long.MAX_VALUE)
        if ((action == ACTION_VERY_HIGH_DISMISSED || action == ACTION_HIGH_DISMISSED) &&
            System.currentTimeMillis() >= expires - EXPIRY_SLACK_MILLIS
        ) {
            SteadmoLog.event("high: %s timed out with its reading; not an acknowledgement", action)
            return
        }
        val now = System.currentTimeMillis()
        when (action) {
            ACTION_VERY_HIGH_OK, ACTION_VERY_HIGH_DISMISSED -> {
                SteadmoLog.event("very high: acknowledged")
                VeryHighAck.acknowledge(context, now)
                HighAck.acknowledge(context, now)
                StatusNotifier(context).apply {
                    cancelVeryHigh()
                    cancelHigh()
                }
            }
            ACTION_HIGH_OK, ACTION_HIGH_DISMISSED -> {
                SteadmoLog.event("high: acknowledged")
                HighAck.acknowledge(context, now)
                StatusNotifier(context).cancelHigh()
            }
            else -> SteadmoLog.warning("high: ignoring unexpected %s", action)
        }
    }

    companion object {
        const val ACTION_VERY_HIGH_OK = "app.steadmo.VERY_HIGH_OK"
        const val ACTION_VERY_HIGH_DISMISSED = "app.steadmo.VERY_HIGH_DISMISSED"
        const val ACTION_HIGH_OK = "app.steadmo.HIGH_OK"
        const val ACTION_HIGH_DISMISSED = "app.steadmo.HIGH_DISMISSED"
        const val EXTRA_EXPIRES = "expires"

        private const val EXPIRY_SLACK_MILLIS = 5_000L
    }
}
