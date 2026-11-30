package app.rangemo

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.rangemo.core.CamapsParser
import app.rangemo.core.Treatment
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackInRangeNotificationTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var now = 0L

    @Before fun setUp() {
        File(app.filesDir, "readings.csv").delete()
        BackInRangeMark.clear(app)
        app.allowNotifications()
        now = System.currentTimeMillis()
    }

    private val repo by lazy { GlucoseRepository(app, StatusNotifier(app, clock = { now }), writer = { it.run() }, clock = { now }) }

    private fun post(value: String, after: Long = 5 * MINUTE) {
        now += after
        val dump = NotificationDump.of(app, camapsPost(app, value, now))
        repo.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
    }

    private fun inRange() = app.posted(StatusNotifier.ID_IN_RANGE)

    @Test fun `after a low alarm, back above Low and not falling says so once`() {
        post("3.6", 0)
        post("3.6")
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        post("3.8")
        assertNull(inRange())
        post("4.1")
        val n = inRange()!!
        assertEquals("Back in range: 4.1 mmol/L", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(StatusNotifier.CHANNEL_IN_RANGE, n.channelId)
        val manager = app.getSystemService(NotificationManager::class.java)
        assertEquals(
            "android.resource://${app.packageName}/raw/in_range",
            manager.getNotificationChannel(StatusNotifier.CHANNEL_IN_RANGE).sound.toString(),
        )
        assertNull(manager.getNotificationChannel("in_range"))
        manager.cancel(StatusNotifier.ID_IN_RANGE)
        post("4.4")
        assertNull(inRange())
    }

    @Test fun `no low alarm or Treated, no back in range`() {
        post("4.4", 0)
        post("4.6")
        post("4.8")
        assertNull(inRange())
    }

    @Test fun `Treated while low leads to back in range`() {
        post("3.7", 0)
        post("3.7")
        app.getSystemService(NotificationManager::class.java).cancelAll()
        BackInRangeMark.clear(app)
        repo.recordTreatment(now)
        post("4.0")
        post("4.3")
        assertNotNull(inRange())
    }

    @Test fun `back above Low but falling waits`() {
        BackInRangeMark.mark(app, now)
        post("5.0", 0)
        post("4.6")
        post("4.2")
        assertNull(inRange())
    }

    @Test fun `going low again takes the back in range notification away`() {
        BackInRangeMark.mark(app, now)
        post("3.6", 0)
        post("3.6")
        post("4.0")
        post("4.3")
        assertNotNull(inRange())
        post("3.4", 30 * MINUTE)
        post("3.4")
        assertNull(inRange())
    }

    @Test fun `a low the treatment recheck sounds is announced when it recovers`() {
        post("3.6", 0)
        post("3.6")
        repo.recordTreatment(now)
        val treatedAt = now
        post("4.2")
        assertNotNull(inRange())
        app.getSystemService(NotificationManager::class.java).cancel(StatusNotifier.ID_IN_RANGE)
        // Back down while Low is snoozed after Treated: no alarm yet.
        post("3.7")
        // The recheck sounds Low; the recovery after it is announced.
        now = treatedAt + Treatment.RECHECK_MILLIS
        repo.onTreatmentRecheck(now)
        assertNotNull(app.posted(StatusNotifier.ID_LOW))
        post("4.3")
        assertNotNull(inRange())
    }

    @Test fun `a predicted urgent low at the Low threshold isn't announced as a recovery`() {
        post("4.4", 0)
        post("4.2")
        post("3.9")
        assertNotNull(app.posted(StatusNotifier.ID_URGENT))
        assertNull(inRange())
    }

    @Test fun `a low over an hour before isn't announced`() {
        post("3.6", 0)
        post("3.6")
        post("4.4", 2 * 60 * MINUTE)
        post("4.4")
        assertNull(inRange())
        assertNull(BackInRangeMark.lastLowAt(app))
    }
}
