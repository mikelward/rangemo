package app.rangemo

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.AddMealKind
import app.rangemo.core.CamapsGoal
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.RangemoLog
import app.rangemo.core.TreatPolicy
import app.rangemo.core.WaitTarget

/**
 * Full-screen treatment picker that also works over the lock screen
 * (`showWhenLocked`), while keeping [MainActivity] behind the lock screen.
 * Actions that stay in Rangemo (recording Treated low, Changed site/insulin/sensor,
 * Help) run immediately without requiring unlock; actions that launch CamAPS FX
 * prompt to unlock first because Android requires it.
 */
class TreatActivity : ComponentActivity() {
    private var cancelId by mutableIntStateOf(0)
    private var silencedAlarmId by mutableIntStateOf(0)
    private var showingShortcutsDialog by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        cancelId = savedInstanceState?.getInt(EXTRA_CANCEL_NOTIFICATION, 0)?.takeIf { it != 0 }
            ?: intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        val restoredSilenced = savedInstanceState?.getInt(STATE_SILENCED_ALARM, 0) ?: 0
        val newlySilenced = silenceActiveAlerts(cancelId)
        silencedAlarmId = newlySilenced.takeIf { it != 0 } ?: restoredSilenced
        maybeAutoReadPumpInfo(intent)
        setContent {
            val state by repository.state.collectAsStateWithLifecycle()
            val waitAlarmId = waitAlarmId(state, cancelId, silencedAlarmId)
            RangemoTheme(fontSize = rememberRangemoFontSize()) {
                if (showingShortcutsDialog) {
                    ShortcutsDialog(
                        on = false,
                        onOpenSettings = {
                            showingShortcutsDialog = false
                            runUnlocked {
                                openSettings("Accessibility settings", Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                        onOpenAppInfo = {
                            showingShortcutsDialog = false
                            runUnlocked {
                                openSettings(
                                    "App info",
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", packageName, null),
                                    ),
                                )
                            }
                        },
                        onDismiss = { showingShortcutsDialog = false },
                    )
                }
                TreatScreen(
                    state = state,
                    onBack = { finish() },
                    onHypo = { grams ->
                        repository.recordTreatment(System.currentTimeMillis())
                        val id = cancelId
                        if (id != 0) acknowledgeAlarm(this, id)
                        runUnlocked(finishOnCancel = true) {
                            Camaps.openForAddMeal(this, state.camapsPackage, AddMealKind.HYPO, grams)
                            finish()
                        }
                    },
                    onOtherMeal = {
                        runUnlocked {
                            val now = System.currentTimeMillis()
                            val id = cancelId
                            if (id != 0) acknowledgeAlarm(this, id, now)
                            if (id == StatusNotifier.ID_VERY_HIGH || id == StatusNotifier.ID_HIGH) {
                                repository.recordCorrectiveAction(CorrectiveActionKind.BOLUS, now)
                            } else {
                                repository.onBolusTapped(now = now)
                            }
                            Camaps.openForMealEntry(this, state.camapsPackage)
                            finish()
                        }
                    },
                    onMode = { mode ->
                        runUnlocked {
                            val now = System.currentTimeMillis()
                            val id = cancelId
                            if (id != 0) acknowledgeAlarm(this, id, now)
                            when (mode) {
                                CamapsGoal.BOOST -> {
                                    if (id == StatusNotifier.ID_VERY_HIGH || id == StatusNotifier.ID_HIGH) {
                                        repository.recordCorrectiveAction(CorrectiveActionKind.BOOST, now)
                                    } else {
                                        repository.onBoostTapped(now)
                                    }
                                }
                                CamapsGoal.EASE_OFF -> {
                                    if (id == StatusNotifier.ID_LOW || id == StatusNotifier.ID_URGENT) {
                                        repository.recordCorrectiveAction(CorrectiveActionKind.EASE_OFF, now)
                                    } else {
                                        repository.onEaseOffTapped(now)
                                    }
                                }
                            }
                            Camaps.openForMode(this, state.camapsPackage, mode)
                            finish()
                        }
                    },
                    onSiteChanged = {
                        val said = repository.onSiteChanged()
                        Toast.makeText(this, said, Toast.LENGTH_SHORT).show()
                        finish()
                    },
                    onSupplyChanged = { kinds ->
                        val said = repository.onSupplyChanged(kinds)
                        Toast.makeText(this, said, Toast.LENGTH_SHORT).show()
                        finish()
                    },
                    onKetones = { mmol ->
                        repository.recordKetones(mmol)
                        Toast.makeText(
                            this,
                            "Recorded ketones: ${app.rangemo.core.Ketones.format(mmol)}",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onReadPumpInfo = {
                        if (!CamapsShortcuts.enabled(this)) {
                            showingShortcutsDialog = true
                        } else {
                            runUnlocked {
                                Camaps.openForReadInfo(this, state.camapsPackage)
                            }
                        }
                    },
                    onWait = if (waitAlarmId != 0) {
                        {
                            val said = repository.onAlertWait(waitAlarmId)
                            if (said.isNotEmpty()) Toast.makeText(this, said, Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    } else {
                        null
                    },
                    waitMinutes = if (waitAlarmId != 0) repository.waitMinutes(waitAlarmId) else 0,
                    onHelp = {
                        RangemoLog.event("treat: Help tapped")
                        repository.recordHelpRequested()
                        notifyFollowersOfHelp(this, repository.state.value)
                        val id = cancelId
                        if (id != 0) acknowledgeAlarm(this, id)
                        EmergencyDialer.open(this, sharing.familyPhone())
                        finish()
                    },
                )
            }
        }
    }

    private fun openSettings(what: String, intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "treat: couldn't open %s", what)
            Toast.makeText(this, "Couldn't open $what.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_CANCEL_NOTIFICATION, cancelId)
        outState.putInt(STATE_SILENCED_ALARM, silencedAlarmId)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val newCancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        val returningFromInfo = newCancelId == 0 && intent.getBooleanExtra(EXTRA_SKIP_AUTO_READ_INFO, false)
        if (!returningFromInfo) {
            cancelId = newCancelId
        } else if (cancelId != 0) {
            intent.putExtra(EXTRA_CANCEL_NOTIFICATION, cancelId)
        }
        setIntent(intent)
        val newlySilenced = silenceActiveAlerts(cancelId)
        silencedAlarmId = when {
            newlySilenced != 0 -> newlySilenced
            returningFromInfo -> silencedAlarmId
            else -> 0
        }
        maybeAutoReadPumpInfo(intent)
    }

    /**
     * Stops any ringing primary alert sound immediately when the user opens Treat,
     * without recording a long snooze until they actually pick a treatment action.
     * Returns the first waitable alarm ID cancelled (or [id] if waitable), or 0.
     */
    private fun silenceActiveAlerts(id: Int): Int {
        val notifier = StatusNotifier(this)
        if (id != 0) notifier.cancel(id)
        val active = getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        var waitable = if (id in WAITABLE_ALARM_IDS) id else 0
        PRIMARY_ALARM_IDS.forEach { alarmId ->
            if (alarmId != id && active.any { it.id == alarmId }) {
                notifier.cancel(alarmId)
                if (waitable == 0 && alarmId in WAITABLE_ALARM_IDS) waitable = alarmId
            }
        }
        return waitable
    }

    private fun waitAlarmId(state: GlucoseState, cancelId: Int, silencedAlarmId: Int): Int {
        if (state.followerMode) return 0
        val live = when (
            TreatPolicy.waitTarget(
                latest = state.latest,
                trend = state.trend,
                lowConfig = state.lowConfig,
                highConfig = state.highConfig,
                now = System.currentTimeMillis(),
            )
        ) {
            WaitTarget.URGENT_LOW -> StatusNotifier.ID_URGENT
            WaitTarget.LOW -> StatusNotifier.ID_LOW
            WaitTarget.VERY_HIGH -> StatusNotifier.ID_VERY_HIGH
            WaitTarget.HIGH -> StatusNotifier.ID_HIGH
            null -> 0
        }
        if (live != 0) return live
        if (cancelId in WAITABLE_ALARM_IDS) return cancelId
        if (silencedAlarmId in WAITABLE_ALARM_IDS) return silencedAlarmId
        return 0
    }

    private fun maybeAutoReadPumpInfo(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_SKIP_AUTO_READ_INFO, false)) return
        val state = repository.state.value
        if (!state.autoReadPumpInfoOnTreat || state.followerMode) return
        if (!CamapsShortcuts.enabled(this)) return
        val now = System.currentTimeMillis()
        if (state.pumpInfo?.isFresh(now, AUTO_READ_FRESH_MILLIS) == true) return
        runUnlocked {
            Camaps.openForReadInfo(this, state.camapsPackage)
        }
    }

    private fun runUnlocked(finishOnCancel: Boolean = false, action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            action()
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    RangemoLog.event("treat: unlocked; continuing to CamAPS FX")
                    action()
                }

                override fun onDismissCancelled() {
                    RangemoLog.event("treat: unlock cancelled")
                    if (finishOnCancel) finish()
                }

                override fun onDismissError() {
                    RangemoLog.warning("treat: unlock error")
                    if (finishOnCancel) finish()
                }
            },
        )
    }

