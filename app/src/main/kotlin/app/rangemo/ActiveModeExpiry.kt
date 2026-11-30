package app.rangemo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.RangemoLog

/**
 * Schedules a non-idle RTC alarm for when an active Boost or Ease-off timer
 * ends (SPEC.md §4.6), independent of widget placement, so the status
 * notification and any widgets clear expired mode state on time.
 */
object ActiveModeExpiry {
    /** Small buffer past `endsAtMillis` so `clock() >= endsAtMillis` when the alarm fires. */
    const val EXPIRY_BUFFER_MILLIS = 5_000L

    fun schedule(context: Context, mode: ActiveCamapsMode?, now: Long = System.currentTimeMillis()) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val op = pending(context)
        if (mode == null || !mode.isActive(now)) {
            alarms.cancel(op)
            return
        }
        val at = mode.endsAtMillis + EXPIRY_BUFFER_MILLIS
        if (alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExact(AlarmManager.RTC, at, op)
                RangemoLog.verbose("mode: exact expiry alarm at %s", at)
                return
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "mode: exact alarms revoked; setting an inexact expiry alarm")
            }
        }
        alarms.set(AlarmManager.RTC, at, op)
        RangemoLog.verbose("mode: expiry alarm at %s", at)
    }

    internal fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ActiveModeExpiryReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Clears expired Boost / Ease-off state from the status notification and widgets. */
class ActiveModeExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RangemoLog.event("mode: expiry alarm fired")
        val app = context.applicationContext
        app.repository.onActiveModeExpired()
        (app as? RangemoApp)?.refreshWidgets()
    }
}
