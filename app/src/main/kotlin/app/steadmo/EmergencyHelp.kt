package app.steadmo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.steadmo.core.SteadmoLog

/**
 * Opens the phone's emergency dialer (Pixel / AOSP), falling back to the
 * regular dialer on other OEMs (SPEC.md §4.8, §4.18).
 */
object EmergencyDialer {
    const val ACTION_EMERGENCY_DIALER = "com.android.phone.EmergencyDialer.DIAL"

    fun open(context: Context): Boolean {
        val emergency = Intent(ACTION_EMERGENCY_DIALER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(emergency)
            SteadmoLog.event("help: opened emergency dialer")
            return true
        } catch (e: ActivityNotFoundException) {
            SteadmoLog.failure(e, "help: no emergency dialer activity; falling back to dialer")
        } catch (e: SecurityException) {
            SteadmoLog.failure(e, "help: emergency dialer not accessible; falling back to dialer")
        }
        val fallback = Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(fallback)
            SteadmoLog.event("help: opened dialer fallback")
            true
        } catch (e: ActivityNotFoundException) {
            SteadmoLog.failure(e, "help: no dialer app available")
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
            VeryHighAck.acknowledge(context, now)
            HighAck.acknowledge(context, now)
            HighAck.recordBoost(context, now)
            notifier.cancelHigh()
        }
        StatusNotifier.ID_HIGH -> {
            HighAck.acknowledge(context, now)
            HighAck.recordBoost(context, now)
        }
        StatusNotifier.ID_LOW -> {
            LowAck.acknowledge(context, now)
            LowAck.recordEaseOff(context, now)
        }
        StatusNotifier.ID_URGENT -> {
            UrgentLowAck.acknowledge(context, now)
            LowAck.recordEaseOff(context, now)
        }
    }
}

/**
 * No-UI trampoline for the Help action on alarm notifications (SPEC.md §4.8, §4.18).
 * Shown over the lock screen so emergency info and calling stay reachable without
 * unlocking the phone, and never gated on the disclaimer.
 */
class EmergencyHelpActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        SteadmoLog.event("help: tapped from notification %s", cancelId)
        acknowledgeAlarm(this, cancelId)
        EmergencyDialer.open(this)
        finish()
    }

    companion object {
        const val EXTRA_CANCEL_NOTIFICATION = "app.steadmo.cancel_notification"
    }
}
