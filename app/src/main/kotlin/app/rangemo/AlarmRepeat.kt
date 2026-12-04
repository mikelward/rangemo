package app.rangemo

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.RangemoLog

/**
 * Keeps an alarm sounding until it's answered (SPEC.md §4.8). Android loops
 * an insistent notification's sound, but stops it for good as soon as any
 * other notification plays a sound, CamAPS FX's own alerts included. So while
 * an alarm is still showing, Rangemo posts it again every [INTERVAL_MILLIS],
 * which starts the sound again. Treated, Ease-off, OK or a swipe removes the
 * notification, and that ends the repeats.
 */
object AlarmRepeat {
    const val INTERVAL_MILLIS = 30_000L
    const val EXTRA_ID = "notification_id"
    const val EXTRA_EXPIRES = "expires"
    private const val ACTION = "app.rangemo.ALARM_REPEAT"

    /**
     * Sounds [id] again in [INTERVAL_MILLIS], if it's still showing then and
     * before [expiresAt], when it goes with its reading.
     *
     * With "Alarms & reminders" allowed this is an alarm clock alarm: Android
     * never throttles those, even in Doze, where other exact alarms can be held
     * for up to 15 minutes. Without it, an inexact alarm is the best Rangemo
     * can do; each new reading still sounds the alarm again (SPEC.md §4.8).
     */
    fun arm(context: Context, id: Int, expiresAt: Long, now: Long = System.currentTimeMillis()) {
        val at = now + INTERVAL_MILLIS
        val operation = pending(context, id, expiresAt)
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (alarms.canScheduleExactAlarms()) {
            try {
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, openApp(context)), operation)
                return
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "alarm repeat: exact alarms revoked; setting an inexact one")
            }
        }
        Alarms.set(context, at, operation)
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 99,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** Cancels any pending repeat alarm for [id]. */
    fun cancel(context: Context, id: Int) {
        val existing = PendingIntent.getBroadcast(
            context, 100 + id,
            Intent(context, AlarmRepeatReceiver::class.java).setAction(ACTION).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(existing)
        existing.cancel()
    }

    private fun pending(context: Context, id: Int, expiresAt: Long) = PendingIntent.getBroadcast(
        context, 100 + id,
        Intent(context, AlarmRepeatReceiver::class.java).setAction(ACTION)
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_EXPIRES, expiresAt),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Posts the alarm showing as [id] again so it sounds, keeping its original
     * expiry so it never outlives its reading. Returns whether it was still there.
     */
    fun repeat(context: Context, id: Int, expiresAt: Long, now: Long = System.currentTimeMillis()): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        val shown = manager.activeNotifications.firstOrNull { it.id == id }
        if (shown == null) {
            RangemoLog.event("alarm repeat: %s answered or cleared; stopping", id)
            return false
        }
        val old = shown.notification
        val remaining = expiresAt - now
        if (remaining <= 0) {
            RangemoLog.event("alarm repeat: %s expired with its reading; stopping", id)
            manager.cancel(id)
            AlarmSound.stopIfIdle(context)
            return false
        }
        val refreshed = if (id in StatusNotifier.FOLLOWER_ALARM_IDS) {
            (context.applicationContext as? RangemoApp)?.follower?.refreshedEscalationMessage(now)
        } else {
            null
        }
        if (!AlarmSound.isLooping(context, shown)) {
            if (id in StatusNotifier.FOLLOWER_ALARM_IDS) {
                if (refreshed != null &&
                    (old.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != refreshed.title ||
                        old.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != refreshed.body)
                ) {
                    val updated = Notification.Builder.recoverBuilder(context, old)
                        .setOnlyAlertOnce(true)
                        .setContentTitle(refreshed.title)
                        .setContentText(refreshed.body)
                        .setStyle(Notification.BigTextStyle().bigText(refreshed.body))
                        .build()
                    updated.flags = updated.flags and Notification.FLAG_INSISTENT.inv()
                    manager.notify(id, updated)
                }
                AlarmSound.stopIfIdle(context)
                arm(context, id, expiresAt, now)
                return true
            }
            RangemoLog.event("alarm repeat: %s is no longer looping; stopping", id)
            AlarmSound.stopIfIdle(context)
            return false
        }
        // Rangemo is looping the sound itself: keep that going rather than sound it twice.
        if (AlarmSound.playing) {
            if (refreshed != null &&
                (old.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() != refreshed.title ||
                    old.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() != refreshed.body)
            ) {
                val updated = Notification.Builder.recoverBuilder(context, old)
                    .setOnlyAlertOnce(true)
                    .setContentTitle(refreshed.title)
                    .setContentText(refreshed.body)
                    .setStyle(Notification.BigTextStyle().bigText(refreshed.body))
                    .build()
                manager.notify(id, updated)
            }
            AlarmSound.start(context)
            arm(context, id, expiresAt, now)
            return true
        }
        val again = Notification.Builder.recoverBuilder(context, old)
            .setOnlyAlertOnce(false)
            .apply {
                if (refreshed != null) {
                    setContentTitle(refreshed.title)
                    setContentText(refreshed.body)
                    setStyle(Notification.BigTextStyle().bigText(refreshed.body))
                }
                if (expiresAt != Long.MAX_VALUE) setTimeoutAfter(remaining)
            }
            .build()
        // Started from an alarm, where Android lets a foreground service start. If the loop
        // starts, the notification sounds once so the two don't play over each other.
        again.flags = if (AlarmSound.start(context)) {
            again.flags and Notification.FLAG_INSISTENT.inv()
        } else {
            again.flags or Notification.FLAG_INSISTENT
        }
        RangemoLog.event("alarm repeat: sounding %s again", id)
        manager.notify(id, again)
        arm(context, id, expiresAt, now)
        return true
    }
}

/** Time to sound a still-unanswered alarm again. */
class AlarmRepeatReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AlarmRepeat.EXTRA_ID, -1)
        if (id < 0) {
            RangemoLog.warning("alarm repeat: no notification id; ignoring")
            return
        }
        AlarmRepeat.repeat(context, id, intent.getLongExtra(AlarmRepeat.EXTRA_EXPIRES, Long.MAX_VALUE))
    }
}
