package app.rangemo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import app.rangemo.core.UrgentLow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.RangemoLog
import app.rangemo.core.reading
import app.rangemo.core.value

/**
 * The urgent low alarm, full screen and over the lock screen, once the
 * notification has been ignored for 5 minutes (SPEC.md §4.8).
 */
class UrgentLowActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        RangemoLog.warning("urgent low: full screen shown")
        setContent {
            RangemoTheme {
                val state by repository.state.collectAsStateWithLifecycle()
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(30_000)
                        now = System.currentTimeMillis()
                    }
                }
                val latest = state.latest
                val trend = state.trend
                val lowConfig = state.lowConfig
                // Recovered (or nothing to show): this alarm no longer applies.
                LaunchedEffect(latest, trend, lowConfig) {
                    if (latest == null || !UrgentLow.isUrgent(latest, trend, lowConfig)) {
                        RangemoLog.event("urgent low: full screen closed; no longer urgent")
                        finish()
                    }
                }
                if (latest == null) return@RangemoTheme
                UrgentLowScreen(
                    value = "${state.unit.reading(latest)} ${state.unit.label}",
                    age = age(now - latest.timeMillis),
                    stale = now - latest.timeMillis > STALE_MILLIS,
                    minutesUntilUrgent = UrgentLow.minutesUntil(latest, trend, lowConfig),
                    urgentThreshold = state.unit.value(lowConfig.urgentLowMmol),
                    swipeSnoozeMinutes = state.swipeSnoozeMinutes,
                    urgentLowPrompt = state.alertMessages.urgentLowPrompt(),
                    onTreated = {
                        RangemoLog.event("urgent low: Treated from full screen")
                        repository.recordTreatment(System.currentTimeMillis())
                        finish()
                    },
                    onOk = {
                        RangemoLog.event("urgent low: Snooze %s min from full screen", state.swipeSnoozeMinutes)
                        val snoozeAt = System.currentTimeMillis()
                        UrgentLowAck.snooze(this, snoozeAt)
                        repository.recordAlertSnoozed("Urgent low", state.swipeSnoozeMinutes, snoozeAt)
                        StatusNotifier(this).cancelUrgentLow()
                        finish()
                    },
                    onHelp = {
                        RangemoLog.event("urgent low: Help from full screen")
                        repository.recordHelpRequested()
                        notifyFollowersOfHelp(this, repository.state.value)
                        acknowledgeAlarm(this, StatusNotifier.ID_URGENT)
                        EmergencyDialer.open(this, sharing.familyPhone())
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        /** Like the home screen: older than this, the value greys out. */
        const val STALE_MILLIS = 10 * 60_000L

        fun age(millis: Long): String = (millis / 60_000).let { if (it < 1) "just now" else "$it min ago" }
    }
}

@Composable
internal fun UrgentLowScreen(
    value: String,
    age: String,
    stale: Boolean,
    onTreated: () -> Unit,
    onOk: () -> Unit,
    onHelp: () -> Unit = {},
    minutesUntilUrgent: Int? = null,
    urgentThreshold: String = "3.0",
    swipeSnoozeMinutes: Int = app.rangemo.core.DEFAULT_SWIPE_SNOOZE_MINUTES,
    urgentLowPrompt: String = app.rangemo.core.AlertMessages.DEFAULT_URGENT_LOW,
) {
    val valueColor = if (stale) MaterialTheme.colorScheme.outline else LowColor
    val heading = if (minutesUntilUrgent == null) "Urgent low" else "Urgent low soon"
    val prompt = if (minutesUntilUrgent == null) {
        urgentLowPrompt
    } else {
        "Heading below $urgentThreshold in about $minutesUntilUrgent min. $urgentLowPrompt"
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
      Column(modifier = Modifier.safeDrawingPadding().fillMaxSize()) {
        RangemoAppBar(title = "Rangemo")
        // Scrolls on short screens (landscape), so Treated, Help and Snooze are always reachable.
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
          Column(
              modifier = Modifier
                  .fillMaxWidth()
                  .verticalScroll(rememberScrollState())
                  .heightIn(min = maxHeight)
                  .padding(horizontal = 24.dp, vertical = 16.dp),
              verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
              horizontalAlignment = Alignment.CenterHorizontally,
          ) {
              Text(heading, style = MaterialTheme.typography.headlineMedium, color = LowColor)
              Text(
                  value,
                  fontSize = 64.sp,
                  fontWeight = FontWeight.Bold,
                  color = valueColor,
                  maxLines = 1,
                  softWrap = false,
                  autoSize = TextAutoSize.StepBased(minFontSize = 28.sp, maxFontSize = 64.sp),
              )
              Text(
                  if (stale) "Taken $age, with nothing since. Check your glucose." else age,
                  style = MaterialTheme.typography.titleMedium,
                  textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                  color = if (stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(prompt, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
              Button(
                  onClick = onTreated,
                  modifier = Modifier.fillMaxWidth(),
                  colors = ButtonDefaults.buttonColors(containerColor = LowColor, contentColor = androidx.compose.ui.graphics.Color.White),
              ) { Text("Treated", style = MaterialTheme.typography.titleMedium) }
              OutlinedButton(
                  onClick = onHelp,
                  modifier = Modifier.fillMaxWidth(),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = LowColor),
              ) { Text("Help", style = MaterialTheme.typography.titleMedium) }
              if (swipeSnoozeMinutes > 0) {
                  OutlinedButton(onClick = onOk, modifier = Modifier.fillMaxWidth()) {
                      Text("Snooze $swipeSnoozeMinutes min")
                  }
              }
          }
        }
      }
    }
}
