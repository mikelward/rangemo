package app.rangemo

import android.app.Application
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import app.rangemo.widget.WidgetActionActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LauncherShortcutsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `the app publishes meal and Boost shortcuts that go through the widget's actions`() {
        // RangemoApp.onCreate has already published them.
        val shortcuts = ShortcutManagerCompat.getDynamicShortcuts(app).sortedBy { it.rank }
        assertEquals(listOf("20 g", "30 g", "40 g", "Boost"), shortcuts.map { it.shortLabel.toString() })
        assertEquals("Meal, 20 g", shortcuts[0].longLabel.toString())
        val intent = shortcuts[3].intent
        assertEquals(WidgetActionActivity::class.java.name, intent.component!!.className)
        assertEquals("rangemo://widget/camaps/boost", intent.dataString)
        assertEquals("rangemo://widget/meal/40", shortcuts[2].intent.dataString)
    }

    @Test fun `publishing custom meal presets replaces the dynamic shortcuts`() {
        LauncherShortcuts.publish(app, listOf(15, 25, 50))
        val shortcuts = ShortcutManagerCompat.getDynamicShortcuts(app).sortedBy { it.rank }
        assertEquals(listOf("15 g", "25 g", "50 g", "Boost"), shortcuts.map { it.shortLabel.toString() })
        assertEquals("rangemo://widget/meal/15", shortcuts[0].intent.dataString)
        assertEquals("rangemo://widget/meal/25", shortcuts[1].intent.dataString)
        assertEquals("rangemo://widget/meal/50", shortcuts[2].intent.dataString)
    }
}
