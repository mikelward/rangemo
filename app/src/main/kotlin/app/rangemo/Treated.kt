package app.rangemo

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.rangemo.core.RangemoLog
import app.rangemo.core.Treatment

/** "Treated" on a low alert or the urgent low alarm (SPEC.md §4.10). */
class TreatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RangemoLog.event("treated: from a notification")
        val said = context.repository.treatedFromNotification(System.currentTimeMillis())
        // A notification button shows nothing when tapped, so say it registered.
        Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
    }
}

/** The recheck 15 minutes after "Treated" (SPEC.md §4.10). */
class RecheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.repository.state.value.followerMode) return
        RangemoLog.event("treated: recheck alarm")
        context.repository.onTreatmentRecheck()
    }
}

internal object Recheck {
    /**
     * Sets the recheck again on start if it's still ahead: taking away "Alarms
     * & reminders" stops Rangemo and cancels its exact alarms.
     */
    fun restore(context: Context, treatments: List<Long>, now: Long = System.currentTimeMillis()) {
        val last = treatments.maxOrNull() ?: return
        if (last + Treatment.RECHECK_MILLIS > now) {
            RangemoLog.event("treated: restoring the recheck for %s", last + Treatment.RECHECK_MILLIS)
            schedule(context, last)
        }
    }

    fun schedule(context: Context, treatedAt: Long) {
        val pending = PendingIntent.getBroadcast(
            context, 1, Intent(context, RecheckReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        Alarms.set(context, treatedAt + Treatment.RECHECK_MILLIS, pending)
    }

    fun cancel(context: Context) {
        val pending = PendingIntent.getBroadcast(
            context, 1, Intent(context, RecheckReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        context.getSystemService(android.app.AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }
}
