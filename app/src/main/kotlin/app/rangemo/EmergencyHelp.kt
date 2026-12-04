package app.rangemo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.rangemo.core.RangemoLog

/**
 * Opens the phone's emergency dialer (Pixel / AOSP), falling back to the
 * regular dialer on other OEMs (SPEC.md §4.8, §4.18).
 */
object EmergencyDialer {
    const val ACTION_EMERGENCY_DIALER = "com.android.phone.EmergencyDialer.DIAL"

    fun open(context: Context, phone: String = ""): Boolean {
        val emergency = Intent(ACTION_EMERGENCY_DIALER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(emergency)
            RangemoLog.event("help: opened emergency dialer")
            return true
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "help: no emergency dialer activity; falling back to dialer")
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "help: emergency dialer not accessible; falling back to dialer")
        }
        val trimmed = phone.trim()
        val fallback = Intent(Intent.ACTION_DIAL).apply {
            if (trimmed.isNotEmpty()) data = android.net.Uri.parse("tel:${android.net.Uri.encode(trimmed)}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(fallback)
            RangemoLog.event("help: opened dialer fallback")
            true
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "help: no dialer app available")
            Toast.makeText(context, "No phone app available.", Toast.LENGTH_SHORT).show()
            false
        }
    }
}

/**
 * Cancels notification [id] and acknowledges the matching alarm as a corrective
 * action (quiet for the configured snooze; SPEC.md §4.8, §4.18).
 */
internal fun acknowledgeAlarm(context: Context, id: Int, now: Long = System.currentTimeMillis()) {
    if (id == 0) return
    val notifier = StatusNotifier(context)
    notifier.cancel(id)
    when (id) {
        StatusNotifier.ID_VERY_HIGH -> {
            VeryHighAck.acknowledge(context, now, context.repository.waitMinutes(StatusNotifier.ID_VERY_HIGH, now))
            HighAck.acknowledge(context, now, context.repository.waitMinutes(StatusNotifier.ID_VERY_HIGH, now))
            HighAck.recordBoost(context, now)
            SwipeSnooze.cancel(context, StatusNotifier.ID_VERY_HIGH)
            SwipeSnooze.cancel(context, StatusNotifier.ID_HIGH)
            notifier.cancelHigh()
        }
        StatusNotifier.ID_HIGH -> {
            HighAck.acknowledge(context, now, context.repository.waitMinutes(StatusNotifier.ID_VERY_HIGH, now))
            HighAck.recordBoost(context, now)
            SwipeSnooze.cancel(context, StatusNotifier.ID_HIGH)
        }
        StatusNotifier.ID_LOW -> {
            LowAck.acknowledge(context, now)
            LowAck.recordEaseOff(context, now)
            SwipeSnooze.cancel(context, StatusNotifier.ID_LOW)
        }
        StatusNotifier.ID_URGENT -> {
            UrgentLowAck.acknowledge(context, now)
            LowAck.recordEaseOff(context, now)
            SwipeSnooze.cancel(context, StatusNotifier.ID_URGENT)
        }
    }
}

/**
 * Queues an immediate Help upload to followers when sharing is active and shows a
 * confirmation or failure toast once the initial relay request completes, without
 * delaying [EmergencyDialer.open].
 */
internal fun notifyFollowersOfHelp(context: Context, state: GlucoseState) {
    val appContext = context.applicationContext
    val mainHandler = Handler(Looper.getMainLooper())
    appContext.sharing.requestHelp(state) { sent, willRetry ->
        val message = when {
            sent -> "Help alert sent to followers"
            willRetry -> "Couldn't reach relay for help alert; retrying"
            else -> "Couldn't send help alert to followers"
        }
        mainHandler.post {
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * No-UI trampoline for the Help action on alarm notifications (SPEC.md §4.8, §4.18).
 * Shown over the lock screen so emergency info and calling stay reachable without
 * unlocking the phone, and never gated on the disclaimer. Also alerts followers
 * immediately when sharing is active (`docs/SHARING.md` §6).
 */
class EmergencyHelpActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        RangemoLog.event("help: tapped from notification %s", cancelId)
        repository.recordHelpRequested()
        notifyFollowersOfHelp(this, repository.state.value)
        acknowledgeAlarm(this, cancelId)
        EmergencyDialer.open(this, sharing.familyPhone())
        finish()
    }

    companion object {
        const val EXTRA_CANCEL_NOTIFICATION = "app.rangemo.cancel_notification"
    }
}
