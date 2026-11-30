package app.steadmo.widget

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.steadmo.Camaps
import app.steadmo.Disclaimer
import app.steadmo.MainActivity
import app.steadmo.StatusNotifier
import app.steadmo.acknowledgeAlarm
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
        val path = intent.data?.pathSegments.orEmpty()
        val cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        if (cancelId != 0) {
            val now = System.currentTimeMillis()
            acknowledgeAlarm(this, cancelId, now)
            when (cancelId) {
                StatusNotifier.ID_VERY_HIGH, StatusNotifier.ID_HIGH -> {
                    val kind = if (path == listOf("camaps", "meal")) {
                        app.steadmo.core.CorrectiveActionKind.BOLUS
                    } else {
                        app.steadmo.core.CorrectiveActionKind.BOOST
                    }
                    repository.recordCorrectiveAction(kind, now)
                }
                StatusNotifier.ID_LOW, StatusNotifier.ID_URGENT -> {
                    repository.recordCorrectiveAction(app.steadmo.core.CorrectiveActionKind.EASE_OFF, now)
                }
            }
        }
        SteadmoLog.event("widget: %s", path.joinToString("/"))
        val seen = repository.state.value.camapsPackage
        when {
            !Disclaimer.accepted(this) || repository.state.value.followerMode ->
                startActivity(Intent(this, MainActivity::class.java))
            path.firstOrNull() == "meal" -> {
                val grams = path.getOrNull(1)?.toIntOrNull()
                repository.onBolusTapped(grams)
                if (grams != null) Camaps.openForMeal(this, seen, grams) else Camaps.openForMealEntry(this, seen)
            }
            path == listOf("camaps", "meal") -> {
                if (cancelId == StatusNotifier.ID_ALERT) repository.onBoostTapped()
                if (cancelId != StatusNotifier.ID_VERY_HIGH && cancelId != StatusNotifier.ID_HIGH) {
                    repository.onBolusTapped()
                }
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
