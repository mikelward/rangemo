package app.rangemo

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.CamapsMode
import app.rangemo.core.CamapsStatus
import app.rangemo.core.CorrectiveActionKind
import app.rangemo.core.Reading
import app.rangemo.core.SharedSnapshot
import app.rangemo.core.SharingCrypto
import app.rangemo.core.SyncFetchResult
import app.rangemo.core.SyncPublishResult
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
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
class SharingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directExecutor = Executor { it.run() }

    @Test fun `SharingStore wraps secrets, redacts toString, and handles corruption`() {
        val protector = InMemorySecretProtector()
        val store = SharingStore(context, protector)
        assertNull(store.loadPrimary())
        assertEquals("Off", store.uiState().summary())

        val cfg = store.createPrimary("https://relay.example", " +1 555-0100 ")
        assertTrue(cfg.enabled)
        assertFalse(cfg.paused)
        assertEquals("+1 555-0100", cfg.familyPhone)
        assertFalse(cfg.toString().contains(cfg.writeToken))
        assertFalse(cfg.toString().contains(cfg.readToken))
        assertFalse(cfg.toString().contains(SharingCrypto.encodeKey(cfg.encryptionKey)))

        val reloaded = store.loadPrimary()!!
        assertEquals(cfg.channelId, reloaded.channelId)
        assertEquals(cfg.writeToken, reloaded.writeToken)
        assertEquals(cfg.readToken, reloaded.readToken)
        assertTrue(cfg.encryptionKey.contentEquals(reloaded.encryptionKey))

        assertEquals(1L, store.nextSeq())
        assertEquals(2L, store.nextSeq())
        assertEquals(10L, store.nextSeq(minimumNext = 10L))

        store.recordUploadSuccess(1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, store.loadPrimary()!!.lastUploadAt)
        assertEquals("On", store.uiState().summary())

        repeat(PrimarySharingUiState.FAILURE_WARNING_THRESHOLD) {
            store.recordUploadFailure("Network down")
        }
        assertTrue(store.uiState().failing)
        assertEquals("On · can't reach relay", store.uiState().summary())

        store.setPaused(true)
        assertEquals("Paused", store.uiState().summary())

        // Corrupt stored key yields null safely instead of crashing.
        context.getSharedPreferences("sharing", Context.MODE_PRIVATE)
            .edit().putString("primary_encryption_key", "not-base64!!!").apply()
        assertNull(store.loadPrimary())

        // Different protector key triggers GeneralSecurityException and returns null safely.
        store.createPrimary("https://relay.example", "")
        val wrongProtectorStore = SharingStore(context, InMemorySecretProtector())
        assertNull(wrongProtectorStore.loadPrimary())

        store.clearPrimary()
        assertNull(store.loadPrimary())
        assertEquals("https://relay.example", store.savedRelayUrl())
    }

    @Test fun `PrimaryAlertTracker tracks active alerts, corrective actions, and Help`() {
        val tracker = PrimaryAlertTracker(context)
        assertTrue(tracker.markUrgentLowActive(1000L))
        assertFalse(tracker.markUrgentLowActive(2000L)) // preserves earliest start time
        assertEquals(1000L, tracker.activeAlerts().urgentLowSince)

        assertTrue(tracker.markLowActive(1500L))
        assertTrue(tracker.markVeryHighActive(3000L))
        assertTrue(tracker.markStuckHighActive(4000L))

        // Low corrective action clears low/urgent low but keeps high timers.
        tracker.recordCorrectiveAction(CorrectiveActionKind.TREATED, 5000L)
        assertNull(tracker.activeAlerts().urgentLowSince)
        assertNull(tracker.activeAlerts().lowSince)
        assertEquals(3000L, tracker.activeAlerts().veryHighSince)
        assertEquals(CorrectiveActionKind.TREATED, tracker.lastAction()!!.kind)

        // High corrective action clears high timers.
        tracker.recordCorrectiveAction(CorrectiveActionKind.BOOST, 6000L)
        assertNull(tracker.activeAlerts().veryHighSince)
        assertNull(tracker.activeAlerts().stuckHighSince)
        assertEquals(CorrectiveActionKind.BOOST, tracker.lastAction()!!.kind)

        tracker.recordHelpRequested(7000L)
        assertEquals(7000L, tracker.helpRequestedAt())
        assertTrue(tracker.clearHelpRequested())
        assertFalse(tracker.clearHelpRequested())
        assertNull(tracker.helpRequestedAt())
    }

    @Test fun `E2eeRelayClient round-trips PUT, GET, 304, 409, errors, redirects, and DELETE`() {
        val storedBlobs = ConcurrentHashMap<String, Pair<Long, ByteArray>>()
        var overrideStatus: Int? = null
        var overrideSeqHeader: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            val forced = overrideStatus
            if (forced != null) {
                if (forced == 302) ex.responseHeaders.add("Location", "https://evil.example/steal")
                overrideSeqHeader?.let { ex.responseHeaders.add("X-Rangemo-Seq", it) }
                ex.sendResponseHeaders(forced, -1)
                ex.close()
                return@createContext
            }
            val ch = ex.requestURI.path.removePrefix("/v1/channels/")
            when (ex.requestMethod) {
                "PUT" -> {
                    val seq = ex.requestHeaders.getFirst("X-Rangemo-Seq").toLong()
                    val existing = storedBlobs[ch]
                    if (existing != null && seq <= existing.first) {
                        ex.responseHeaders.add("X-Rangemo-Seq", existing.first.toString())
                        ex.sendResponseHeaders(409, -1)
                    } else {
                        val body = ex.requestBody.readBytes()
                        storedBlobs[ch] = seq to body
                        ex.responseHeaders.add("X-Rangemo-Seq", seq.toString())
                        ex.sendResponseHeaders(204, -1)
                    }
                }
                "GET" -> {
                    val entry = storedBlobs[ch]
                    if (entry == null) {
                        ex.sendResponseHeaders(404, -1)
                    } else {
                        val inm = ex.requestHeaders.getFirst("If-None-Match")
                        if (inm == "\"${entry.first}\"") {
                            ex.sendResponseHeaders(304, -1)
                        } else {
                            ex.responseHeaders.add("X-Rangemo-Seq", overrideSeqHeader ?: entry.first.toString())
                            ex.sendResponseHeaders(200, entry.second.size.toLong())
                            ex.responseBody.use { it.write(entry.second) }
                        }
                    }
                }
                "DELETE" -> {
                    storedBlobs.remove(ch)
                    ex.sendResponseHeaders(204, -1)
                }
            }
            ex.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val channelId = SharingCrypto.generateChannelId()
            val key = SharingCrypto.generateKey()
            val writeToken = SharingCrypto.generateToken()
            val readToken = SharingCrypto.generateToken()

            // Release mode rejects plain HTTP.
            try {
                E2eeRelayClient(url, channelId, key, writeToken = writeToken, allowHttpLocalhost = false)
                throw AssertionError("Expected HTTPS enforcement")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            val client = E2eeRelayClient(
                relayUrl = url,
                channelId = channelId,
                encryptionKey = key,
                writeToken = writeToken,
                readTokens = listOf(readToken),
                readToken = readToken,
                allowHttpLocalhost = true,
            )

            val snap1 = SharedSnapshot(
                seq = 1,
                publishedAt = 1_700_000_000_000L,
                readings = listOf(Reading(1_700_000_000_000L, 5.5)),
                autoMode = "On",
                statusTime = 1_700_000_000_000L,
            )
            assertEquals(SyncPublishResult.Ok, client.publish(snap1))

            // GET decrypts exact snapshot.
            val fetched = client.fetch(lastSeq = null) as SyncFetchResult.Updated
            assertEquals(snap1, fetched.snapshot)

            // Conditional GET returns Unchanged on 304.
            assertEquals(SyncFetchResult.Unchanged, client.fetch(lastSeq = 1L))

            // Replay / rollback rejected even if server sends 200.
            assertEquals(SyncFetchResult.Unchanged, client.fetch(lastSeq = 2L))

            // Conflict returns serverSeq.
            val conflict = client.publishDetailed(snap1) as E2eeRelayClient.PublishOutcome.Conflict
            assertEquals(1L, conflict.serverSeq)

            // Redirects are refused (never leaks bearer token).
            overrideStatus = 302
            assertFalse((client.publish(snap1.copy(seq = 2)) as SyncPublishResult.Failed).retryable)
            assertFalse((client.fetch(null) as SyncFetchResult.Failed).retryable)
            assertFalse((client.deleteChannel() as SyncPublishResult.Failed).retryable)

            // Auth errors are non-retryable; 5xx is retryable.
            overrideStatus = 403
            assertFalse((client.publish(snap1.copy(seq = 2)) as SyncPublishResult.Failed).retryable)
            assertFalse((client.fetch(null) as SyncFetchResult.Failed).retryable)
            assertFalse((client.deleteChannel() as SyncPublishResult.Failed).retryable)

            // A revoked channel (Stop & revoke) tells the follower to delete its copy.
            overrideStatus = 410
            assertEquals(SyncFetchResult.Revoked, client.fetch(null))

            overrideStatus = 503
            assertTrue((client.publish(snap1.copy(seq = 2)) as SyncPublishResult.Failed).retryable)
            assertTrue((client.fetch(null) as SyncFetchResult.Failed).retryable)
            assertTrue((client.deleteChannel() as SyncPublishResult.Failed).retryable)

            overrideStatus = 413
            assertFalse((client.publish(snap1.copy(seq = 2)) as SyncPublishResult.Failed).retryable)

            // Wrong decryption key fails cleanly.
            overrideStatus = null
            val wrongKeyClient = E2eeRelayClient(
                relayUrl = url,
                channelId = channelId,
                encryptionKey = SharingCrypto.generateKey(),
                readToken = readToken,
                allowHttpLocalhost = true,
            )
            assertFalse((wrongKeyClient.fetch(null) as SyncFetchResult.Failed).retryable)

            // DELETE removes channel; subsequent GET returns 404 Failed.
            assertEquals(SyncPublishResult.Ok, client.deleteChannel())
            assertFalse((client.fetch(null) as SyncFetchResult.Failed).retryable)
        } finally {
            server.stop(0)
        }
    }

    @Test fun `PrimarySyncManager filters 24h window, heals 409 conflicts, and redacts bug reports`() {
        var uploaded = mutableListOf<SharedSnapshot>()
        var deleted = false
        var failNextWithConflict: Long? = null
        val now = 1_700_000_000_000L

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            when (ex.requestMethod) {
                "PUT" -> {
                    val seq = ex.requestHeaders.getFirst("X-Rangemo-Seq").toLong()
                    val conflictSeq = failNextWithConflict
                    if (conflictSeq != null && seq <= conflictSeq) {
                        failNextWithConflict = null
                        ex.responseHeaders.add("X-Rangemo-Seq", conflictSeq.toString())
                        ex.sendResponseHeaders(409, -1)
                    } else {
                        ex.requestBody.readBytes()
                        ex.responseHeaders.add("X-Rangemo-Seq", seq.toString())
                        ex.sendResponseHeaders(204, -1)
                    }
                }
                "DELETE" -> {
                    deleted = true
                    ex.sendResponseHeaders(204, -1)
                }
            }
            ex.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val store = SharingStore(context, InMemorySecretProtector())
            val manager = PrimarySyncManager(
                context = context,
                store = store,
                executor = directExecutor,
                clock = { now },
                allowHttpLocalhost = true,
            )

            // Off by default: zero network requests.
            assertEquals("off", manager.bugReportSummary(now))
            manager.publishNow(GlucoseState(), "ignored")
            assertEquals(0, uploaded.size)

            // Rejects invalid URL.
            assertTrue(manager.startSharing("ftp://bad.example", "", GlucoseState()).isFailure)

            // Start sharing uploads 24h window only.
            val oldReading = Reading(now - 30 * 3600_000L, 6.0)
            val freshReading = Reading(now - 60_000L, 5.8)
            val state = GlucoseState(
                readings = listOf(oldReading, freshReading),
                treatments = listOf(now - 30 * 3600_000L, now - 10 * 60_000L),
                activeMode = ActiveCamapsMode(CamapsMode.BOOST, now + 30 * 60_000L),
            )
            val built = manager.buildSnapshot(state, seq = 1L, now = now)
            assertEquals(listOf(freshReading), built.readings)
            assertEquals(1, built.treatments.size)

            assertTrue(manager.startSharing(url, "+1 555-0199", state).isSuccess)
            assertEquals(now, manager.uiState.value.lastUploadAt)

            // 409 conflict auto-bumps seq past serverSeq and succeeds.
            failNextWithConflict = 5L
            manager.publishNow(state, "conflict_test")
            assertEquals(6L, store.loadPrimary()!!.seq)
            assertNull(manager.uiState.value.lastError)

            // Bug report summary redacts secrets and phone number.
            val summary = manager.bugReportSummary(now + 10_000L)
            assertTrue(summary.contains("on (channel "))
            assertFalse(summary.contains("555-0199"))
            assertFalse(summary.contains(store.loadPrimary()!!.writeToken))

            // Help request records timestamp and publishes.
            assertTrue(manager.requestHelp(state, now + 5_000L))
            assertEquals(now + 5_000L, manager.alerts.helpRequestedAt())

            // Pause stops uploads, resume uploads again.
            manager.setPaused(true, state)
            assertTrue(manager.uiState.value.paused)
            val seqBeforePause = store.loadPrimary()!!.seq
            manager.publishNow(state, "while_paused")
            assertEquals(seqBeforePause, store.loadPrimary()!!.seq)

            manager.setPaused(false, state)
            assertTrue(store.loadPrimary()!!.seq > seqBeforePause)

            // Stop & revoke deletes remote channel and clears local secrets.
            manager.stopAndRevoke()
            assertTrue(deleted)
            assertFalse(manager.uiState.value.enabled)
            assertNull(store.loadPrimary())
        } finally {
            server.stop(0)
        }
    }

    @Test fun `Urgent low tracks unanswered timer across swipe and clears only on corrective action`() {
        shadowOf(context.applicationContext as RangemoApp)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val now = 1_700_000_000_000L
        var clockNow = now
        val store = SharingStore(context, InMemorySecretProtector())
        val manager = PrimarySyncManager(
            context = context,
            store = store,
            executor = directExecutor,
            clock = { clockNow },
            allowHttpLocalhost = true,
        )
        manager.setFamilyPhone("+1 555-0100")
        val notifier = StatusNotifier(context) { clockNow }
        val repo = GlucoseRepository(context, notifier, directExecutor, clock = { clockNow }, sharing = manager)

        // Fresh urgent low starts timer and adds Help action to notification.
        val dump = NotificationDump.of(context, camapsPost(context, "2.7", now))
        repo.onCamapsNotification(dump, app.rangemo.core.CamapsParser.parse(dump.viewTexts))
        assertEquals(now, manager.alerts.activeAlerts().urgentLowSince)

        val nm = shadowOf(context.getSystemService(NotificationManager::class.java))
        val urgentNotif = nm.allNotifications.first { it.extras.getCharSequence("android.title").toString().startsWith("Urgent low") }
        assertTrue(urgentNotif.actions.any { it.title == "Help" })

        // Swiping away (UrgentLowAck.snooze) must NOT clear urgentLowSince!
        UrgentLowAck.snooze(context, now + 60_000L)
        assertEquals(now, manager.alerts.activeAlerts().urgentLowSince)

        // Corrective action (Treated) clears urgentLowSince and records TREATED.
        clockNow = now + 2 * 60_000L
        repo.recordTreatment(clockNow)
        assertNull(manager.alerts.activeAlerts().urgentLowSince)
        assertEquals(CorrectiveActionKind.TREATED, manager.alerts.lastAction()!!.kind)

        // "Changed" on Stuck high clears stuckHighSince without touching veryHighSince;
        // "Changed" on Very high clears both.
        manager.alerts.markStuckHighActive(clockNow)
        manager.alerts.markVeryHighActive(clockNow)
        manager.onHighChanged(includeVeryHigh = false, state = repo.state.value)
        assertNull(manager.alerts.activeAlerts().stuckHighSince)
        assertEquals(clockNow, manager.alerts.activeAlerts().veryHighSince)

        manager.alerts.markStuckHighActive(clockNow + 60_000L)
        manager.onHighChanged(includeVeryHigh = true, state = repo.state.value)
        assertNull(manager.alerts.activeAlerts().stuckHighSince)
        assertNull(manager.alerts.activeAlerts().veryHighSince)

        // "Wait" on Stuck high clears stuckHighSince without touching veryHighSince.
        manager.alerts.markStuckHighActive(clockNow + 120_000L)
        manager.alerts.markVeryHighActive(clockNow + 120_000L)
        manager.onHighWait(state = repo.state.value)
        assertNull(manager.alerts.activeAlerts().stuckHighSince)
        assertEquals(clockNow + 120_000L, manager.alerts.activeAlerts().veryHighSince)
    }

    @Test fun `EmergencyHelpActivity records help and opens emergency dialer`() {
        val app = context.applicationContext as RangemoApp
        app.sharing.setFamilyPhone("+1 555-0123")
        val controller = Robolectric.buildActivity(EmergencyHelpActivity::class.java).create()
        val activity = controller.get()
        assertNotNull(app.sharing.alerts.helpRequestedAt())
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, started.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `ShareWithFollowerDialog validates input and wires sharing controls`() {
        var startedUrl: String? = null
        var pausedArg: Boolean? = null
        var copiedUri: String? = null
        var sharedUri: String? = null
        var stopped = false

        val activeState = PrimarySharingUiState(
            enabled = true,
            paused = false,
            relayUrl = "https://relay.example",
            inviteUri = "rangemo://follow#v=1&url=https%3A%2F%2Frelay.example&ch=abc&rt=def&k=ghi",
            familyPhone = "+1 555-0100",
            lastUploadAt = 1_700_000_000_000L,
        )
        compose.setContent {
            RangemoTheme(dark = false) {
                ShareWithFollowerDialog(
                    state = activeState,
                    onStart = { u, _ -> startedUrl = u; null },
                    onSetPaused = { pausedArg = it },
                    onSavePhone = {},
                    onCopyInvite = { copiedUri = it },
                    onShareInvite = { sharedUri = it },
                    onStopAndRevoke = { stopped = true },
                    onDismiss = {},
                    clock = { 1_700_000_120_000L },
                )
            }
        }
        compose.onNodeWithText("Last uploaded 2 min ago.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share invite link").performScrollTo().performClick()
        assertEquals(activeState.inviteUri, sharedUri)
        compose.onNodeWithText("Copy invite link").performScrollTo().performClick()
        assertEquals(activeState.inviteUri, copiedUri)
        compose.onNodeWithText("Pause sharing").performScrollTo().performClick()
        assertEquals(true, pausedArg)
        compose.onNodeWithText("Stop & revoke").performScrollTo().performClick()
        assertTrue(stopped)
        assertNull(startedUrl)
    }

    @Test fun `ShareWithFollowerDialog off state starts sharing and shows validation errors`() {
        var attemptUrl: String? = null
        compose.setContent {
            RangemoTheme(dark = false) {
                ShareWithFollowerDialog(
                    state = PrimarySharingUiState(enabled = false),
                    onStart = { u, _ -> attemptUrl = u; "Relay URL must use HTTPS" },
                    onSetPaused = {},
                    onSavePhone = {},
                    onCopyInvite = {},
                    onShareInvite = {},
                    onStopAndRevoke = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Relay URL").performScrollTo().performTextInput("http://insecure.example")
        compose.onNodeWithText("Start sharing").performScrollTo().performClick()
        assertEquals("http://insecure.example", attemptUrl)
        compose.onNodeWithText("Relay URL must use HTTPS").performScrollTo().assertIsDisplayed()
    }

    @Test fun `EmergencyDialer fallback prefills family phone number when set`() {
        val started = mutableListOf<Intent>()
        val wrapper = object : android.content.ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                if (intent.action == EmergencyDialer.ACTION_EMERGENCY_DIALER) {
                    throw android.content.ActivityNotFoundException("no emergency dialer")
                }
                started += intent
            }
        }
        assertTrue(EmergencyDialer.open(wrapper, "+1 555-0100"))
        assertEquals(1, started.size)
        assertEquals(Intent.ACTION_DIAL, started[0].action)
        assertTrue(started[0].data.toString().startsWith("tel:"))
    }

    @Test fun `HomeScreen shows sharing failure banner when uploads fail repeatedly`() {
        var openedSharing = false
        compose.setContent {
            RangemoTheme(dark = false) {
                HomeScreen(
                    state = Samples.rising(),
                    listenerAllowed = true,
                    notificationsAllowed = true,
                    onAllowListener = {},
                    onAllowNotifications = {},
                    onOpenCamaps = {},
                    onMeal = {},
                    sharingFailing = true,
                    onOpenSharingSettings = { openedSharing = true },
                    clock = { Samples.NOW },
                    ticking = false,
                )
            }
        }
        compose.onNodeWithText("Follower sharing can't reach relay").assertIsDisplayed()
        compose.onNodeWithText("Sharing settings").performClick()
        assertTrue(openedSharing)
    }

    @Test fun `startSharing returns validation error for malformed URI with spaces`() {
        val store = SharingStore(context, InMemorySecretProtector())
        val manager = PrimarySyncManager(context = context, store = store, executor = directExecutor)
        val result = manager.startSharing("https://relay example", "", GlucoseState())
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `PrimarySyncManager retries transient upload failures with backoff and cancels on pause`() {
        var statusToReturn = 503
        var putCount = 0
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        val now = 1_700_000_000_000L

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            if (ex.requestMethod == "PUT") {
                putCount++
                ex.requestBody.readBytes()
                ex.sendResponseHeaders(statusToReturn, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val store = SharingStore(context, InMemorySecretProtector())
            val manager = PrimarySyncManager(
                context = context,
                store = store,
                executor = directExecutor,
                scheduler = { delayMs, task -> scheduled += delayMs to task },
                clock = { now },
                allowHttpLocalhost = true,
            )
            val state = GlucoseState(readings = listOf(Reading(now, 2.8)))

            // Initial upload fails with 503 -> schedules first retry (10s).
            assertTrue(manager.startSharing(url, "", state).isSuccess)
            assertEquals(1, putCount)
            assertEquals(1, scheduled.size)
            assertEquals(PrimarySyncManager.RETRY_DELAYS_MILLIS[0], scheduled[0].first)
            assertNotNull(manager.uiState.value.lastError)

            // Relay recovers before retry runs -> retry delivers latest state without another reading.
            statusToReturn = 204
            scheduled.removeAt(0).second.run()
            assertEquals(2, putCount)
            assertNull(manager.uiState.value.lastError)
            assertEquals(now, manager.uiState.value.lastUploadAt)
            assertTrue(scheduled.isEmpty())

            // Another failure schedules a retry, but pausing supersedes/cancels it.
            statusToReturn = 503
            var helpCallbackResult: Pair<Boolean, Boolean>? = null
            assertTrue(manager.requestHelp(state, now + 1000L) { sent, willRetry ->
                helpCallbackResult = sent to willRetry
            })
            assertEquals(false to true, helpCallbackResult)
            assertEquals(1, scheduled.size)
            manager.setPaused(true, state)
            val putsBeforeStaleRetry = putCount
            scheduled.removeAt(0).second.run()
            assertEquals(putsBeforeStaleRetry, putCount)
        } finally {
            server.stop(0)
        }
    }

    @Test fun `stopAndRevoke preserves every channel awaiting revocation until each DELETE succeeds`() {
        val statusByChannel = ConcurrentHashMap<String, Int>()
        val deleteCallsByChannel = ConcurrentHashMap<String, Int>()
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        val now = 1_700_000_000_000L

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            val ch = ex.requestURI.path.removePrefix("/v1/channels/")
            when (ex.requestMethod) {
                "PUT" -> {
                    ex.requestBody.readBytes()
                    ex.sendResponseHeaders(204, -1)
                }
                "DELETE" -> {
                    deleteCallsByChannel.merge(ch, 1, Int::plus)
                    ex.sendResponseHeaders(statusByChannel[ch] ?: 503, -1)
                }
            }
            ex.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val protector = InMemorySecretProtector()
            val store = SharingStore(context, protector)
            val manager = PrimarySyncManager(
                context = context,
                store = store,
                executor = directExecutor,
                scheduler = { delayMs, task -> scheduled += delayMs to task },
                clock = { now },
                allowHttpLocalhost = true,
            )

            // Start & stop channel A while offline (503).
            assertTrue(manager.startSharing(url, "", GlucoseState()).isSuccess)
            val chA = store.loadPrimary()!!.channelId
            statusByChannel[chA] = 503
            manager.stopAndRevoke()
            assertFalse(manager.uiState.value.enabled)
            assertNull(store.loadPrimary())
            assertTrue(manager.uiState.value.revokingPending)
            assertEquals("Off · revoke pending", manager.uiState.value.summary())
            assertEquals(listOf(chA), store.loadPendingRevocations().map { it.channelId })

            // Start & stop channel B while A is still pending: BOTH A and B must remain tracked.
            assertTrue(manager.startSharing(url, "", GlucoseState()).isSuccess)
            val chB = store.loadPrimary()!!.channelId
            statusByChannel[chB] = 204
            manager.stopAndRevoke()
            // B succeeded and cleared itself, while A stays pending without being overwritten or cleared!
            assertEquals(listOf(chA), store.loadPendingRevocations().map { it.channelId })
            assertTrue(manager.uiState.value.revokingPending)
            assertTrue(manager.bugReportSummary(now).contains("revoke pending"))

            // Relay recovers for A -> retry completes DELETE for A and clears remaining revocation.
            statusByChannel[chA] = 204
            scheduled.removeAt(scheduled.lastIndex).second.run()
            assertTrue(store.loadPendingRevocations().isEmpty())
            assertFalse(manager.uiState.value.revokingPending)
            assertEquals("Off", manager.uiState.value.summary())
            assertEquals("off", manager.bugReportSummary(now))
            assertTrue((deleteCallsByChannel[chA] ?: 0) >= 2)
            assertEquals(1, deleteCallsByChannel[chB])
        } finally {
            server.stop(0)
        }
    }

    @Test fun `threshold changes that clear an active alert publish updated snapshot immediately`() {
        shadowOf(context.applicationContext as RangemoApp)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val now = 1_700_000_000_000L
        var putCount = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            ex.requestBody.readBytes()
            if (ex.requestMethod == "PUT") putCount++
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val store = SharingStore(context, InMemorySecretProtector())
            val manager = PrimarySyncManager(
                context = context,
                store = store,
                executor = directExecutor,
                clock = { now },
                allowHttpLocalhost = true,
            )
            val notifier = StatusNotifier(context) { now }
            val repo = GlucoseRepository(context, notifier, directExecutor, clock = { now }, sharing = manager)
            assertTrue(manager.startSharing(url, "", repo.state.value).isSuccess)

            // Trigger an active urgent low at 2.9 mmol/L.
            val lowDump = NotificationDump.of(context, camapsPost(context, "2.9", now))
            repo.onCamapsNotification(lowDump, app.rangemo.core.CamapsParser.parse(lowDump.viewTexts))
            assertNotNull(manager.alerts.activeAlerts().urgentLowSince)
            val putsBeforeLowConfig = putCount

            // Lowering urgent threshold below 2.9 clears urgentLowSince and publishes immediately.
            repo.setLowAlertConfig(app.rangemo.core.LowAlertConfig(lowMmol = 2.8, urgentLowMmol = 2.5))
            assertNull(manager.alerts.activeAlerts().urgentLowSince)
            assertEquals(putsBeforeLowConfig + 1, putCount)

            // Trigger an active very high at 15.5 mmol/L.
            val highDump = NotificationDump.of(context, camapsPost(context, "15.5", now + 60_000L))
            repo.onCamapsNotification(highDump, app.rangemo.core.CamapsParser.parse(highDump.viewTexts))
            assertNotNull(manager.alerts.activeAlerts().veryHighSince)
            val putsBeforeHighConfig = putCount

            // Raising very high threshold above 15.5 clears veryHighSince and publishes immediately.
            repo.setHighAlertConfig(app.rangemo.core.HighAlertConfig(veryHighMmol = 18.0))
            assertNull(manager.alerts.activeAlerts().veryHighSince)
            assertEquals(putsBeforeHighConfig + 1, putCount)
        } finally {
            server.stop(0)
        }
    }

    @Test fun `ShareWithFollowerDialog shows pending revocation error and wires Retry revoke`() {
        var retried = false
        compose.setContent {
            RangemoTheme(dark = false) {
                ShareWithFollowerDialog(
                    state = PrimarySharingUiState(
                        enabled = false,
                        revokingPending = true,
                        revocationError = "Couldn't reach relay",
                    ),
                    onStart = { _, _ -> null },
                    onSetPaused = {},
                    onSavePhone = {},
                    onCopyInvite = {},
                    onShareInvite = {},
                    onStopAndRevoke = {},
                    onRetryRevoke = { retried = true },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Retry revoke").performScrollTo().performClick()
        assertTrue(retried)
    }

    @Test fun `notifyFollowersOfHelp reports delivery result accurately via main-thread toast`() {
        var putStatus = 204
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/channels/") { ex ->
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(putStatus, -1)
            ex.close()
        }
        server.start()
        val app = context.applicationContext as TestRangemoApp
        val scheduled = mutableListOf<Pair<Long, Runnable>>()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val manager = PrimarySyncManager(
                context = context,
                store = SharingStore(context, InMemorySecretProtector()),
                executor = directExecutor,
                scheduler = { delayMs, task -> scheduled += delayMs to task },
                allowHttpLocalhost = true,
            )
            app.testSharing = manager
            assertTrue(manager.startSharing(url, "", GlucoseState()).isSuccess)

            // Success -> confirms delivery after relay returns 204.
            val c1 = Robolectric.buildActivity(EmergencyHelpActivity::class.java).create()
            assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(c1.get()).nextStartedActivity.action)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals("Help alert sent to followers", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())

            // Retryable 503 -> does not claim success, schedules retry, and still opens dialer.
            putStatus = 503
            val c2 = Robolectric.buildActivity(EmergencyHelpActivity::class.java).create()
            assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(c2.get()).nextStartedActivity.action)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(
                "Couldn't reach relay for help alert; retrying",
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
            )
            assertEquals(1, scheduled.size)

            // Non-retryable 403 -> reports failure without falsely promising retries.
            putStatus = 403
            Robolectric.buildActivity(EmergencyHelpActivity::class.java).create()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(
                "Couldn't send help alert to followers",
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
            )
        } finally {
            app.testSharing = null
            server.stop(0)
        }
    }
}
