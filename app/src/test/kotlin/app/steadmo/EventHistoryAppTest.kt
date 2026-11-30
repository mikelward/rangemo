package app.steadmo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.steadmo.core.ActiveCamapsMode
import app.steadmo.core.CamapsMode
import app.steadmo.core.EventSource
import app.steadmo.core.EventType
import app.steadmo.core.GlucoseUnit
import app.steadmo.core.HistoryEvent
import app.steadmo.core.ModeObservation
import app.steadmo.core.ObservedBolus
import app.steadmo.core.Reading
import app.steadmo.core.SharedSnapshot
import app.steadmo.core.SyncFetchResult
import app.steadmo.core.ActiveAlertState
import app.steadmo.core.EscalationTier
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class EventHistoryAppTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val direct = Executor { it.run() }

    private fun dump(text: String, postTime: Long, autoMode: String = "On"): Pair<NotificationDump, app.steadmo.core.CamapsStatus> {
        val views = listOf("CamAPS FX", "Auto mode", autoMode, text, "mmol/L")
        val d = NotificationDump(
            postTime = postTime,
            packageName = "com.camdiab.fx_alert.mmoll",
            channelId = "info",
            channelImportance = 3,
            viewTexts = views,
            extrasTexts = emptyList(),
            images = emptyList(),
        )
        return d to app.steadmo.core.CamapsParser.parse(views)!!
    }

    @Test fun `primary records alerts actions loop state and CamAPS bolus and persists across restart`() {
        var now = 1_700_000_000_000L
        val notifier = StatusNotifier(context)
        val repo = GlucoseRepository(context, notifier, writer = direct, clock = { now })

        // Reading + Auto mode On
        val (d1, s1) = dump("5.8", now, autoMode = "On")
        repo.onCamapsNotification(d1, s1)
        assertTrue(repo.state.value.events.any { it.type == EventType.AUTO_MODE_CHANGED && it.detail == "On" })

        // Meal preset tap + final CamAPS observed bolus
        now += 60_000L
        repo.onBolusTapped(grams = 45, now = now)
        now += 20_000L
        repo.onCamapsBolusObserved(ObservedBolus(carbsGrams = 42.0, bolusUnits = 3.6, timeMillis = now))

        // Boost tap + observed Boost start + observed Boost cancel
        now += 60_000L
        repo.onBoostTapped(now)
        repo.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + 90 * 60_000L)), now)
        now += 60_000L
        repo.onCamapsModeObserved(ModeObservation.Inactive, now)

        // Ease-off tap + Treated + Changed + Help + Snooze
        repo.onEaseOffTapped(now)
        repo.recordTreatment(now + 1_000L)
        repo.onHighChanged(StatusNotifier.ID_HIGH, now + 2_000L)
        repo.recordHelpRequested(now + 3_000L)
        repo.recordAlertSnoozed("Urgent low", 5, now + 4_000L)

        // Urgent low alert (after 15-min Treated snooze expires)
        now += 20 * 60_000L
        val (d2, s2) = dump("2.8", now, autoMode = "Off")
        repo.onCamapsNotification(d2, s2)

        val events = repo.state.value.events
        assertTrue(events.any { it.type == EventType.MEAL_TAPPED && it.carbsGrams == 45.0 })
        assertTrue(events.any { it.type == EventType.BOLUS_DELIVERED && it.source == EventSource.CAMAPS && it.carbsGrams == 42.0 && it.bolusUnits == 3.6 })
        assertTrue(events.any { it.type == EventType.BOOST_TAPPED })
        assertTrue(events.any { it.type == EventType.BOOST_STARTED && it.source == EventSource.CAMAPS })
        assertTrue(events.any { it.type == EventType.BOOST_ENDED && it.detail == "Cancelled" })
        assertTrue(events.any { it.type == EventType.EASE_OFF_TAPPED })
        assertTrue(events.any { it.type == EventType.TREATED })
        assertTrue(events.any { it.type == EventType.CHANGED && it.detail == "Stuck high" })
        assertTrue(events.any { it.type == EventType.HELP })
        assertTrue(events.any { it.type == EventType.ALERT_SNOOZED && it.detail == "Urgent low (5 min)" })
        assertTrue(events.any { it.type == EventType.AUTO_MODE_CHANGED && it.detail == "Off" })
        assertTrue(events.any { it.type == EventType.URGENT_LOW })

        // Reloading repository restores persisted events from files/events.csv
        val reloaded = GlucoseRepository(context, notifier, writer = direct, clock = { now })
        assertEquals(events, reloaded.state.value.events)
    }

    @Test fun `records expired Boost end event across process restart`() {
        var now = 1_700_000_000_000L
        val endsAt = now + 60 * 60_000L
        val notifier = StatusNotifier(context)
        val repo1 = GlucoseRepository(context, notifier, writer = direct, clock = { now })
        repo1.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, endsAt)), now)
        assertTrue(repo1.state.value.events.any { it.type == EventType.BOOST_STARTED })

        // Process dies and restarts after endsAt (e.g. via ActiveModeExpiryReceiver).
        now = endsAt + 5 * 60_000L
        val repo2 = GlucoseRepository(context, notifier, writer = direct, clock = { now })
        assertEquals(null, repo2.state.value.activeMode)
        val ended = repo2.state.value.events.filter { it.type == EventType.BOOST_ENDED }
        assertEquals(1, ended.size)
        assertEquals(endsAt, ended.single().timeMillis)
        assertEquals("Expired", ended.single().detail)
        assertEquals(EventSource.CAMAPS, ended.single().source)

        // Calling onActiveModeExpired afterwards must not duplicate the end event.
        repo2.onActiveModeExpired(now)
        assertEquals(1, repo2.state.value.events.count { it.type == EventType.BOOST_ENDED })

        // Persisted across another restart too.
        val repo3 = GlucoseRepository(context, notifier, writer = direct, clock = { now + 60_000L })
        assertEquals(1, repo3.state.value.events.count { it.type == EventType.BOOST_ENDED })
    }

    @Test fun `primary snapshot includes 24h events and follower merges them with follower-local events`() {
        val now = 1_700_000_000_000L
        val notifier = StatusNotifier(context)
        val sharingStore = SharingStore(context, InMemorySecretProtector())
        val primarySync = PrimarySyncManager(context, sharingStore, executor = direct, clock = { now })
        val oldEvent = HistoryEvent(now - 30 * 60 * 60_000L, EventType.LOW, EventSource.PRIMARY)
        val recentBolus = HistoryEvent(now - 10 * 60_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 40.0, bolusUnits = 3.2)
        val followerOnly = HistoryEvent(now - 5 * 60_000L, EventType.FOLLOWER_DISMISSED, EventSource.FOLLOWER)
        val state = GlucoseState(
            readings = listOf(Reading(now - 5 * 60_000L, 2.8)),
            events = listOf(oldEvent, recentBolus, followerOnly),
        )
        val snapshot = primarySync.buildSnapshot(state, seq = 1L, now = now)
        assertEquals(listOf(recentBolus), snapshot.events)

        // Follower merges snapshot events and also records local escalation + dismiss
        val followerStore = FollowerStore(context, InMemorySecretProtector())
        val followerRepo = GlucoseRepository(context, notifier, writer = direct, clock = { now })
        val snapWithAlert = SharedSnapshot(
            seq = 2L,
            publishedAt = now,
            readings = listOf(Reading(now - 6 * 60_000L, 2.8)),
            activeAlerts = ActiveAlertState(urgentLowSince = now - 6 * 60_000L),
            events = listOf(recentBolus),
        )
        val followerMgr = FollowerSyncManager(
            context = context,
            store = followerStore,
            repository = followerRepo,
            notifier = notifier,
            executor = direct,
            clock = { now },
            sourceFactory = { SyncSourceStub(SyncFetchResult.Updated(snapWithAlert)) },
        )
        val invite = app.steadmo.core.FollowInvite(
            relayUrl = "https://relay.example.test",
            channelId = "chan123456",
            readToken = "readtok",
            encryptionKey = app.steadmo.core.SharingCrypto.generateKey(),
        )
        assertTrue(followerMgr.pair(invite.toUri(), "Alex", "").isSuccess)
        val afterPoll = followerRepo.state.value.events
        assertTrue(afterPoll.contains(recentBolus))
        assertTrue(afterPoll.any { it.type == EventType.FOLLOWER_ESCALATION && it.source == EventSource.FOLLOWER })

        followerMgr.dismissEscalation(EscalationTier.URGENT_LOW, now - 6 * 60_000L)
        assertTrue(followerRepo.state.value.events.any { it.type == EventType.FOLLOWER_DISMISSED && it.source == EventSource.FOLLOWER })

        // Switching back to primary clears follower events so people never mix
        followerMgr.switchToPrimary()
        assertTrue(followerRepo.state.value.events.isEmpty())
    }

    @Test fun `HistoryExporter writes CSV to URI and shares via FileProvider`() {
        val target = File(context.cacheDir, "export-test.csv")
        val uri = Uri.fromFile(target)
        val csv = "timestamp_ms,local_time\n1,2026-11-29T00:00:00Z\n"
        assertTrue(HistoryExporter.writeToUri(context, uri, csv))
        assertEquals(csv, target.readText())

        assertFalse(HistoryExporter.writeToUri(context, Uri.parse("content://nonexistent.authority/file"), csv))

        val minted = mutableListOf<File>()
        assertTrue(
            HistoryExporter.shareCsv(context, csv, "steadmo-history-2026-11-29.csv") { _, file ->
                minted += file
                Uri.parse("content://${context.packageName}.fileprovider/exports/${file.name}")
            },
        )
        assertEquals(csv, minted.single().readText())
        val launched = Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Intent.ACTION_CHOOSER, launched.action)

        // Second export replaces the previous cached file, and provider rejection cleans up cleanly.
        assertFalse(
            HistoryExporter.shareCsv(context, csv, "steadmo-history-2026-11-30.csv") { _, _ ->
                throw IllegalArgumentException("provider rejected")
            },
        )
        assertFalse(minted.single().exists())
    }

    @Test fun `EventHistoryScreen filters categories and triggers Save and Share callbacks`() {
        val zone = ZoneOffset.UTC
        val now = ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
        val readings = listOf(Reading(now - 5 * 60_000L, 6.4))
        val events = listOf(
            HistoryEvent(now - 20 * 60_000L, EventType.AUTO_MODE_CHANGED, EventSource.PRIMARY, detail = "On"),
            HistoryEvent(now - 10 * 60_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6),
            HistoryEvent(now - 5 * 60_000L, EventType.URGENT_LOW, EventSource.PRIMARY),
        )
        var saved = 0
        var shared = 0
        compose.setContent {
            SteadmoTheme {
                EventHistoryScreen(
                    events = events,
                    readings = readings,
                    unit = GlucoseUnit.MMOL,
                    followerMode = true,
                    followingName = "Alex",
                    zone = zone,
                    now = now,
                    onSaveCsv = { saved++ },
                    onShareCsv = { shared++ },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Alex's events").assertIsDisplayed()
        compose.onNodeWithText("Bolus delivered").assertIsDisplayed()
        compose.onNodeWithText("3.6 U · 45 g").assertIsDisplayed()
        compose.onNodeWithText("Urgent low").assertIsDisplayed()

        compose.onNodeWithText("Actions").performClick()
        compose.onNodeWithText("Bolus delivered").assertIsDisplayed()
        compose.onNodeWithText("Urgent low").assertDoesNotExist()

        compose.onNodeWithText("Save CSV").performClick()
        compose.onNodeWithText("Share CSV").performClick()
        assertEquals(1, saved)
        assertEquals(1, shared)
    }

    @Test fun `EventHistoryScreen empty state disables export buttons`() {
        compose.setContent {
            SteadmoTheme {
                EventHistoryScreen(
                    events = emptyList(),
                    readings = emptyList(),
                    unit = GlucoseUnit.MMOL,
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("No events recorded yet").assertIsDisplayed()
        compose.onNodeWithText("Save CSV").assertIsNotEnabled()
        compose.onNodeWithText("Share CSV").assertIsNotEnabled()
    }

    @Test fun `Follower HomeScreen renders GlucoseGraph with synced bolus, Boost, Ease-off, Treated and Changed markers`() {
        val now = Samples.NOW
        val syncedEvents = listOf(
            HistoryEvent(now - 150 * 60_000L, EventType.TREATED, EventSource.PRIMARY),
            HistoryEvent(now - 120 * 60_000L, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 90 * 60_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6),
            // Adjacent to the bolus to exercise non-overlapping label skip.
            HistoryEvent(now - 87 * 60_000L, EventType.BOOST_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 25 * 60_000L, EventType.CHANGED, EventSource.PRIMARY),
        )
        val followerState = Samples.rising().copy(
            followerMode = true,
            followingName = "Alex",
            events = syncedEvents,
        )
        compose.setContent {
            SteadmoTheme {
                HomeScreen(
                    state = followerState,
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = FollowerUiState(mode = AppMode.FOLLOWER, paired = true, personName = "Alex"),
                    clock = { now },
                    ticking = false,
                )
            }
        }
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Glucose over the last 3 hours"))
            .assertIsDisplayed()
    }

    private class SyncSourceStub(private val result: SyncFetchResult) : app.steadmo.core.SyncSource {
        override fun fetch(lastSeq: Long?): SyncFetchResult = result
    }
}