    companion object {
        const val EXTRA_CANCEL_NOTIFICATION = "app.rangemo.cancel_notification"
        const val EXTRA_SKIP_AUTO_READ_INFO = "app.rangemo.skip_auto_read_info"
        private const val STATE_SILENCED_ALARM = "app.rangemo.silenced_alarm"
        private const val AUTO_READ_FRESH_MILLIS = 2 * 60_000L
        private val WAITABLE_ALARM_IDS = listOf(
            StatusNotifier.ID_URGENT,
            StatusNotifier.ID_VERY_HIGH,
            StatusNotifier.ID_LOW,
            StatusNotifier.ID_HIGH,
        )
        private val PRIMARY_ALARM_IDS = WAITABLE_ALARM_IDS + listOf(
            StatusNotifier.ID_URGENT_TEST,
            StatusNotifier.ID_VERY_HIGH_TEST,
            StatusNotifier.ID_LOW_TEST,
            StatusNotifier.ID_HIGH_TEST,
        )

        fun intent(context: Context, cancelId: Int = 0, skipAutoReadInfo: Boolean = false): Intent =
            Intent(context, TreatActivity::class.java).apply {
                if (cancelId != 0) putExtra(EXTRA_CANCEL_NOTIFICATION, cancelId)
                if (skipAutoReadInfo) putExtra(EXTRA_SKIP_AUTO_READ_INFO, true)
            }
    }
}
