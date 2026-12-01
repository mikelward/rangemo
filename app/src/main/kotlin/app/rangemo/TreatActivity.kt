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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.AddMealKind
import app.rangemo.core.CamapsGoal
import app.rangemo.core.RangemoLog

/**
 * Full-screen treatment picker that also works over the lock screen
 * (`showWhenLocked`), while keeping [MainActivity] behind the lock screen.
 * Help runs immediately over the lock screen; all other actions prompt to
 * unlock first.
 */
class TreatActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        setContent {
            val state by repository.state.collectAsStateWithLifecycle()
            RangemoTheme {
                TreatScreen(
                    state = state,
                    onBack = { finish() },
                    onHypo = { grams ->
                        runUnlocked {
                            repository.recordTreatment(System.currentTimeMillis())
                            Camaps.openForAddMeal(this, state.camapsPackage, AddMealKind.HYPO, grams)
                            finish()
                        }
                    },
                    onOtherMeal = {
                        runUnlocked {
                            repository.onBolusTapped()
                            Camaps.openForMealEntry(this, state.camapsPackage)
                            finish()
                        }
                    },
                    onMode = { mode ->
                        runUnlocked {
                            when (mode) {
                                CamapsGoal.BOOST -> repository.onBoostTapped()
                                CamapsGoal.EASE_OFF -> repository.onEaseOffTapped()
                            }
                            Camaps.openForMode(this, state.camapsPackage, mode)
                            finish()
                        }
                    },
                    onSiteChanged = {
                        runUnlocked {
                            val said = repository.onSiteChanged()
                            Toast.makeText(this, said, Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    },
                    onHelp = {
                        RangemoLog.event("treat: Help tapped")
                        repository.recordHelpRequested()
                        notifyFollowersOfHelp(this, repository.state.value)
                        EmergencyDialer.open(this, sharing.familyPhone())
                        finish()
                    },
                )
            }
        }
    }

    private fun runUnlocked(action: () -> Unit) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            action()
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    RangemoLog.event("treat: unlocked; continuing action")
                    action()
                }

                override fun onDismissCancelled() {
                    RangemoLog.event("treat: unlock cancelled")
                }

                override fun onDismissError() {
                    RangemoLog.warning("treat: unlock error")
                }
            },
        )
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, TreatActivity::class.java)
    }
}
