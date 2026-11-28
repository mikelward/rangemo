package app.steadmo.widget

import app.steadmo.CamapsShortcuts
import app.steadmo.CamapsShortcutsService
import app.steadmo.core.CamapsGoal
import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.steadmo.CAMAPS
import app.steadmo.Disclaimer
import app.steadmo.HighAck
import app.steadmo.LowAck
import app.steadmo.MainActivity
import app.steadmo.NotificationDump
import app.steadmo.StatusNotifier
import app.steadmo.UrgentLowAck
import app.steadmo.VeryHighAck
import app.steadmo.camapsPost
import app.steadmo.core.CamapsParser
import app.steadmo.repository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class WidgetActionActivityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun installCamaps() {
        val component = ComponentName(CAMAPS, "$CAMAPS.MainActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            component, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    private fun tap(path: String): WidgetActionActivity {
        val intent = Intent(app, WidgetActionActivity::class.java).setData(Uri.parse("steadmo://widget/$path"))
        return Robolectric.buildActivity(WidgetActionActivity::class.java, intent).create().get()
    }

    @Test fun `a meal button copies the grams and opens CamAPS FX`() {
        Disclaimer.accept(app)
        val activity = tap("meal/45")
        assertEquals("45", app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
        assertEquals(CAMAPS, shadowOf(activity).nextStartedActivity.component!!.packageName)
        assertTrue(activity.isFinishing)
    }

    @Test fun `Boost, Ease-off and Other open CamAPS FX`() {
        Disclaimer.accept(app)
        listOf("camaps/boost", "camaps/ease-off", "camaps/meal", "meal/x").forEach {
            val activity = tap(it)
            assertEquals(it, CAMAPS, shadowOf(activity).nextStartedActivity.component!!.packageName)
        }
    }

    @Test fun `with shortcuts on, Boost and Ease-off ask CamAPS FX for their dialogs`() {
        Disclaimer.accept(app)
        android.provider.Settings.Secure.putString(
            app.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            android.content.ComponentName(app, CamapsShortcutsService::class.java).flattenToString(),
        )
        tap("camaps/boost")
        assertEquals(CamapsGoal.BOOST, CamapsShortcuts.pending!!.goal)
        tap("camaps/ease-off")
        assertEquals(CamapsGoal.EASE_OFF, CamapsShortcuts.pending!!.goal)
        tap("camaps/meal")
        assertEquals(CamapsGoal.MealEntry, CamapsShortcuts.pending!!.goal)
        tap("meal/x")
        assertEquals(CamapsGoal.MealEntry, CamapsShortcuts.pending!!.goal)
        CamapsShortcuts.clear()
    }

    @Test fun `before the disclaimer, every button opens Steadmo`() {
        val activity = tap("meal/45")
        assertEquals(MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
    }

    @Test fun `an unknown button opens Steadmo`() {
        Disclaimer.accept(app)
        val activity = tap("nonsense")
        assertEquals(MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
    }

    @Test fun `Boost from Very high or Stuck high notification acknowledges the alert`() {
        Disclaimer.accept(app)
        val veryHighIntent = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/boost"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_VERY_HIGH)
        Robolectric.buildActivity(WidgetActionActivity::class.java, veryHighIntent).create()
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))

        VeryHighAck.clear(app)
        HighAck.clear(app)
        val highIntent = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/boost"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_HIGH)
        Robolectric.buildActivity(WidgetActionActivity::class.java, highIntent).create()
        assertNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
    }

    @Test fun `Bolus from Very high or Stuck high notification acknowledges the alert and opens CamAPS FX`() {
        Disclaimer.accept(app)
        VeryHighAck.clear(app)
        HighAck.clear(app)
        val veryHighBolus = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/meal"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_VERY_HIGH)
        val vhActivity = Robolectric.buildActivity(WidgetActionActivity::class.java, veryHighBolus).create().get()
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
        assertEquals(CAMAPS, shadowOf(vhActivity).nextStartedActivity.component!!.packageName)

        VeryHighAck.clear(app)
        HighAck.clear(app)
        val highBolus = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/meal"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_HIGH)
        val highActivity = Robolectric.buildActivity(WidgetActionActivity::class.java, highBolus).create().get()
        assertNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
        assertEquals(CAMAPS, shadowOf(highActivity).nextStartedActivity.component!!.packageName)
    }

    @Test fun `Bolus from high trend alert snoozes high trend alerts while other Bolus taps do not`() {
        Disclaimer.accept(app)
        tap("camaps/meal")
        assertNull(HighAck.lastBoost(app))

        val alertBolus = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/meal"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_ALERT)
        val alertActivity = Robolectric.buildActivity(WidgetActionActivity::class.java, alertBolus).create().get()
        assertNotNull(HighAck.lastBoost(app))
        assertEquals(CAMAPS, shadowOf(alertActivity).nextStartedActivity.component!!.packageName)
    }

    @Test fun `Boost from widget snoozes an active Very high alert`() {
        Disclaimer.accept(app)
        VeryHighAck.clear(app)
        HighAck.clear(app)
        val now = System.currentTimeMillis()
        val dump = NotificationDump.of(app, camapsPost(app, "16.2", now))
        app.repository.onCamapsNotification(dump, CamapsParser.parse(dump.viewTexts))
        tap("camaps/boost")
        assertNotNull(VeryHighAck.get(app))
        assertNotNull(HighAck.get(app))
    }

    @Test fun `Ease-off from Low or Urgent low notification acknowledges the alarm`() {
        Disclaimer.accept(app)
        LowAck.clear(app)
        UrgentLowAck.clear(app)
        val lowIntent = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/ease-off"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_LOW)
        Robolectric.buildActivity(WidgetActionActivity::class.java, lowIntent).create()
        assertNotNull(LowAck.get(app))
        assertNull(UrgentLowAck.get(app))

        LowAck.clear(app)
        UrgentLowAck.clear(app)
        val urgentIntent = Intent(app, WidgetActionActivity::class.java)
            .setData(Uri.parse("steadmo://widget/camaps/ease-off"))
            .putExtra(WidgetActionActivity.EXTRA_CANCEL_NOTIFICATION, StatusNotifier.ID_URGENT)
        Robolectric.buildActivity(WidgetActionActivity::class.java, urgentIntent).create()
        assertNull(LowAck.get(app))
        assertNotNull(UrgentLowAck.get(app))
    }
}
