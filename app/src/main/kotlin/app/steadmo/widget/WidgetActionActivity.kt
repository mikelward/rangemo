package app.steadmo.widget

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.steadmo.Camaps
import app.steadmo.Disclaimer
import app.steadmo.HighAck
import app.steadmo.LowAck
import app.steadmo.MainActivity
import app.steadmo.StatusNotifier
import app.steadmo.UrgentLowAck
import app.steadmo.VeryHighAck
import app.steadmo.core.CamapsGoal
import app.steadmo.core.SteadmoLog
import app.steadmo.repository

/**
 * The widget's buttons land here, with no UI of its own, because a widget
 * can't copy to the clipboard or start CamAPS FX itself. Until the
 * disclaimer is accepted, every button opens Steadmo instead.
 */
class WidgetActionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        cancelId.takeIf { it != 0 }?.let { id ->
            val notifier = StatusNotifier(this)
            notifier.cancel(id)
            val now = System.currentTimeMillis()
            when (id) {
                StatusNotifier.ID_VERY_HIGH -> {
                    VeryHighAck.acknowledge(this, now)
                    HighAck.acknowledge(this, now)
                    HighAck.recordBoost(this, now)
                    notifier.cancelHigh()
                }
                StatusNotifier.ID_HIGH -> {
                    HighAck.acknowledge(this, now)
                    HighAck.recordBoost(this, now)
                }
                StatusNotifier.ID_LOW -> {
                    LowAck.acknowledge(this, now)
                    LowAck.recordEaseOff(this, now)
                }
                StatusNotifier.ID_URGENT -> {
                    UrgentLowAck.acknowledge(this, now)
                    LowAck.recordEaseOff(this, now)
                }
            }
        }
        val path = intent.data?.pathSegments.orEmpty()
        SteadmoLog.event("widget: %s", path.joinToString("/"))
        val seen = repository.state.value.camapsPackage
        when {
            !Disclaimer.accepted(this) -> startActivity(Intent(this, MainActivity::class.java))
            path.firstOrNull() == "meal" -> {
                val grams = path.getOrNull(1)?.toIntOrNull()
                if (grams != null) Camaps.openForMeal(this, seen, grams) else Camaps.openForMealEntry(this, seen)
            }
            path == listOf("camaps", "meal") -> {
                if (cancelId == StatusNotifier.ID_ALERT) repository.onBoostTapped()
                Camaps.openForMealEntry(this, seen)
            }
            path == listOf("camaps", "boost") -> {
                if (cancelId != StatusNotifier.ID_VERY_HIGH && cancelId != StatusNotifier.ID_HIGH) {
                    repository.onBoostTapped()
                }
                Camaps.openForMode(this, seen, CamapsGoal.BOOST)
            }
            path == listOf("camaps", "ease-off") -> {
                if (cancelId != StatusNotifier.ID_LOW && cancelId != StatusNotifier.ID_URGENT) {
                    repository.onEaseOffTapped()
                }
                Camaps.openForMode(this, seen, CamapsGoal.EASE_OFF)
            }
            path.firstOrNull() == "camaps" -> Camaps.open(this, seen)
            else -> startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }

    companion object {
        const val SCHEME = "steadmo"
        const val EXTRA_CANCEL_NOTIFICATION = "app.steadmo.cancel_notification"
    }
}
