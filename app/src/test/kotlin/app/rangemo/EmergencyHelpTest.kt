package app.rangemo

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.Reading
import app.rangemo.core.Trend
import app.rangemo.core.TrendArrow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class EmergencyHelpTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        app.allowNotifications()
        UrgentLowAck.clear(app)
        LowAck.clear(app)
        VeryHighAck.clear(app)
        HighAck.clear(app)
    }

    @Test fun `EmergencyDialer opens Pixel and AOSP emergency dialer first`() {
        val started = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                started += intent
            }
        }
        assertTrue(EmergencyDialer.open(context))
        assertEquals(1, started.size)
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, started[0].action)
        assertTrue(started[0].flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun `EmergencyDialer falls back to ACTION_DIAL when emergency dialer is missing`() {
        val started = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                if (intent.action == EmergencyDialer.ACTION_EMERGENCY_DIALER) {
                    throw ActivityNotFoundException("no emergency dialer")
                }
                started += intent
            }
        }
        assertTrue(EmergencyDialer.open(context))
        assertEquals(listOf(Intent.ACTION_DIAL), started.map { it.action })
        assertTrue(started[0].flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun `EmergencyDialer falls back to ACTION_DIAL when emergency dialer is not accessible`() {
        val started = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                if (intent.action == EmergencyDialer.ACTION_EMERGENCY_DIALER) {
                    throw SecurityException("not exported")
                }
                started += intent
            }
        }
        assertTrue(EmergencyDialer.open(context))
        assertEquals(listOf(Intent.ACTION_DIAL), started.map { it.action })
    }

    @Test fun `EmergencyDialer shows a toast and returns false when no phone app is installed`() {
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException("no dialer")
            }
        }
        assertFalse(EmergencyDialer.open(context))
        assertEquals("No phone app available.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `Help from Urgent low acknowledges Urgent low, cancels it, and opens the emergency dialer even before disclaimer`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))

        val intent = Intent(app, EmergencyHelpActivity::class.java)
            .putExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_URGENT)
        val activity = Robolectric.buildActivity(EmergencyHelpActivity::class.java, intent).create().get()

        assertNull(app.posted(StatusNotifier.ID_URGENT))
        assertNotNull(UrgentLowAck.get(app))
        assertNotNull(LowAck.lastEaseOff(app))
        assertNull(LowAck.get(app))
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(activity).nextStartedActivity.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `Help from Low acknowledges Low without blocking Urgent low`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showLow(Reading(now, 3.5), null, GlucoseUnit.MMOL)
        assertNotNull(app.posted(StatusNotifier.ID_LOW))

        val intent = Intent(app, EmergencyHelpActivity::class.java)
            .putExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_LOW)
        val activity = Robolectric.buildActivity(EmergencyHelpActivity::class.java, intent).create().get()

        assertNull(app.posted(StatusNotifier.ID_LOW))
        assertNotNull(LowAck.get(app))
        assertNotNull(LowAck.lastEaseOff(app))
        assertNull(UrgentLowAck.get(app))
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(activity).nextStartedActivity.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `Help from Very high acknowledges both Very high and Stuck high and cancels both`() {
        val now = System.currentTimeMillis()
        val notifier = StatusNotifier(app)
        notifier.showHigh(Reading(now, 12.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 10.0, 60L)
        notifier.showVeryHigh(Reading(now, 16.0), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)

        val intent = Intent(app, EmergencyHelpActivity::class.java)
            .putExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_VERY_HIGH)
        val activity = Robolectric.buildActivity(EmergencyHelpActivity::class.java, intent).create().get()

        assertNull(app.posted(StatusNotifier.ID_VERY_HIGH))
        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
        assertNotNull(HighAck.lastBoost(app))
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(activity).nextStartedActivity.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `Help from Stuck high acknowledges Stuck high without blocking Very high`() {
        val now = System.currentTimeMillis()
        StatusNotifier(app).showHigh(Reading(now, 12.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 10.0, 60L)

        val intent = Intent(app, EmergencyHelpActivity::class.java)
            .putExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_HIGH)
        val activity = Robolectric.buildActivity(EmergencyHelpActivity::class.java, intent).create().get()

        assertNull(app.posted(StatusNotifier.ID_HIGH))
        assertNotNull(HighAck.get(app))
        assertNotNull(HighAck.lastBoost(app))
        assertNull(VeryHighAck.get(app))
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(activity).nextStartedActivity.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `EmergencyHelpActivity without a notification id still opens the emergency dialer`() {
        val activity = Robolectric.buildActivity(
            EmergencyHelpActivity::class.java,
            Intent(app, EmergencyHelpActivity::class.java),
        ).create().get()

        assertNull(UrgentLowAck.get(app))
        assertNull(LowAck.get(app))
        assertNull(VeryHighAck.get(app))
        assertNull(HighAck.get(app))
        assertEquals(EmergencyDialer.ACTION_EMERGENCY_DIALER, shadowOf(activity).nextStartedActivity.action)
        assertTrue(activity.isFinishing)
    }

    @Test fun `alarm notifications include unauthenticated Help or Treat actions over the lock screen`() {
        val now = System.currentTimeMillis()
        val notifier = StatusNotifier(app)
        notifier.showUrgentLow(Reading(now, 2.8), GlucoseUnit.MMOL)
        notifier.showLow(Reading(now, 3.5), null, GlucoseUnit.MMOL)
        notifier.showVeryHigh(Reading(now, 16.0), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL)
        notifier.showHigh(Reading(now, 12.5), Trend(0.0, TrendArrow.FLAT), GlucoseUnit.MMOL, 11.1, 125L, helpOnly = true)

        for (id in listOf(StatusNotifier.ID_URGENT, StatusNotifier.ID_HIGH)) {
            val helps = app.posted(id)!!.actions.filter { it.title == "Help" }
            assertEquals(if (id == StatusNotifier.ID_HIGH) 3 else 1, helps.size)
            for (help in helps) {
                assertFalse("Help on $id should work over the lock screen", help.isAuthenticationRequired)
                val intent = shadowOf(help.actionIntent).savedIntent
                assertEquals(EmergencyHelpActivity::class.java.name, intent.component!!.className)
                assertEquals(id, intent.getIntExtra(EmergencyHelpActivity.EXTRA_CANCEL_NOTIFICATION, 0))
            }
        }
        for (id in listOf(StatusNotifier.ID_URGENT, StatusNotifier.ID_LOW, StatusNotifier.ID_VERY_HIGH)) {
            val treat = app.posted(id)!!.actions.single { it.title == "Treat" }
            assertFalse("Treat on $id should open over the lock screen", treat.isAuthenticationRequired)
            val intent = shadowOf(treat.actionIntent).savedIntent
            assertEquals(TreatActivity::class.java.name, intent.component!!.className)
            assertEquals(id, intent.getIntExtra(TreatActivity.EXTRA_CANCEL_NOTIFICATION, 0))
        }
    }
}
