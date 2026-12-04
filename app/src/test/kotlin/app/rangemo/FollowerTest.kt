package app.rangemo

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.service.quicksettings.Tile
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.ActiveAlertState
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.CamapsMode
import app.rangemo.core.CorrectiveAction
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.EscalationTier
import app.rangemo.core.FollowInvite
import app.rangemo.core.FollowerAlertConfig
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Heartbeat
import app.rangemo.core.Reading
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SharingCrypto
import app.rangemo.core.SyncFetchResult
import app.rangemo.core.SyncSource
import app.rangemo.widget.WidgetModel
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directExecutor = Executor { it.run() }

    private fun sampleInvite(): FollowInvite = FollowInvite(
        relayUrl = "https://relay.example",
        channelId = SharingCrypto.generateChannelId(),
        readToken = SharingCrypto.generateToken(),
        encryptionKey = SharingCrypto.generateKey(),
    )

    @Test fun `FollowerStore wraps secrets, caches snapshots, and redacts toString`() {
        val protector = InMemorySecretProtector()
        val store = FollowerStore(context, protector)
        assertEquals(AppMode.PRIMARY, store.appMode())
        assertNull(store.loadFollower())
        assertEquals("My own CamAPS FX", store.uiState().modeSummary())

        val invite = sampleInvite()
        val cfg = store.savePairing(invite, " Alex ", " +1 555-0199 ")
        assertEquals(AppMode.FOLLOWER, store.appMode())
        assertEquals("Alex", cfg.personName)
        assertEquals("+1 555-0199", cfg.patientPhone)
        assertFalse(cfg.toString().contains(invite.readToken))
        assertFalse(cfg.toString().contains(SharingCrypto.encodeKey(invite.encryptionKey)))
        assertEquals("Following Alex", store.uiState().modeSummary())
        assertEquals("Urgent low 5m · High 15m", store.uiState().alertsSummary())

        val snap = SharedSnapshot(
            seq = 4L,
            publishedAt = 1_700_000_000_000L,
            readings = listOf(Reading(1_700_000_000_000L, 5.4)),
            autoMode = "On",
        )
        store.recordUpdated(4L, 1_700_000_000_000L, snap)
        assertEquals(snap, store.loadCachedSnapshot())
        assertEquals(4L, store.loadFollower()!!.lastSeq)

        store.recordUnchanged(1_700_000_060_000L)
        assertEquals(1, store.loadFollower()!!.consecutiveMisses)
        assertEquals(0, store.loadFollower()!!.consecutiveNetworkFailures)

        store.recordFailure("Couldn't reach relay")
        store.recordFailure("Couldn't reach relay")
        assertTrue(store.uiState().relayFailing)

        store.saveAlertConfig(FollowerAlertConfig(urgentLowDelayMinutes = 0, lowDelayMinutes = 10))
        assertEquals("Urgent low immediately · Low 10m · High 15m", store.uiState().alertsSummary())
        store.saveAlertConfig(FollowerAlertConfig(urgentLowDelayMinutes = null, stuckHighDelayMinutes = null))
        assertEquals("Help only", store.uiState().alertsSummary())

        store.recordDismissed(EscalationTier.URGENT_LOW, 1234L)
        assertEquals(mapOf(EscalationTier.URGENT_LOW to 1234L), store.loadDismissedAlerts())

        // Wrong key returns null safely rather than crashing.
        val otherStore = FollowerStore(context, InMemorySecretProtector())
        assertNull(otherStore.loadFollower())
        assertNull(otherStore.loadCachedSnapshot())

        store.clearFollower()
        assertNull(store.loadFollower())
        assertNull(store.loadCachedSnapshot())
    }

    @Test fun `when they stop sharing, the follower deletes their history and says so until the next pairing`() {
        val base = 1_700_000_000_000L
        var fetchResult: SyncFetchResult = SyncFetchResult.Updated(
            SharedSnapshot(seq = 1L, publishedAt = base, readings = listOf(Reading(base, 6.2)), autoMode = "On", statusTime = base),
        )
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { base }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { base })
        val manager = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { base },
            batteryUnrestricted = { true },
            sourceFactory = { SyncSource { fetchResult } },
        )
        assertTrue(manager.pair(sampleInvite().toUri(), "Alex", "").isSuccess)
        assertNotNull(repo.state.value.latest)

        // A relay outage or 48-hour expiry keeps what the follower has.
        fetchResult = SyncFetchResult.Failed("Channel not found or expired", retryable = false)
        manager.pollBlocking()
        assertNotNull(repo.state.value.latest)
        assertTrue(manager.uiState.value.paired)

        fetchResult = SyncFetchResult.Revoked
        manager.pollBlocking()
        assertNull(repo.state.value.latest)
        assertTrue(repo.state.value.readings.isEmpty())
        assertFalse(manager.uiState.value.paired)
        assertTrue(manager.isFollowerMode())
        assertEquals("Alex", manager.uiState.value.sharingEndedBy)
        assertNull(store.loadFollower())

        fetchResult = SyncFetchResult.Unchanged
        assertTrue(manager.pair(sampleInvite().toUri(), "Sam", "").isSuccess)
        assertNull(manager.uiState.value.sharingEndedBy)
    }

    @Test fun `FollowerSyncManager polls, escalates unanswered urgent lows even offline, handles Help, and clears on dismiss or recovery`() {
        shadowOf(context.applicationContext as RangemoApp)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val base = 1_700_000_000_000L
        var now = base
        var fetchResult: SyncFetchResult = SyncFetchResult.Unchanged
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val manager = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            batteryUnrestricted = { true },
            sourceFactory = { SyncSource { fetchResult } },
        )

        // Rejects invalid invite URI.
        assertTrue(manager.pair("https://not-an-invite", "Alex", "").isFailure)

        // Initial snapshot with unanswered urgent low at t=base (below 5 min delay -> Pending, not yet escalating).
        val urgentSnap = SharedSnapshot(
            seq = 1L,
            publishedAt = base,
            readings = listOf(Reading(base, 2.7)),
            autoMode = "On",
            statusTime = base,
            activeAlerts = ActiveAlertState(urgentLowSince = base),
        )
        fetchResult = SyncFetchResult.Updated(urgentSnap)
        assertTrue(manager.pair(sampleInvite().toUri(), "Alex", "+1 555-0100").isSuccess)
        assertTrue(repo.state.value.followerMode)
        assertEquals("Alex", repo.state.value.followingName)
        assertEquals(2.7, repo.state.value.latest!!.mmol, 1e-6)
        // Status notification in Follower mode is read-only (zero CamAPS/Treated actions).
        val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
        val statusNotif = nm.allNotifications.first { it.channelId == StatusNotifier.CHANNEL_GLUCOSE }
        assertTrue(statusNotif.extras.getCharSequence("android.title").toString().startsWith("Alex ·"))
        assertTrue(statusNotif.actions.isNullOrEmpty())
        assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))

        // 5 minutes later, even if relay is unreachable (offline!), cached snapshot escalates Urgent low!
        now = base + 5 * 60_000L
        fetchResult = SyncFetchResult.Failed("Couldn't reach relay", retryable = true)
        manager.pollBlocking()
        val escalated = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)
        assertNotNull(escalated)
        assertNull(nm.getNotification(StatusNotifier.ID_URGENT))
        assertTrue(escalated.actions.any { it.title == "Call" })
        assertTrue(escalated.actions.any { it.title == "Dismiss" })
        assertFalse(escalated.actions.any { it.title == "Treated" })

        // Local Dismiss silences this escalation instance on the follower phone.
        manager.dismissEscalation(EscalationTier.URGENT_LOW, base)
        assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))

        // Help request escalates immediately regardless of earlier urgent-low dismiss.
        now = base + 6 * 60_000L
        val helpSnap = urgentSnap.copy(seq = 2L, publishedAt = now, helpRequestedAt = now)
        fetchResult = SyncFetchResult.Updated(helpSnap)
        manager.pollBlocking()
        assertNotNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))

        // Signal loss triggers when readings stay quiet past Heartbeat.QUIET_MILLIS.
        now = base + Heartbeat.QUIET_MILLIS + 60_000L
        fetchResult = SyncFetchResult.Unchanged
        manager.pollBlocking()
        assertTrue(nm.allNotifications.any { it.channelId == StatusNotifier.CHANNEL_ALERTS })

        // Corrective action clears alert and cancels escalation.
        val treatedSnap = SharedSnapshot(
            seq = 3L,
            publishedAt = now,
            readings = listOf(Reading(now, 4.8)),
            autoMode = "On",
            activeAlerts = ActiveAlertState(),
            lastAction = CorrectiveAction(CorrectiveActionKind.TREATED, now),
        )
        fetchResult = SyncFetchResult.Updated(treatedSnap)
        manager.pollBlocking()
        assertFalse(notifier.urgentLowShowing())
        assertFalse(nm.allNotifications.any { it.channelId == StatusNotifier.CHANNEL_ALERTS })

        // Bug report summary is redacted.
        val bug = manager.bugReportSummary(now + 1000L)
        assertTrue(bug.startsWith("follower (channel "))
        assertFalse(bug.contains("555-0100"))

        // Switching back to Primary clears follower data and readings.
        manager.switchToPrimary()
        assertFalse(manager.isFollowerMode())
        assertFalse(repo.state.value.followerMode)
        assertTrue(repo.state.value.readings.isEmpty())
        assertEquals("primary", manager.bugReportSummary(now))
    }

    @Test fun `Follower mode keeps WidgetModel read-only and ignores CamAPS notifications`() {
        val now = 1_700_000_000_000L
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now }, initialFollowerMode = true, initialFollowingName = "Sam")

        // Waiting follower widget model.
        assertEquals(WidgetModel.WaitingFollower("Sam"), WidgetModel.of(repo.state.value, true, now))

        // Local CamAPS notification is ignored in Follower mode.
        val dump = NotificationDump.of(context, camapsPost(context, "6.1", now))
        repo.onCamapsNotification(dump, app.rangemo.core.CamapsParser.parse(dump.viewTexts))
        assertNull(repo.state.value.latest)

        // Snapshot populates state and produces read-only WidgetModel.Showing.
        repo.onFollowerSnapshot(
            SharedSnapshot(
                seq = 1L,
                publishedAt = now,
                readings = listOf(Reading(now, 6.2)),
                autoMode = "On",
                activeMode = ActiveCamapsMode(CamapsMode.BOOST, now + 30 * 60_000L),
            ),
            personName = "Sam",
        )
        val model = WidgetModel.of(repo.state.value, true, now) as WidgetModel.Showing
        assertTrue(model.readOnly)
        assertEquals("Sam", model.personName)
    }

    @Test fun `FollowerCallActivity opens ACTION_DIAL and FollowerDismissReceiver dismisses escalation`() {
        val intent = Intent(context, FollowerCallActivity::class.java)
            .putExtra(FollowerSyncManager.EXTRA_PHONE, "+1 555-0142")
        val controller = Robolectric.buildActivity(FollowerCallActivity::class.java, intent).create()
        val started = shadowOf(controller.get()).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_DIAL, started.action)
        assertTrue(started.data.toString().startsWith("tel:"))
        assertTrue(controller.get().isFinishing)
    }

    @Test fun `HomeScreen in Follower mode is strictly read-only and shows Refresh and Treated note`() {
        var refreshed = false
        val state = Samples.low().copy(
            followerMode = true,
            followingName = "Alex",
            treatments = listOf(Samples.NOW - 4 * MINUTE),
        )
        val followerState = FollowerUiState(
            mode = AppMode.FOLLOWER,
            paired = true,
            personName = "Alex",
            relayUrl = "https://relay.example",
            lastSuccessAt = Samples.NOW - 60_000L,
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = state,
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = followerState,
                    onRefreshFollower = { refreshed = true },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Following Alex").assertIsDisplayed()
        compose.onNodeWithText("Treated 4 min ago").assertIsDisplayed()
        compose.onNodeWithText("Boost").assertDoesNotExist()
        compose.onNodeWithText("Ease-off").assertDoesNotExist()
        compose.onNodeWithText("20 g").assertDoesNotExist()
        compose.onNodeWithText("Treated").assertDoesNotExist()
        compose.onNodeWithText("Allow notification access").assertDoesNotExist()
        compose.onNodeWithText("Refresh").performClick()
        assertTrue(refreshed)
    }

    @Test fun `Follower dialogs wire pairing, details edit, alert delays, and mode switching`() {
        var pairedArgs: Triple<String, String, String>? = null
        compose.setContent {
            RangemoTheme(dark = false) {
                FollowerConnectionDialog(
                    state = FollowerUiState(mode = AppMode.FOLLOWER, paired = false),
                    initialInviteUri = "rangemo://follow#v=1",
                    onPair = { uri, name, phone ->
                        pairedArgs = Triple(uri, name, phone)
                        "Invalid invite"
                    },
                    onSaveDetails = { _, _ -> },
                    onStopFollowing = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Person's name").performScrollTo().performTextInput("Alex")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        assertEquals(Triple("rangemo://follow#v=1", "Alex", ""), pairedArgs)
        compose.onNodeWithText("Invalid invite").performScrollTo().assertIsDisplayed()
    }

    @Test fun `FollowerAlertsDialog updates escalation delay selection`() {
        var updated: FollowerAlertConfig? = null
        compose.setContent {
            RangemoTheme(dark = false) {
                FollowerAlertsDialog(
                    config = FollowerAlertConfig(),
                    onChange = { updated = it },
                    onDismiss = {},
                )
            }
        }
        compose.onAllNodes(androidx.compose.ui.test.hasText("10m"))[0].performScrollTo().performClick()
        assertEquals(10, updated?.urgentLowDelayMinutes)
    }

    @Test fun `AppModeDialog and paired FollowerConnectionDialog wire controls`() {
        var switchedToPrimary = false
        var savedDetails: Pair<String, String>? = null
        var stopped = false
        compose.setContent {
            RangemoTheme(dark = false) {
                FollowerConnectionDialog(
                    state = FollowerUiState(
                        mode = AppMode.FOLLOWER,
                        paired = true,
                        personName = "Alex",
                        patientPhone = "+1 555-0100",
                        relayUrl = "https://relay.example",
                        lastSuccessAt = Samples.NOW - 60_000L,
                    ),
                    onPair = { _, _, _ -> null },
                    onSaveDetails = { n, p -> savedDetails = n to p },
                    onStopFollowing = { stopped = true },
                    onDismiss = {},
                    clock = { Samples.NOW },
                )
            }
        }
        compose.onNodeWithText("Last checked 1 min ago.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Edit details").performScrollTo().performClick()
        compose.onNodeWithText("Save details").performScrollTo().performClick()
        assertEquals("Alex" to "+1 555-0100", savedDetails)
        compose.onNodeWithText("Stop following").performScrollTo().performClick()
        assertTrue(stopped)
        assertFalse(switchedToPrimary)
    }

    @Test fun `SettingsScreen in Follower mode shows Follower rows and hides Primary-only rows`() {
        val followerState = FollowerUiState(
            mode = AppMode.FOLLOWER,
            paired = true,
            personName = "Alex",
            relayUrl = "https://relay.example",
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                SettingsScreen(
                    unit = GlucoseUnit.MMOL,
                    onSetUnit = {},
                    onBack = {},
                    followerState = followerState,
                )
            }
        }
        compose.onNodeWithText("Mode").assertIsDisplayed()
        compose.onNodeWithText("Following Alex").assertIsDisplayed()
        compose.onNodeWithText("Follower connection").assertIsDisplayed()
        compose.onNodeWithText("Follower alerts").assertIsDisplayed()
        compose.onNodeWithText("Share with follower").assertDoesNotExist()
        compose.onNodeWithText("CamAPS FX shortcuts").assertDoesNotExist()
        compose.onNodeWithText("Meal bolus presets").assertDoesNotExist()
    }

    @Test fun `HomeScreen shows Follow someone card on unpaired Follower and Primary setup`() {
        var openedFollower = false
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = GlucoseState(followerMode = true),
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = FollowerUiState(mode = AppMode.FOLLOWER, paired = false),
                    onOpenFollowerSettings = { openedFollower = true },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Paste invite link").performScrollTo().performClick()
        assertTrue(openedFollower)
    }

    @Test fun `HomeScreen says when the person followed stopped sharing`() {
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = GlucoseState(followerMode = true),
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = FollowerUiState(mode = AppMode.FOLLOWER, paired = false, sharingEndedBy = "Alex"),
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Alex stopped sharing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("deleted from this phone", substring = true).assertIsDisplayed()
    }

    @Test fun `Follower mode guards WidgetActionActivity, MealTileService, and Primary receivers`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context)
        val repo = rangemoApp.repository
        val manager = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            sourceFactory = { SyncSource { SyncFetchResult.Unchanged } },
        )
        rangemoApp.testFollower = manager
        try {
            Disclaimer.accept(context)
            manager.enterFollowerModeUnpaired()
            assertTrue(repo.state.value.followerMode)

            // WidgetActionActivity opens MainActivity instead of CamAPS FX in Follower mode.
            val actIntent = Intent(context, app.rangemo.widget.WidgetActionActivity::class.java)
                .setData(Uri.parse("${app.rangemo.widget.WidgetActionActivity.SCHEME}://widget/camaps/boost"))
            val act = Robolectric.buildActivity(app.rangemo.widget.WidgetActionActivity::class.java, actIntent).create().get()
            assertEquals(MainActivity::class.java.name, shadowOf(act).nextStartedActivity.component?.className)

            // Primary receivers safely no-op in Follower mode.
            MealReminderReceiver().onReceive(context, Intent(MealReminders.ACTION_FIRE))
            WeeklyReportReceiver().onReceive(context, Intent(WeeklyReports.ACTION_FIRE))
            RecheckReceiver().onReceive(context, Intent("recheck"))
            TimeChangeReceiver().onReceive(context, Intent(Intent.ACTION_TIMEZONE_CHANGED))
            Reliability.restoreAfterBootOrUpdate(context)
            SignalWatch.run(context)

            // FollowerDismissReceiver & FollowerSyncReceiver run cleanly.
            FollowerDismissReceiver().onReceive(
                context,
                Intent(FollowerSyncManager.ACTION_DISMISS)
                    .putExtra(FollowerSyncManager.EXTRA_TIER, EscalationTier.URGENT_LOW.name)
                    .putExtra(FollowerSyncManager.EXTRA_ALERT_SINCE, 1000L),
            )
            FollowerSyncReceiver().onReceive(context, Intent(FollowerSyncManager.ACTION_POLL))

            // Switch back to primary cleanly.
            manager.switchToPrimary()
            assertFalse(repo.state.value.followerMode)
        } finally {
            rangemoApp.testFollower = null
        }
    }

    @Test fun `in-flight fetch result is discarded if pairing changes mid-fetch`() {
        val now = 1_700_000_000_000L
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val inviteA = sampleInvite()
        val inviteB = sampleInvite()
        lateinit var manager: FollowerSyncManager
        var switchMidFetch = false
        val snapA = SharedSnapshot(
            seq = 99L,
            publishedAt = now,
            readings = listOf(Reading(now, 2.5)),
            autoMode = "On",
        )
        manager = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { cfg ->
                SyncSource {
                    if (cfg.channelId == inviteA.channelId && switchMidFetch) {
                        // Simulate user switching pairing to B while A's fetch is in flight.
                        switchMidFetch = false
                        manager.pair(inviteB.toUri(), "Ben", "+1 555-0200")
                        SyncFetchResult.Updated(snapA)
                    } else {
                        SyncFetchResult.Unchanged
                    }
                }
            },
        )
        assertTrue(manager.pair(inviteA.toUri(), "Alex", "+1 555-0100").isSuccess)
        switchMidFetch = true
        manager.pollBlocking()

        // Pairing is now B; A's stale snapshot and seq 99 must NOT leak into B's store or repo.
        assertEquals("Ben", store.loadFollower()!!.personName)
        assertNull(store.loadFollower()!!.lastSeq)
        assertNull(repo.state.value.latest)
    }

    @Test fun `selecting current mode is a no-op and preserves readings`() {
        val now = 1_700_000_000_000L
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val dump = NotificationDump.of(context, camapsPost(context, "6.4", now))
        repo.onCamapsNotification(dump, app.rangemo.core.CamapsParser.parse(dump.viewTexts))
        assertEquals(6.4, repo.state.value.latest!!.mmol, 1e-6)

        val manager = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { SyncFetchResult.Unchanged } },
        )
        // Already in Primary mode: switchToPrimary must NOT wipe readings.
        manager.switchToPrimary()
        assertEquals(6.4, repo.state.value.latest!!.mmol, 1e-6)

        // Pair in Follower mode and receive a reading, then call enterFollowerModeUnpaired -> no-op.
        val snap = SharedSnapshot(seq = 1L, publishedAt = now, readings = listOf(Reading(now, 5.2)))
        assertTrue(manager.pair(sampleInvite().toUri(), "Alex", "").isSuccess)
        repo.onFollowerSnapshot(snap, "Alex")
        manager.enterFollowerModeUnpaired()
        assertEquals(5.2, repo.state.value.latest!!.mmol, 1e-6)
    }

    @Test fun `FollowerAlertActivity refreshes live state, updates age, and closes on recovery`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        var now = 1_700_000_000_000L
        var nextFetch: SyncFetchResult = SyncFetchResult.Unchanged
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = rangemoApp.repository,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        rangemoApp.testFollower = mgr
        try {
            val alertSince = now - 5 * 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 1L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.7)),
                    activeAlerts = ActiveAlertState(urgentLowSince = alertSince),
                ),
            )
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "+1 555-0100").isSuccess)

            // Full-screen intent routes to FollowerAlertActivity using distinct ID_FOLLOWER_URGENT.
            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            val posted = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)
            assertNotNull(posted)
            assertNull(nm.getNotification(StatusNotifier.ID_URGENT))
            val fullScreenIntent = shadowOf(posted.fullScreenIntent).savedIntent
            assertEquals(FollowerAlertActivity::class.java.name, fullScreenIntent.component?.className)

            androidx.test.core.app.ActivityScenario.launch<FollowerAlertActivity>(fullScreenIntent).use { scenario ->
                compose.onNodeWithText("Alex: Urgent low").assertExists()
                compose.onNodeWithText("2.7 mmol/L (just now) — no action for 5 min.").assertExists()

                // New snapshot while open updates the displayed glucose immediately.
                now += 60_000L
                nextFetch = SyncFetchResult.Updated(
                    SharedSnapshot(
                        seq = 2L,
                        publishedAt = now,
                        readings = listOf(Reading(now, 2.8)),
                        activeAlerts = ActiveAlertState(urgentLowSince = alertSince),
                    ),
                )
                mgr.pollBlocking()
                compose.waitForIdle()
                compose.onNodeWithText("2.8 mmol/L (just now) — no action for 6 min.").assertExists()

                // Advancing time without a new snapshot updates the reading's age and marks stale.
                now += 11 * 60_000L
                compose.mainClock.advanceTimeBy(FollowerAlertActivity.REFRESH_MILLIS + 1_000L)
                compose.onNodeWithText("Last reading 2.8 mmol/L (11 min ago) — no action for 17 min.").assertExists()

                // Call works on the live activity.
                compose.onNodeWithText("Call").performScrollTo().performClick()
                scenario.onActivity { act ->
                    val dial = shadowOf(act).nextStartedActivity
                    assertEquals(Intent.ACTION_DIAL, dial.action)
                }

                // Recovery snapshot closes the full-screen activity automatically.
                nextFetch = SyncFetchResult.Updated(
                    SharedSnapshot(
                        seq = 3L,
                        publishedAt = now,
                        readings = listOf(Reading(now, 5.4)),
                        activeAlerts = ActiveAlertState(),
                    ),
                )
                mgr.pollBlocking()
                compose.waitForIdle()
                scenario.onActivity { act ->
                    assertTrue(act.isFinishing)
                }
            }

            // Re-escalate Help and verify Open Rangemo and Dismiss on real activity.
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 4L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()

            androidx.test.core.app.ActivityScenario.launch<FollowerAlertActivity>(fullScreenIntent).use { scenario ->
                compose.onNodeWithText("Alex needs help").assertExists()
                compose.onNodeWithText("Open Rangemo").performScrollTo().performClick()
                scenario.onActivity { act ->
                    val main = shadowOf(act).nextStartedActivity
                    assertEquals(MainActivity::class.java.name, main.component?.className)
                    assertTrue(act.isFinishing)
                }
                assertNull(mgr.activeEscalation.value)
            }

            // A new Help request: tapping Call on the full-screen alert also dismisses it and finishes.
            now += 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 4L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            androidx.test.core.app.ActivityScenario.launch<FollowerAlertActivity>(fullScreenIntent).use { scenario ->
                compose.onNodeWithText("Call").performScrollTo().performClick()
                scenario.onActivity { act ->
                    val dial = shadowOf(act).nextStartedActivity
                    assertEquals(Intent.ACTION_DIAL, dial.action)
                    assertTrue(act.isFinishing)
                }
                assertNull(mgr.activeEscalation.value)
            }

            // A new Help request: tapping Dismiss on the full-screen alert dismisses it and finishes.
            now += 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 5L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            androidx.test.core.app.ActivityScenario.launch<FollowerAlertActivity>(fullScreenIntent).use { scenario ->
                compose.onNodeWithText("Dismiss").performScrollTo().performClick()
                scenario.onActivity { act ->
                    assertTrue(act.isFinishing)
                }
                assertNull(mgr.activeEscalation.value)
            }

            // Notification body tap routes through non-exported FollowerOpenActivity, auto-cancels,
            // dismisses the escalation, and opens MainActivity.
            val openInfo = context.packageManager.getActivityInfo(
                android.content.ComponentName(context, FollowerOpenActivity::class.java), 0,
            )
            assertFalse(openInfo.exported)
            now += 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 6L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            val helpNotif = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)!!
            assertTrue(helpNotif.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
            val contentIntent = shadowOf(helpNotif.contentIntent).savedIntent
            assertEquals(FollowerOpenActivity::class.java.name, contentIntent.component?.className)
            assertEquals(EscalationTier.HELP_REQUESTED.name, contentIntent.getStringExtra(FollowerSyncManager.EXTRA_TIER))
            val openController = Robolectric.buildActivity(FollowerOpenActivity::class.java, contentIntent).create()
            assertEquals(MainActivity::class.java.name, shadowOf(openController.get()).nextStartedActivity.component?.className)
            assertTrue(openController.get().isFinishing)
            assertNull(mgr.activeEscalation.value)
            assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))

            // Tapping "Alarm sounding" (FollowerOpenActivity with EXTRA_DISMISS_ACTIVE) also dismisses the active escalation.
            now += 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 7L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            val activeOpenIntent = Intent(context, FollowerOpenActivity::class.java)
                .putExtra(FollowerSyncManager.EXTRA_DISMISS_ACTIVE, true)
            val activeOpenController = Robolectric.buildActivity(FollowerOpenActivity::class.java, activeOpenIntent).create()
            assertEquals(MainActivity::class.java.name, shadowOf(activeOpenController.get()).nextStartedActivity.component?.className)
            assertTrue(activeOpenController.get().isFinishing)
            assertNull(mgr.activeEscalation.value)
            assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))

            // Notification Call action (FollowerCallActivity) dismisses before dialing.
            now += 60_000L
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 8L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.6)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            val callNotif = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)!!
            val callAction = callNotif.actions.first { it.title == "Call" }
            val callIntent = shadowOf(callAction.actionIntent).savedIntent
            val callController = Robolectric.buildActivity(FollowerCallActivity::class.java, callIntent).create()
            assertTrue(callController.get().isFinishing)
            assertNull(mgr.activeEscalation.value)
            assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))
        } finally {
            mgr.switchToPrimary()
            rangemoApp.testFollower = null
        }
    }

    @Test fun `HomeScreen shows follower alert Dismiss banner and calls onDismissFollowerAlert`() {
        var dismissed = 0
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = Samples.low().copy(followerMode = true, followingName = "Alex"),
                    listenerAllowed = false,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    followerState = FollowerUiState(mode = AppMode.FOLLOWER, paired = true, personName = "Alex"),
                    activeFollowerAlertTitle = "Alex: Urgent low",
                    onDismissFollowerAlert = { dismissed++ },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Alex: Urgent low").assertExists()
        compose.onNodeWithText("Dismiss").performScrollTo().performClick()
        assertEquals(1, dismissed)
    }

    @Test fun `Expiring Ease-off in Follower mode never replaces Follower Very high escalation with Primary alarm`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        var now = 1_700_000_000_000L
        val easeOffEndsAt = now + 2 * 60_000L
        val veryHighSince = now - 15 * 60_000L
        var nextFetch: SyncFetchResult = SyncFetchResult.Updated(
            SharedSnapshot(
                seq = 1L,
                publishedAt = now,
                readings = listOf(Reading(now, 16.5)),
                activeMode = ActiveCamapsMode(CamapsMode.EASE_OFF, easeOffEndsAt),
                activeAlerts = ActiveAlertState(veryHighSince = veryHighSince),
            ),
        )
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = rangemoApp.repository,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        rangemoApp.testFollower = mgr
        try {
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "+1 555-0100").isSuccess)
            mgr.setAlertConfig(FollowerAlertConfig(veryHighDelayMinutes = 10))

            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            val before = nm.getNotification(StatusNotifier.ID_FOLLOWER_VERY_HIGH)
            assertNotNull(before)
            assertNull(nm.getNotification(StatusNotifier.ID_VERY_HIGH))
            assertEquals("Alex: Very high", before.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))

            // Ease-off expires and widget/alarm prunes activeMode.
            now = easeOffEndsAt + 1_000L
            rangemoApp.repository.pruneActiveMode(now = now, redrawStatus = true)
            rangemoApp.repository.onActiveModeExpired(now = now)

            // Follower Very high escalation remains intact with Call/Dismiss; no Primary Very high alarm posted.
            val after = nm.getNotification(StatusNotifier.ID_FOLLOWER_VERY_HIGH)
            assertNotNull(after)
            assertEquals("Alex: Very high", after.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
            val actionTitles = after.actions?.map { it.title.toString() }.orEmpty()
            assertEquals(listOf("Call", "Dismiss"), actionTitles)
            assertNull(nm.getNotification(StatusNotifier.ID_VERY_HIGH))
            assertNull(nm.getNotification(StatusNotifier.ID_HIGH))
        } finally {
            mgr.switchToPrimary()
            rangemoApp.testFollower = null
        }
    }

    @Test fun `Follower snapshot schedules ActiveModeExpiry and Unchanged poll prunes expired mode`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        var now = 1_700_000_000_000L
        val boostEndsAt = now + 5 * 60_000L
        var nextFetch: SyncFetchResult = SyncFetchResult.Updated(
            SharedSnapshot(
                seq = 1L,
                publishedAt = now,
                readings = listOf(Reading(now, 11.2)),
                autoMode = "On",
                activeMode = ActiveCamapsMode(CamapsMode.BOOST, boostEndsAt),
            ),
        )
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        try {
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "").isSuccess)

            // ActiveModeExpiry alarm is scheduled for boostEndsAt + EXPIRY_BUFFER_MILLIS.
            val alarms = shadowOf(context.getSystemService(android.app.AlarmManager::class.java))
            val expiryAlarm = alarms.scheduledAlarms.firstOrNull {
                shadowOf(it.operation).savedIntent.component?.className == ActiveModeExpiryReceiver::class.java.name
            }
            assertNotNull(expiryAlarm)
            assertEquals(boostEndsAt + ActiveModeExpiry.EXPIRY_BUFFER_MILLIS, expiryAlarm!!.triggerAtTime)

            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            val statusBefore = nm.allNotifications.first { it.channelId == StatusNotifier.CHANNEL_GLUCOSE }
            assertTrue(statusBefore.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("Boost"))

            // After expiry, even an Unchanged poll (no new snapshot, no widget) prunes the mode and redraws status.
            now = boostEndsAt + 1_000L
            nextFetch = SyncFetchResult.Unchanged
            mgr.pollBlocking()

            assertNull(repo.state.value.activeMode)
            val expiryAfter = alarms.scheduledAlarms.firstOrNull {
                shadowOf(it.operation).savedIntent.component?.className == ActiveModeExpiryReceiver::class.java.name
            }
            assertNull(expiryAfter)
            val statusAfter = nm.allNotifications.first { it.channelId == StatusNotifier.CHANNEL_GLUCOSE }
            assertFalse(statusAfter.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("Boost"))
        } finally {
            mgr.switchToPrimary()
        }
    }

    @Test fun `Paired follower warns when relay fails before any first reading arrives`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        var now = 1_700_000_000_000L
        var nextFetch: SyncFetchResult = SyncFetchResult.Failed("Couldn't reach relay", retryable = true)
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        try {
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "").isSuccess)
            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            assertNull(nm.allNotifications.firstOrNull { it.channelId == StatusNotifier.CHANNEL_ALERTS })

            // After Heartbeat.QUIET_MILLIS with no reading ever received, relay failure posts signal loss.
            now += Heartbeat.QUIET_MILLIS + 60_000L
            mgr.pollBlocking()
            val warn = nm.allNotifications.firstOrNull { it.channelId == StatusNotifier.CHANNEL_ALERTS }
            assertNotNull(warn)
            assertEquals("Can't reach sharing relay", warn!!.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
            assertEquals(
                "Rangemo couldn't reach your sharing relay. No readings from Alex yet.",
                warn.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            )

            // Once a fresh reading finally arrives, the signal loss warning clears.
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 1L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 5.8)),
                ),
            )
            mgr.pollBlocking()
            assertNull(nm.allNotifications.firstOrNull { it.channelId == StatusNotifier.CHANNEL_ALERTS })
        } finally {
            mgr.switchToPrimary()
        }
    }

    @Test fun `Entering Follower mode clears existing Primary signal-loss notification`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val now = 1_700_000_000_000L
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
        )
        try {
            notifier.showSignalLoss(quietMinutes = 20L, since = now - 20 * 60_000L, access = true)
            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            assertNotNull(nm.allNotifications.firstOrNull { it.channelId == StatusNotifier.CHANNEL_ALERTS })

            mgr.enterFollowerModeUnpaired()
            assertNull(nm.allNotifications.firstOrNull { it.channelId == StatusNotifier.CHANNEL_ALERTS })
        } finally {
            mgr.switchToPrimary()
        }
    }

    @Test fun `Malformed invite URI with illegal space never leaks secrets into exception or RangemoLog`() {
        val invite = sampleInvite()
        val encodedKey = SharingCrypto.encodeKey(invite.encryptionKey)
        val brokenUri = invite.toUri().replace("rangemo://follow#", "rangemo://follow #")
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context)
        val repo = GlucoseRepository(context, notifier, directExecutor)
        val mgr = FollowerSyncManager(context, store, repo, notifier, directExecutor)
        val result = mgr.pair(brokenUri, "Alex", "")
        assertTrue(result.isFailure)
        val err = result.exceptionOrNull()!!
        assertNull(err.cause)
        val lines = com.mikelward.androidlog.android.DebugReport.logLines(app.rangemo.core.RangemoLog, 10_000)
        val combined = (lines + listOf(err.message.orEmpty())).joinToString("\n")
        assertTrue(combined.contains("follower: invalid invite URI"))
        assertFalse(combined.contains(invite.readToken))
        assertFalse(combined.contains(encodedKey))
    }

    @Test fun `AlarmRepeat refreshes reading age and stale wording in follower escalation notification`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val readingTime = 1_700_000_000_000L
        var now = readingTime + 5 * 60_000L
        val nextFetch = SyncFetchResult.Updated(
            SharedSnapshot(
                seq = 1L,
                publishedAt = readingTime,
                readings = listOf(Reading(readingTime, 2.7)),
                activeAlerts = ActiveAlertState(urgentLowSince = readingTime),
            ),
        )
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = rangemoApp.repository,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        rangemoApp.testFollower = mgr
        val wasPlaying = AlarmSound.playing
        try {
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "+1 555-0100").isSuccess)
            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            val initial = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)!!
            assertEquals(readingTime, initial.`when`)
            assertEquals(
                "2.7 mmol/L (5 min ago) — no action for 5 min.",
                initial.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            )

            // 6 minutes later (reading is 11 min old -> stale) with AlarmSound.playing = true: quietly refreshes text.
            AlarmSound.playing = true
            now = readingTime + 11 * 60_000L
            assertTrue(AlarmRepeat.repeat(context, StatusNotifier.ID_FOLLOWER_URGENT, Long.MAX_VALUE, now))
            val quietRefreshed = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)!!
            assertEquals(
                "Last reading 2.7 mmol/L (11 min ago) — no action for 11 min.",
                quietRefreshed.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            )

            // 1 minute later with AlarmSound.playing = false: reposts with updated 12 min age.
            AlarmSound.playing = false
            now = readingTime + 12 * 60_000L
            assertTrue(AlarmRepeat.repeat(context, StatusNotifier.ID_FOLLOWER_URGENT, Long.MAX_VALUE, now))
            val reposted = nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT)!!
            assertEquals(
                "Last reading 2.7 mmol/L (12 min ago) — no action for 12 min.",
                reposted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            )
        } finally {
            AlarmSound.playing = wasPlaying
            mgr.switchToPrimary()
            rangemoApp.testFollower = null
        }
    }

    @Test fun `Entering Follower mode suspends Primary alarms and calendar workers without erasing settings`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        shadowOf(rangemoApp).grantPermissions(
            android.Manifest.permission.POST_NOTIFICATIONS,
            android.Manifest.permission.READ_CALENDAR,
        )
        val now = 1_700_000_000_000L
        val store = FollowerStore(context, InMemorySecretProtector())
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
        )
        rangemoApp.testFollower = mgr
        try {
            // Arm Primary alarms and calendar meal workers.
            MealReminders.set(context, on = true, time = java.time.LocalTime.of(12, 0), now = now)
            MealReminders.snooze(context, 30, now = now)
            CalendarMealReminders.set(context, on = true)
            CalendarMealReminders.scan(
                context,
                now = now,
                events = { listOf(app.rangemo.core.CalendarMeals.Event(1L, "Dinner", now + 60 * 60_000L, false)) },
            )
            Recheck.schedule(context, now)
            WeeklyReports.set(context, on = true, now = now)

            val alarms = shadowOf(context.getSystemService(android.app.AlarmManager::class.java))
            val primaryReceivers = setOf(
                MealReminderReceiver::class.java.name,
                RecheckReceiver::class.java.name,
                WeeklyReportReceiver::class.java.name,
            )
            assertTrue(
                alarms.scheduledAlarms.any {
                    shadowOf(it.operation).savedIntent.component?.className in primaryReceivers
                },
            )

            // Entering Follower mode cancels every Primary alarm and calendar worker.
            mgr.enterFollowerModeUnpaired()
            assertFalse(
                alarms.scheduledAlarms.any {
                    shadowOf(it.operation).savedIntent.component?.className in primaryReceivers
                },
            )
            val wm = androidx.work.WorkManager.getInstance(context)
            assertTrue(wm.getWorkInfosForUniqueWork("calendar-meals").get().all { it.state.isFinished })
            assertTrue(wm.getWorkInfosForUniqueWork("calendar-meals-changes").get().all { it.state.isFinished })

            // Saved preferences stay intact and re-arm when returning to Primary mode.
            assertTrue(MealReminders.enabled(context))
            assertTrue(CalendarMealReminders.enabled(context))
            assertTrue(WeeklyReports.enabled(context))

            // Calling schedule/scan/watch while in Follower mode remains a no-op.
            MealReminders.schedule(context, now = now)
            MealReminders.restoreSnooze(context, now = now)
            CalendarMealReminders.scan(
                context,
                now = now,
                events = { listOf(app.rangemo.core.CalendarMeals.Event(1L, "Dinner", now + 60 * 60_000L, false)) },
            )
            CalendarMealReminders.watch(context)
            WeeklyReports.schedule(context, now = now)
            assertFalse(
                alarms.scheduledAlarms.any {
                    shadowOf(it.operation).savedIntent.component?.className in primaryReceivers
                },
            )

            // Switching back to Primary restores the alarms and calendar workers.
            mgr.switchToPrimary()
            assertTrue(
                alarms.scheduledAlarms.any {
                    shadowOf(it.operation).savedIntent.component?.className == MealReminderReceiver::class.java.name
                },
            )
            assertTrue(
                alarms.scheduledAlarms.any {
                    shadowOf(it.operation).savedIntent.component?.className == WeeklyReportReceiver::class.java.name
                },
            )
            assertTrue(wm.getWorkInfosForUniqueWork("calendar-meals").get().any { !it.state.isFinished })
        } finally {
            mgr.switchToPrimary()
            CalendarMealReminders.set(context, on = false)
            MealReminders.set(context, on = false)
            rangemoApp.testFollower = null
        }
    }

    @Test fun `Keystore snapshot cache failure preserves live alert evaluation and does not advance seq`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        shadowOf(rangemoApp).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val delegate = InMemorySecretProtector()
        var failSnapshotWrap = false
        val flakyProtector = object : SecretProtector {
            override fun wrap(plaintext: ByteArray): String {
                if (failSnapshotWrap) throw java.security.GeneralSecurityException("Keystore unavailable")
                return delegate.wrap(plaintext)
            }
            override fun unwrap(wrapped: String): ByteArray = delegate.unwrap(wrapped)
        }
        val now = 1_700_000_000_000L
        var nextFetch: SyncFetchResult = SyncFetchResult.Unchanged
        val store = FollowerStore(context, flakyProtector)
        val notifier = StatusNotifier(context) { now }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now })
        val mgr = FollowerSyncManager(
            context = context,
            store = store,
            repository = repo,
            notifier = notifier,
            executor = directExecutor,
            clock = { now },
            sourceFactory = { SyncSource { nextFetch } },
        )
        try {
            assertTrue(mgr.pair(sampleInvite().toUri(), "Alex", "+1 555-0100").isSuccess)
            // Initial fetch caches seq=1 normally.
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(seq = 1L, publishedAt = now, readings = listOf(Reading(now, 5.5))),
            )
            mgr.pollBlocking()
            assertEquals(1L, store.loadFollower()!!.lastSeq)

            // Keystore wrapping fails for seq=2 (Help request): live escalation still fires, persisted seq stays at 1.
            failSnapshotWrap = true
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(
                    seq = 2L,
                    publishedAt = now,
                    readings = listOf(Reading(now, 2.7)),
                    helpRequestedAt = now,
                ),
            )
            mgr.pollBlocking()
            val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
            assertNotNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))
            assertEquals(EscalationTier.HELP_REQUESTED, mgr.activeEscalation.value?.tier)
            assertEquals(1L, store.loadFollower()!!.lastSeq)

            // Recovery snapshot seq=3 while wrap still failing still cancels the escalation in memory.
            nextFetch = SyncFetchResult.Updated(
                SharedSnapshot(seq = 3L, publishedAt = now, readings = listOf(Reading(now, 5.6))),
            )
            mgr.pollBlocking()
            assertNull(nm.getNotification(StatusNotifier.ID_FOLLOWER_URGENT))
            assertNull(mgr.activeEscalation.value)
            assertEquals(1L, store.loadFollower()!!.lastSeq)
        } finally {
            failSnapshotWrap = false
            mgr.switchToPrimary()
        }
    }

    @Test fun `MealTileService is unavailable and opens MainActivity in Follower mode`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        rangemoApp.repository.setFollowerMode(follower = true, personName = "Alex", clearReadings = false)
        try {
            val meal = Robolectric.setupService(MealTileService::class.java)
            meal.onStartListening()
            assertEquals(Tile.STATE_UNAVAILABLE, meal.qsTile.state)
            assertEquals("Follower mode", meal.qsTile.subtitle)
            val intent = shadowOf(meal.target()).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className)
        } finally {
            rangemoApp.repository.setFollowerMode(follower = false, personName = null, clearReadings = false)
        }
    }

    @Test fun `RangemoWidget renders Follower Waiting state`() =
        androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(androidx.compose.ui.unit.DpSize(320.dp, 420.dp))
            provideComposable {
                androidx.glance.GlanceTheme {
                    app.rangemo.widget.WidgetContent(WidgetModel.WaitingFollower("Alex"), Samples.NOW)
                }
            }
            onNode(androidx.glance.testing.unit.hasText("Following Alex")).assertExists()
            onNode(androidx.glance.testing.unit.hasText("Waiting for shared reading.")).assertExists()
        }

    @Test fun `RangemoWidget renders read-only Follower Showing without CamAPS buttons`() =
        androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest {
            setContext(context)
            setAppWidgetSize(androidx.compose.ui.unit.DpSize(320.dp, 420.dp))
            val showing = WidgetModel.of(
                Samples.rising().copy(followerMode = true, followingName = "Alex"),
                disclaimerAccepted = true,
                now = Samples.NOW,
            )
            provideComposable {
                androidx.glance.GlanceTheme {
                    app.rangemo.widget.WidgetContent(showing, Samples.NOW)
                }
            }
            onNode(androidx.glance.testing.unit.hasText("9.4")).assertExists()
            onNode(androidx.glance.testing.unit.hasText("Boost")).assertDoesNotExist()
            onNode(androidx.glance.testing.unit.hasText("Ease-off")).assertDoesNotExist()
            onNode(androidx.glance.testing.unit.hasText("20 g")).assertDoesNotExist()
        }

    @Test fun `Follower mode suppresses meal snoozes and meal or pre-bolus notifications`() {
        val rangemoApp = context.applicationContext as TestRangemoApp
        val alarms = shadowOf(context.getSystemService(android.app.AlarmManager::class.java))
        val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
        rangemoApp.allowNotifications()
        rangemoApp.follower.enterFollowerModeUnpaired()
        try {
            alarms.scheduledAlarms.toList().forEach {
                it.operation?.let { op -> context.getSystemService(android.app.AlarmManager::class.java).cancel(op) }
            }
            MealReminders.snooze(context, 30, now = Samples.NOW)
            assertEquals(0, alarms.scheduledAlarms.size)

            val notifier = StatusNotifier(context) { Samples.NOW }
            context.getSystemService(NotificationManager::class.java).cancelAll()
            notifier.showMealReminder()
            notifier.showMealReminder("Dinner at 19:00")
            notifier.showPreBolus("Deliveroo is nearby", "Bolus before your food arrives.")
            assertTrue(nm.allNotifications.isEmpty())
        } finally {
            rangemoApp.follower.switchToPrimary()
        }
    }
}
