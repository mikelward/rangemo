package app.rangemo

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowerEscalationPolicy
import app.rangemo.core.RangemoLog
import kotlinx.coroutines.delay

/**
 * Full-screen read-only follower alarm shown over the lock screen for Help and
 * escalated Urgent low alerts (`docs/SHARING.md` §6).
 *
 * Observes live [GlucoseRepository.state] and [FollowerSyncManager.activeEscalation],
 * refreshes reading age and unanswered duration every 30 seconds, and closes
 * automatically as soon as the alert recovers, is dismissed, or Follower mode ends.
 */
class FollowerAlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        RangemoLog.warning("follower: full-screen alert shown")
        setContent {
            RangemoTheme(fontSize = rememberRangemoFontSize()) {
                val state by repository.state.collectAsStateWithLifecycle()
                val followerState by follower.uiState.collectAsStateWithLifecycle()
                val active by follower.activeEscalation.collectAsStateWithLifecycle()
                var now by remember { mutableLongStateOf(follower.nowMillis()) }
                LaunchedEffect(state.latest, active) {
                    now = follower.nowMillis()
                }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(REFRESH_MILLIS)
                        now = follower.nowMillis()
                    }
                }
                val fullScreenActive = active?.takeIf {
                    it.tier == EscalationTier.HELP_REQUESTED || it.tier == EscalationTier.URGENT_LOW
                }
                LaunchedEffect(fullScreenActive, state.followerMode, followerState.paired) {
                    if (!state.followerMode || !followerState.paired || fullScreenActive == null) {
                        RangemoLog.event("follower: full-screen alert closed; no longer active")
                        finish()
                    }
                }
                if (!state.followerMode || !followerState.paired || fullScreenActive == null) {
                    return@RangemoTheme
                }
                val liveDecision = fullScreenActive.copy(
                    unansweredMinutes = (now - fullScreenActive.alertSince).coerceAtLeast(0L) / 60_000L,
                )
                val latest = state.latest ?: follower.store.loadCachedSnapshot()?.latest
                val message = FollowerEscalationPolicy.message(
                    personName = followerState.personName,
                    decision = liveDecision,
                    latest = latest,
                    unit = state.unit,
                    now = now,
                )
                val stale = latest != null && now - latest.timeMillis > FollowerEscalationPolicy.STALE_READING_MILLIS
                val phone = followerState.patientPhone.trim()
                FollowerAlertScreen(
                    title = message.title,
                    body = message.body,
                    stale = stale,
                    hasPhone = phone.isNotEmpty(),
                    onCall = {
                        follower.dismissEscalation(fullScreenActive.tier, fullScreenActive.alertSince)
                        openDialer(phone)
                        finish()
                    },
                    onOpenApp = {
                        follower.dismissEscalation(fullScreenActive.tier, fullScreenActive.alertSince)
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        )
                        finish()
                    },
                    onDismiss = {
                        follower.dismissEscalation(fullScreenActive.tier, fullScreenActive.alertSince)
                        finish()
                    },
                )
            }
        }
    }

    private fun openDialer(phone: String) {
        val dial = Intent(Intent.ACTION_DIAL).apply {
            if (phone.isNotBlank()) data = Uri.parse("tel:${Uri.encode(phone)}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(dial)
            RangemoLog.event("follower: opened dialer from full-screen alert")
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "follower: no phone app available")
            Toast.makeText(this, "No phone app available.", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        internal const val REFRESH_MILLIS = 30_000L
    }
}

@Composable
internal fun FollowerAlertScreen(
    title: String,
    body: String,
    hasPhone: Boolean,
    onCall: () -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit,
    stale: Boolean = false,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.safeDrawingPadding().fillMaxSize()) {
            RangemoAppBar(title = "Rangemo")
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .heightIn(min = maxHeight)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = LowColor,
                        textAlign = TextAlign.Center,
                    )
                    if (body.isNotBlank()) {
                        Text(
                            body,
                            style = MaterialTheme.typography.titleLarge,
                            color = if (stale) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (hasPhone) {
                        Button(
                            onClick = onCall,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = LowColor,
                                contentColor = androidx.compose.ui.graphics.Color.White,
                            ),
                        ) { Text("Call", style = MaterialTheme.typography.titleMedium) }
                    }
                    OutlinedButton(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) {
                        Text("Open Rangemo", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                        Text("Dismiss", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}
