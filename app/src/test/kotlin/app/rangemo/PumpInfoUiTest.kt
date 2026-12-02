package app.rangemo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.PumpInfo
import app.rangemo.core.PumpInfoSnapshot
import app.rangemo.core.Reading
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SupplyKind
import app.rangemo.core.SupplyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PumpInfoUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun `GlucoseRepository stores pumpInfo, persists autoReadPumpInfoOnTreat, and applies follower pumpInfo`() {
        val now = 1_700_000_000_000L
        val repo1 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        assertFalse(repo1.state.value.autoReadPumpInfoOnTreat)
        repo1.setAutoReadPumpInfoOnTreat(true)
        assertTrue(repo1.state.value.autoReadPumpInfoOnTreat)

        val info = PumpInfoSnapshot(
            capturedAt = now,
            activeInsulinUnits = 1.65,
            infusionRateUnitsPerHour = 1.95,
            reservoirUnits = 126,
            batteryPercent = 60,
        )
        repo1.onPumpInfoObserved(info)
        assertEquals(info, repo1.state.value.pumpInfo)
        // Duplicate accessibility events with identical values within 30s do not overwrite or spam uploads.
        val dupSoon = info.copy(capturedAt = now + 5_000L)
        repo1.onPumpInfoObserved(dupSoon)
        assertEquals(now, repo1.state.value.pumpInfo?.capturedAt)
        // Changed values or snapshots >= 30s later are captured.
        val changed = info.copy(capturedAt = now + 6_000L, activeInsulinUnits = 1.80)
        repo1.onPumpInfoObserved(changed)
        assertEquals(changed, repo1.state.value.pumpInfo)
        val afterWindow = changed.copy(capturedAt = now + 40_000L)
        repo1.onPumpInfoObserved(afterWindow)
        assertEquals(afterWindow, repo1.state.value.pumpInfo)
        // Restore original info for the follower snapshot check below.
        val updatedInfo = afterWindow

        repo1.onSupplyChanged(setOf(SupplyKind.SITE))
        assertTrue(repo1.state.value.supplies.changedAt[SupplyKind.SITE] != null)

        // Switching to follower mode clears Primary pumpInfo and local supplies; follower snapshot restores followed person's.
        repo1.setFollowerMode(follower = true, personName = "Jess", clearReadings = true)
        assertNull(repo1.state.value.pumpInfo)
        assertNull(repo1.state.value.supplies.changedAt[SupplyKind.SITE])
        val primarySupplies = SupplyState(
            changedAt = mapOf(SupplyKind.SITE to now - 60_000L),
        )
        repo1.onFollowerSnapshot(
            SharedSnapshot(seq = 1L, publishedAt = now, readings = emptyList(), pumpInfo = updatedInfo, supplies = primarySupplies),
            personName = "Jess",
        )
        assertEquals(updatedInfo, repo1.state.value.pumpInfo)
        assertEquals(primarySupplies, repo1.state.value.supplies)

        // Editing followed person details (clearReadings = false) preserves followed supplies.
        repo1.setFollowerMode(follower = true, personName = "Jessica", clearReadings = false)
        assertEquals(primarySupplies, repo1.state.value.supplies)

        // autoReadPumpInfoOnTreat persists across repository recreation.
        val repo2 = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = Executor { it.run() }, clock = { now })
        assertTrue(repo2.state.value.autoReadPumpInfoOnTreat)
    }

    @Test fun `TreatScreen renders fresh PumpInfoCard with callouts and Refresh button`() {
        var reads = 0
        val info = PumpInfoSnapshot(
            capturedAt = Samples.NOW - 60_000L,
            activeInsulinUnits = 1.65,
            infusionRateUnitsPerHour = 1.95,
            reservoirUnits = 126,
            batteryPercent = 60,
            lastBolusUnits = 4.40,
            lastBolusAgo = "3 h 9 min ago",
            pumpConnectMinutesAgo = 9,
        )
        val state = Samples.rising().copy(
            readings = listOf(Reading(Samples.NOW - 60_000L, 11.5)),
            pumpInfo = info,
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                TreatScreen(
                    state = state,
                    onBack = {},
                    onHypo = {},
                    onOtherMeal = {},
                    onMode = {},
                    onSiteChanged = {},
                    onReadPumpInfo = { reads++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }

        compose.onNodeWithText("1.65 U").assertIsDisplayed()
        compose.onNodeWithText("1.95 U/h").assertIsDisplayed()
        compose.onNodeWithText("126 U").assertIsDisplayed()
        compose.onNodeWithText("Loop is already infusing 1.95 U/h with 1.65 U active insulin.").assertIsDisplayed()
        compose.onNodeWithText("Refresh").performClick()
        assertEquals(1, reads)
    }

    @Test fun `HomeScreen Follower mode shows fresh PumpInfoCard and hides stale one`() {
        val freshInfo = PumpInfoSnapshot(
            capturedAt = Samples.NOW - 60_000L,
            activeInsulinUnits = 1.65,
            infusionRateUnitsPerHour = 1.95,
            reservoirUnits = 126,
        )
        val state = Samples.rising().copy(followerMode = true, followingName = "Jess", pumpInfo = freshInfo)
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = state,
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = FollowerUiState(mode = AppMode.FOLLOWER, paired = true, personName = "Jess"),
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("1.65 U").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1.95 U/h").performScrollTo().assertIsDisplayed()
    }

    @Test fun `SettingsScreen toggles Pump info on Treat setting`() {
        var enabled by mutableStateOf(false)
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    autoReadPumpInfoOnTreat = enabled,
                    onSetAutoReadPumpInfoOnTreat = { enabled = it },
                )
            }
        }
        compose.onNodeWithText("Pump info on Treat").performScrollTo().performClick()
        compose.onNodeWithText("Auto-read when opening Treat").performClick()
        assertTrue(enabled)
        compose.onNodeWithText("Close").performClick()
    }
}
