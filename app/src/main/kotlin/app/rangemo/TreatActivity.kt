package app.rangemo

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.AddMealKind
import app.rangemo.core.CamapsGoal
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.RangemoLog

/**
 * Full-screen treatment picker that also works over the lock screen
 * (`showWhenLocked`), while keeping [MainActivity] behind the lock screen.
 * Actions that stay in Rangemo (recording Treated low, Changed site/insulin/sensor,
 * Help) run immediately without requiring unlock; actions that launch CamAPS FX
 * prompt to unlock first because Android requires it.
 */
class TreatActivity : ComponentActivity() {
    private var cancelId by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
        setContent {
            val state by repository.state.collectAsStateWithLifecycle()
            RangemoTheme {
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        cancelId = intent.getIntExtra(EXTRA_CANCEL_NOTIFICATION, 0)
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

        fun intent(context: Context, cancelId: Int = 0): Intent =
            Intent(context, TreatActivity::class.java).apply {
                if (cancelId != 0) putExtra(EXTRA_CANCEL_NOTIFICATION, cancelId)
            }
    }
}
