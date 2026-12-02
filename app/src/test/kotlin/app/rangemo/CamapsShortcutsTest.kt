package app.rangemo

import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.ActiveCamapsMode
import app.rangemo.core.CamapsGoal
import app.rangemo.core.CamapsMode
import app.rangemo.core.CamapsParser
import app.rangemo.core.CamapsTask
import app.rangemo.core.EventSource
import app.rangemo.core.EventType
import app.rangemo.core.ModeObservation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class CamapsShortcutsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val service = Robolectric.setupService(CamapsShortcutsService::class.java)

    @After fun clear() {
        CamapsShortcuts.clear()
        CamapsShortcuts.resetBolusTracker()
    }

    private fun node(
        text: String? = null,
        hint: String? = null,
        clickable: Boolean = false,
        editable: Boolean = false,
        vararg children: AccessibilityNodeInfo,
    ): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
        this.text = text
        hintText = hint
        isClickable = clickable
        isEditable = editable
        isVisibleToUser = true
        packageName = CAMAPS
        children.forEach { shadowOf(this).addChild(it) }
    }

    private fun event(pkg: String = CAMAPS, type: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) =
        AccessibilityEvent(type).apply { packageName = pkg }

    private fun showing(root: AccessibilityNodeInfo?) = shadowOf(service).setRootInActiveWindow(root)

    private fun turnOn() = Settings.Secure.putString(
        app.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        "com.example/.Other:" + ComponentName(app, CamapsShortcutsService::class.java).flattenToString(),
    )

    @Test fun `is on only when the user turned it on`() {
        assertFalse(CamapsShortcuts.enabled(app))
        turnOn()
        assertTrue(CamapsShortcuts.enabled(app))
    }

    @Test fun `taps to the meal screen, types the grams and presses nothing else`() {
        val meal = node(text = "Meal", clickable = true)
        showing(node(null, null, false, false, node(text = "Boost", clickable = true), meal))
        CamapsShortcuts.start(CamapsGoal.Meal(45))
        service.onAccessibilityEvent(event())
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(meal).performedActions)

        val carbs = node(hint = "Carbs (g)", editable = true)
        val confirm = node(text = "Confirm", clickable = true)
        val deliver = node(text = "Deliver", clickable = true)
        showing(node(null, null, false, false, carbs, confirm, deliver))
        service.onAccessibilityEvent(event())

        val typed = shadowOf(carbs).performedActionsWithArgs.last()
        assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, typed.first)
        assertEquals("45", typed.second.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE))
        // Prefill only: Confirm stays with the user.
        assertNull(CamapsShortcuts.pending)
        val shown = node(hint = "Carbs (g)", editable = true).apply { text = "45" }
        showing(node(null, null, false, false, shown, confirm, deliver))
        service.onAccessibilityEvent(event(type = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertTrue(shadowOf(confirm).performedActions.isEmpty())
        assertTrue(shadowOf(deliver).performedActions.isEmpty())
        assertEquals("45 g entered. Check it, then confirm in CamAPS FX.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `once the grams are typed, the same meal can't be sent again for a minute`() {
        val carbs = node(hint = "Carbs", editable = true)
        showing(node(null, null, false, false, carbs, node(text = "Confirm", clickable = true)))
        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.Meal(20)))
        service.onAccessibilityEvent(event())
        assertNull(CamapsShortcuts.pending)
        assertFalse(CamapsShortcuts.begin(app, CamapsGoal.Meal(20)))
    }

    @Test fun `when typing fails, the meal can be tried again`() {
        val carbs = node(hint = "Carbs", editable = true)
        shadowOf(carbs).setOnPerformActionListener { _, _ -> false }
        showing(node(null, null, false, false, carbs))
        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.Meal(20)))
        service.onAccessibilityEvent(event())
        repeat(CamapsTask.MAX_ACTION_RETRIES) {
            ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        assertNull(CamapsShortcuts.pending)
        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.Meal(20)))
    }

    @Test fun `Boost taps CamAPS FX's Boost and leaves its dialog to the user`() {
        val boost = node(text = "Boost", clickable = true)
        showing(node(null, null, false, false, boost, node(text = "Ease-off", clickable = true)))
        CamapsShortcuts.start(CamapsGoal.BOOST)
        service.onAccessibilityEvent(event())
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(boost).performedActions)
        assertNull(CamapsShortcuts.pending)
        assertEquals("Set Boost in CamAPS FX, then confirm.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `says so when Ease-off can't be found`() {
        showing(node(null, null, false, false, node(hint = "Value", editable = true)))
        CamapsShortcuts.start(CamapsGoal.EASE_OFF)
        service.onAccessibilityEvent(event())
        assertEquals("Couldn't find Ease-off in CamAPS FX.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `Other taps through to the carbs box and leaves the typing to the user`() {
        val carbs = node(hint = "Carbs", editable = true)
        showing(node(null, null, false, false, carbs))
        CamapsShortcuts.start(CamapsGoal.MealEntry)
        service.onAccessibilityEvent(event())
        assertTrue(shadowOf(carbs).performedActions.isEmpty())
        assertNull(CamapsShortcuts.pending)
        assertEquals("Enter the grams in CamAPS FX, then confirm.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `says so when the meal entry can't be found for Other`() {
        showing(node(null, null, false, false, node(hint = "Insulin", editable = true)))
        CamapsShortcuts.start(CamapsGoal.MealEntry)
        service.onAccessibilityEvent(event())
        assertEquals("Couldn't find CamAPS FX's meal entry.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `ignores other apps and does nothing without a meal`() {
        val meal = node(text = "Meal", clickable = true)
        showing(node(null, null, false, false, meal))
        service.onAccessibilityEvent(event())
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        service.onAccessibilityEvent(event(pkg = "com.example.other"))
        assertTrue(shadowOf(meal).performedActions.isEmpty())
    }

    @Test fun `says so when it gives up`() {
        showing(node(null, null, false, false, node(hint = "Insulin", editable = true)))
        CamapsShortcuts.start(CamapsGoal.Meal(40))
        service.onAccessibilityEvent(event())
        assertNull(CamapsShortcuts.pending)
        assertEquals("Couldn't find CamAPS FX's meal entry. 40 g is copied to paste.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `gives up on time when the screen stops changing`() {
        showing(node(null, null, false, false, node(text = "Graph")))
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        service.onAccessibilityEvent(event(type = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertTrue(CamapsShortcuts.pending != null)
        ShadowLooper.idleMainLooper(CamapsTask.TIMEOUT_MILLIS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNull(CamapsShortcuts.pending)
    }

    @Test fun `never reads or taps another app in front`() {
        val other = node(text = "Meal", clickable = true).apply { packageName = "com.example.chat" }
        showing(other)
        CamapsShortcuts.start(CamapsGoal.Meal(20), now = 0)
        val task = CamapsShortcuts.pending!!
        service.step(task, newScreen = true, now = 1)
        assertTrue(shadowOf(other).performedActions.isEmpty())
        assertSame(task, CamapsShortcuts.pending)
        service.step(task, newScreen = true, now = CamapsTask.TIMEOUT_MILLIS + 1)
        assertNull(CamapsShortcuts.pending)
        assertTrue(shadowOf(other).performedActions.isEmpty())
    }

    @Test fun `gives up when the screen can't be read`() {
        showing(null)
        CamapsShortcuts.start(CamapsGoal.Meal(20), now = 0)
        val fill = CamapsShortcuts.pending!!
        service.step(fill, newScreen = true, now = 1)
        assertSame(fill, CamapsShortcuts.pending)
        service.step(fill, newScreen = true, now = CamapsTask.TIMEOUT_MILLIS + 1)
        assertNull(CamapsShortcuts.pending)
    }

    @Test fun `says so when a tap or the typing fails`() {
        val meal = node(text = "Meal", clickable = true)
        shadowOf(meal).setOnPerformActionListener { _, _ -> false }
        showing(node(null, null, false, false, meal))
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        service.onAccessibilityEvent(event())
        assertTrue(CamapsShortcuts.pending != null)
        repeat(CamapsTask.MAX_ACTION_RETRIES) {
            ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        assertNull(CamapsShortcuts.pending)

        val carbs = node(hint = "Carbs", editable = true)
        shadowOf(carbs).setOnPerformActionListener { _, _ -> false }
        showing(node(null, null, false, false, carbs))
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        service.onAccessibilityEvent(event())
        assertTrue(CamapsShortcuts.pending != null)
        repeat(CamapsTask.MAX_ACTION_RETRIES) {
            ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        assertNull(CamapsShortcuts.pending)
        assertEquals("Couldn't find CamAPS FX's meal entry. 20 g is copied to paste.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `retries a transient failed tap while CamAPS FX is settling and completes the meal`() {
        var tapAttempts = 0
        val bolusTab = node(clickable = true).apply { contentDescription = "Bolus calculator" }
        shadowOf(bolusTab).setOnPerformActionListener { _, _ -> ++tapAttempts >= 2 }
        showing(node(null, null, false, false, bolusTab))
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        service.onAccessibilityEvent(event())
        assertEquals(1, tapAttempts)
        assertTrue(CamapsShortcuts.pending != null)

        // Immediate content-changed events during layout don't burn retries early.
        service.onAccessibilityEvent(event(type = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertEquals(1, tapAttempts)

        ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(2, tapAttempts)
        assertTrue(CamapsShortcuts.pending != null)

        var fillAttempts = 0
        val carbs = node(hint = "Carbs (g)", editable = true)
        shadowOf(carbs).setOnPerformActionListener { action, _ ->
            action != AccessibilityNodeInfo.ACTION_SET_TEXT || ++fillAttempts >= 2
        }
        showing(node(null, null, false, false, carbs))
        service.onAccessibilityEvent(event())
        assertEquals(1, fillAttempts)
        assertTrue(CamapsShortcuts.pending != null)

        ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(2, fillAttempts)
        assertNull(CamapsShortcuts.pending)
        assertEquals("20 g entered. Check it, then confirm in CamAPS FX.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `retries a transient failed Boost tap and finishes`() {
        var attempts = 0
        val boost = node(text = "Boost", clickable = true)
        shadowOf(boost).setOnPerformActionListener { _, _ -> ++attempts >= 2 }
        showing(node(null, null, false, false, boost, node(text = "Ease-off", clickable = true)))
        CamapsShortcuts.start(CamapsGoal.BOOST)
        service.onAccessibilityEvent(event())
        assertEquals(1, attempts)
        assertTrue(CamapsShortcuts.pending != null)

        ShadowLooper.idleMainLooper(CamapsTask.RETRY_DELAY_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(2, attempts)
        assertNull(CamapsShortcuts.pending)
        assertEquals("Set Boost in CamAPS FX, then confirm.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `a newer meal replaces an older one`() {
        CamapsShortcuts.start(CamapsGoal.Meal(20))
        val old = CamapsShortcuts.pending!!
        CamapsShortcuts.start(CamapsGoal.Meal(40))
        CamapsShortcuts.clear(old)
        assertEquals(40, (CamapsShortcuts.pending!!.goal as CamapsGoal.Meal).grams)
        service.step(old, newScreen = true)
        assertEquals(40, (CamapsShortcuts.pending!!.goal as CamapsGoal.Meal).grams)
    }

    @Test fun `skips views off screen`() {
        val offscreen = node(text = "Meal", clickable = true).apply { isVisibleToUser = false }
        val root = node(null, null, false, false, offscreen, node(text = "x"))
        assertEquals("x", CamapsShortcuts.read(root).children.single().text)
        assertEquals("x", CamapsShortcuts.find(root, listOf(0), CamapsShortcuts.read(root))!!.text)
    }

    @Test fun `finds views by the path it read`() {
        val leaf = node(text = "x")
        val root = node(null, null, false, false, node(null, null, false, false, leaf))
        val screen = CamapsShortcuts.read(root)
        assertEquals("x", CamapsShortcuts.find(root, listOf(0, 0), screen)!!.text)
        assertNull(CamapsShortcuts.find(root, listOf(1), screen))
        assertEquals("x", CamapsShortcuts.read(root).children[0].children[0].text)
    }

    @Test fun `never acts on a view that changed after it was read`() {
        val leaf = node(text = "Meal", clickable = true)
        val root = node(null, null, false, false, leaf)
        val screen = CamapsShortcuts.read(root)
        leaf.text = "Deliver"
        assertNull(CamapsShortcuts.find(root, listOf(0), screen))
    }

    @Test fun `an empty field's hint isn't read as what's typed`() {
        val empty = node(text = "Value", hint = "Value", editable = true).apply { isShowingHintText = true }
        assertNull(CamapsShortcuts.read(empty).text)
        assertEquals("Value", CamapsShortcuts.read(empty).hint)
    }

    @Test fun `logs its lifecycle`() {
        service.onServiceConnected()
        service.onInterrupt()
        assertFalse(service.onUnbind(null))
    }

    @Test fun `passively observes active Boost and clears it when CamAPS FX returns to inactive home screen`() {
        val cancel = node(clickable = true).apply { contentDescription = "Cancel" }
        val activeHome = node(
            null, null, false, false,
            node(text = "Boost"),
            node(text = "01:23:45"),
            cancel,
            node(text = "Auto mode"),
            node(text = "On"),
        )
        showing(activeHome)
        // No pending task: still observes and caches active Boost.
        service.onAccessibilityEvent(event())
        val active = app.repository.state.value.activeMode
        assertEquals(CamapsMode.BOOST, active?.mode)
        assertTrue(shadowOf(cancel).performedActions.isEmpty())

        // Persisted across repository restarts.
        val reloaded = GlucoseRepository(app, StatusNotifier(app), writer = { it.run() })
        assertEquals(CamapsMode.BOOST, reloaded.state.value.activeMode?.mode)

        // Returning to inactive home screen clears it.
        val inactiveHome = node(
            null, null, false, false,
            node(text = "Boost", clickable = true),
            node(text = "Ease-off", clickable = true),
            node(text = "Auto mode"),
            node(text = "On"),
        )
        showing(inactiveHome)
        service.onAccessibilityEvent(event())
        assertNull(app.repository.state.value.activeMode)
    }

    @Test fun `Boost and Ease-off stop cleanly when Boost is already active without tapping Cancel`() {
        val cancel = node(clickable = true).apply { contentDescription = "Cancel" }
        val activeHome = node(
            null, null, false, false,
            node(text = "Boost"),
            node(text = "01:23:45"),
            cancel,
            node(text = "Auto mode"),
            node(text = "On"),
        )
        showing(activeHome)

        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.BOOST))
        service.onAccessibilityEvent(event())
        assertNull(CamapsShortcuts.pending)
        assertTrue(shadowOf(cancel).performedActions.isEmpty())
        assertEquals("Boost is already on.", ShadowToast.getTextOfLatestToast())
        // Nothing was tapped, so repeat guard is cleared to allow retry after cancelling.
        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.BOOST))
        CamapsShortcuts.clear()

        assertTrue(CamapsShortcuts.begin(app, CamapsGoal.EASE_OFF))
        service.onAccessibilityEvent(event())
        assertNull(CamapsShortcuts.pending)
        assertTrue(shadowOf(cancel).performedActions.isEmpty())
        assertEquals("Boost is active — cancel it in CamAPS FX first.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `repository deduplicates 1-second timer jitter and prunes expired active mode`() {
        var now = 1_700_000_000_000L
        val repo = GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now })
        val firstEndsAt = now + 60 * MINUTE
        repo.onCamapsModeObserved(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, firstEndsAt)),
            now,
        )
        assertEquals(firstEndsAt, repo.state.value.activeMode?.endsAtMillis)

        // Sub-minute tick jitter is ignored.
        repo.onCamapsModeObserved(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, firstEndsAt - 2_000L)),
            now + 2_000L,
        )
        assertEquals(firstEndsAt, repo.state.value.activeMode?.endsAtMillis)

        // Shift >= 60s updates endsAt.
        val shiftedEndsAt = firstEndsAt + 5 * MINUTE
        repo.onCamapsModeObserved(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.EASE_OFF, shiftedEndsAt)),
            now + 10_000L,
        )
        assertEquals(shiftedEndsAt, repo.state.value.activeMode?.endsAtMillis)

        // Advancing past endsAt prunes it.
        now = shiftedEndsAt
        repo.pruneActiveMode(now, redrawStatus = true)
        assertNull(repo.state.value.activeMode)

        // Expired persisted mode is also pruned on reload.
        repo.onCamapsModeObserved(
            ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + MINUTE)),
            now,
        )
        val expiredReload = GlucoseRepository(app, StatusNotifier(app, clock = { now + 2 * MINUTE }), writer = { it.run() }, clock = { now + 2 * MINUTE })
        assertNull(expiredReload.state.value.activeMode)
    }

    @Test fun `ActiveModeExpiry schedules and cancels independently of widget placement and clears status on expiry`() {
        app.allowNotifications()
        val alarms = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        val now = System.currentTimeMillis()
        val endsAt = now + 30 * MINUTE
        val mode = ActiveCamapsMode(CamapsMode.BOOST, endsAt)

        // Schedules inexact non-idle RTC alarm when exact alarms are off.
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        ActiveModeExpiry.schedule(app, mode, now)
        val inexact = alarms.scheduledAlarms.single {
            shadowOf(it.operation).savedIntent.component?.className == ActiveModeExpiryReceiver::class.java.name
        }
        assertEquals(endsAt + ActiveModeExpiry.EXPIRY_BUFFER_MILLIS, inexact.triggerAtTime)
        assertFalse(inexact.isAllowWhileIdle)

        // Schedules exact non-idle RTC alarm when exact alarms are allowed.
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        try {
            ActiveModeExpiry.schedule(app, mode, now)
            val exact = alarms.scheduledAlarms.last {
                shadowOf(it.operation).savedIntent.component?.className == ActiveModeExpiryReceiver::class.java.name
            }
            assertEquals(org.robolectric.shadows.ShadowAlarmManager.WINDOW_EXACT, exact.windowLengthMs)
            assertFalse(exact.isAllowWhileIdle)
        } finally {
            org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false)
        }

        // Cancels when cleared or expired.
        ActiveModeExpiry.schedule(app, null, now)
        assertTrue(
            alarms.scheduledAlarms.none {
                shadowOf(it.operation).savedIntent.component?.className == ActiveModeExpiryReceiver::class.java.name
            },
        )

        // Receiver clears expired activeMode and redraws the status notification even with no widget placed.
        val dump = NotificationDump.of(app, camapsPost(app, "9.4", now))
        app.repository.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        app.repository.onCamapsModeObserved(ModeObservation.Active(ActiveCamapsMode(CamapsMode.BOOST, now + 30 * MINUTE)), now)
        assertTrue(app.posted(1)!!.extras.getString(android.app.Notification.EXTRA_TEXT)!!.contains("Boost until"))

        // Fire expiry handler after mode has expired -> clears activeMode and redraws status without Boost.
        app.repository.onActiveModeExpired(now + 31 * MINUTE)
        assertNull(app.repository.state.value.activeMode)
        assertFalse(app.posted(1)!!.extras.getString(android.app.Notification.EXTRA_TEXT)!!.contains("Boost until"))

        ActiveModeExpiryReceiver().onReceive(app, android.content.Intent(app, ActiveModeExpiryReceiver::class.java))
    }

    @Test fun `records final bolus and carb amounts when user taps Deliver in CamAPS FX`() {
        val calc = node(
            null, null, false, false,
            node(text = "CamAPS FX"),
            node(text = "Carbs"),
            node(text = "g CHO"),
            node(text = "45", clickable = true),
            node(text = "3.6"),
            node(text = "Total Units"),
            node(text = "Next", clickable = true),
        )
        showing(calc)
        service.onAccessibilityEvent(event(type = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertTrue(app.repository.state.value.events.none { it.type == EventType.BOLUS_DELIVERED })

        val confirm = node(
            null, null, false, false,
            node(text = "Bolus"),
            node(text = "Bolus: 3.6 U"),
            node(text = "Deliver", clickable = true),
        )
        showing(confirm)
        val click = event(type = AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
            text.add("Deliver")
        }
        service.onAccessibilityEvent(click)

        val delivered = app.repository.state.value.events.lastOrNull { it.type == EventType.BOLUS_DELIVERED }
        assertEquals(45.0, delivered?.carbsGrams)
        assertEquals(3.6, delivered?.bolusUnits)
        assertEquals(EventSource.CAMAPS, delivered?.source)
    }

    @Test fun `ReadInfo taps CamAPS FX v1_4 Help (i) button, closes info panel, and returns to Treat`() {
        val help = node(clickable = true).apply {
            contentDescription = "Help"
            viewIdResourceName = "$CAMAPS:id/2131296901"
        }
        val home = node(
            null, null, false, false,
            help,
            node(text = "7.9"),
            node(text = "mmol/L"),
            node(text = "Boost", clickable = true),
            node(text = "Ease-off", clickable = true),
            node(text = "Auto mode"),
            node(text = "On"),
        )
        showing(home)
        CamapsShortcuts.start(CamapsGoal.ReadInfo)
        service.onAccessibilityEvent(event())
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(help).performedActions)
        assertTrue(CamapsShortcuts.pending != null)

        // Stale "Delivered X U of insulin." popup appears first and is dismissed.
        val dismissDelivered = node(clickable = true).apply {
            contentDescription = "Acknowledge and dismiss"
            viewIdResourceName = "$CAMAPS:id/2131296587"
        }
        val staleDelivered = node(
            null, null, false, false,
            node(text = "Information"),
            dismissDelivered,
            node(text = "Delivered 1.9 U of insulin."),
        )
        showing(staleDelivered)
        service.onAccessibilityEvent(event())
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(dismissDelivered).performedActions)
        assertTrue(CamapsShortcuts.pending != null)
        assertNull(shadowOf(app).nextStartedActivity)

        // Pump Info dialog appears: snapshot is captured and its Acknowledge and dismiss button is tapped.
        val dismissInfo = node(clickable = true).apply {
            contentDescription = "Acknowledge and dismiss"
            viewIdResourceName = "$CAMAPS:id/2131296587"
        }
        val infoDialog = node(
            null, null, false, false,
            node(text = "Information"),
            dismissInfo,
            node(text = "Active insulin: 1.65 U"),
            node(text = "Insulin infusion rate: 1.95 U/h"),
            node(text = "Pump reservoir: 126 U"),
        )
        showing(infoDialog)
        service.onAccessibilityEvent(event())
        assertEquals(1.65, app.repository.state.value.pumpInfo?.activeInsulinUnits)
        assertEquals(126, app.repository.state.value.pumpInfo?.reservoirUnits)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(dismissInfo).performedActions)
        assertTrue(CamapsShortcuts.pending != null)
        assertNull(shadowOf(app).nextStartedActivity)

        // Once the info panel closes and Home is back, Rangemo returns to Treat without stacking.
        showing(home)
        service.onAccessibilityEvent(event())
        assertNull(CamapsShortcuts.pending)
        val returned = shadowOf(app).nextStartedActivity
        assertEquals(TreatActivity::class.java.name, returned?.component?.className)
        assertTrue((returned!!.flags and android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertTrue((returned.flags and android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
    }
}
