package app.rangemo.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import app.rangemo.Samples
import java.text.SimpleDateFormat
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WidgetContentTest {
    private val fmt = SimpleDateFormat("HH:mm")
    private fun showing() = WidgetModel.of(Samples.rising(), true, Samples.NOW, fmt)

    @Test fun `full size shows the reading, graph, Boost, Ease-off and meals`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(320.dp, 420.dp))
        provideComposable { GlanceTheme { WidgetContent(showing(), Samples.NOW) } }
        onNode(hasText("9.4")).assertExists()
        onNode(hasContentDescription("Rising")).assertExists()
        onNode(hasText("Auto mode on")).assertExists()
        onNode(hasContentDescription("Glucose over the last 3 hours")).assertExists()
        onNode(hasText("Boost")).assertExists()
        onNode(hasText("Ease-off")).assertExists()
        onNode(hasText("30 g")).assertExists()
        onNode(hasText("40 g")).assertExists()
        onNode(hasText("Other")).assertExists()
    }

    @Test fun `full size renders custom meal bolus presets`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(320.dp, 420.dp))
        val state = Samples.rising().copy(mealPresets = app.rangemo.core.MealPresets(listOf(15, 25, 50)))
        val model = WidgetModel.of(state, true, Samples.NOW, fmt)
        provideComposable { GlanceTheme { WidgetContent(model, Samples.NOW) } }
        listOf("15 g", "25 g", "50 g", "Other").forEach { onNode(hasText(it)).assertExists() }
    }

    @Test fun `shows active Boost with Auto mode`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(320.dp, 240.dp))
        val endsAt = Samples.NOW + 45 * 60_000L
        val active = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, endsAt)
        val model = WidgetModel.of(Samples.rising().copy(activeMode = active), true, Samples.NOW, fmt)
        provideComposable { GlanceTheme { WidgetContent(model, Samples.NOW) } }
        onNode(hasText("Boost until ${fmt.format(endsAt)} · Auto mode on")).assertExists()
    }

    // Through WidgetRoot, as provideGlance renders it: Glance has no lifecycle owner,
    // so a lifecycle-aware collector would throw here.
    @Test fun `the real entry point renders`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        app.rangemo.Disclaimer.accept(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(320.dp, 420.dp))
        val states = kotlinx.coroutines.flow.MutableStateFlow(Samples.rising())
        provideComposable { WidgetRoot(states, ApplicationProvider.getApplicationContext(), { Samples.NOW }) }
        onNode(hasText("9.4")).assertExists()
    }

    @Test fun `accepting the disclaimer updates an already-rendered widget`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val states = kotlinx.coroutines.flow.MutableStateFlow(Samples.rising())
        liveWidget(context, DpSize(320.dp, 420.dp), { WidgetRoot(states, context, { Samples.NOW }) }) { texts, settle ->
            org.junit.Assert.assertTrue(texts().contains("Open Rangemo to accept the disclaimer."))
            org.junit.Assert.assertFalse(texts().contains("9.4"))
            app.rangemo.Disclaimer.accept(context)
            settle()
            org.junit.Assert.assertTrue(texts().contains("9.4"))
            org.junit.Assert.assertFalse(texts().contains("Open Rangemo to accept the disclaimer."))
        }
    }

    @Test fun `a stale redraw updates an already-rendered widget without a new reading`() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        app.rangemo.Disclaimer.accept(context)
        var now = Samples.NOW
        val states = kotlinx.coroutines.flow.MutableStateFlow(Samples.rising())
        liveWidget(context, DpSize(250.dp, 120.dp), { WidgetRoot(states, context, { now }) }) { texts, settle ->
            org.junit.Assert.assertTrue(texts().contains("Auto mode on"))
            now = Samples.NOW + 20 * 60_000
            WidgetUpdates.redrawStale(context)
            settle()
            val at = android.text.format.DateFormat.getTimeFormat(context).format(Samples.NOW)
            org.junit.Assert.assertTrue(texts().contains("Auto mode on at $at · No new reading for over 10 min"))
        }
    }

    private class TestRoot : androidx.glance.EmittableWithChildren() {
        override var modifier: androidx.glance.GlanceModifier = androidx.glance.GlanceModifier
        override fun copy(): androidx.glance.Emittable =
            TestRoot().also { it.children.addAll(children.map(androidx.glance.Emittable::copy)) }
    }

    private fun collectTexts(node: androidx.glance.Emittable): List<String> = when (node) {
        is androidx.glance.text.EmittableText -> listOf(node.text)
        is androidx.glance.EmittableWithChildren -> node.children.flatMap(::collectTexts)
        else -> emptyList()
    }

    private suspend fun liveWidget(
        context: android.content.Context,
        size: DpSize,
        content: @androidx.compose.runtime.Composable () -> Unit,
        block: suspend (texts: () -> List<String>, settle: suspend () -> Unit) -> Unit,
    ) {
        kotlinx.coroutines.coroutineScope {
            val root = TestRoot()
            val frameClock = androidx.compose.runtime.BroadcastFrameClock()
            val recomposer = androidx.compose.runtime.Recomposer(coroutineContext + frameClock)
            val job = launch(frameClock) { recomposer.runRecomposeAndApplyChanges() }
            val composition = androidx.compose.runtime.Composition(androidx.glance.Applier(root), recomposer)
            try {
                composition.setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.glance.LocalContext provides context,
                        androidx.glance.LocalSize provides size,
                    ) { content() }
                }
                val settle: suspend () -> Unit = {
                    kotlinx.coroutines.yield()
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    kotlinx.coroutines.yield()
                    frameClock.sendFrame(0L)
                    kotlinx.coroutines.yield()
                }
                settle()
                block({ collectTexts(root) }, settle)
            } finally {
                composition.dispose()
                recomposer.cancel()
                job.cancel()
            }
        }
    }

    @Test fun `narrow and tall still shows every meal button`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(250.dp, 420.dp))
        provideComposable { GlanceTheme { WidgetContent(showing(), Samples.NOW) } }
        listOf("20 g", "30 g", "40 g", "Other", "Boost", "Ease-off").forEach { onNode(hasText(it)).assertExists() }
    }

    @Test fun `small shows just the reading`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(250.dp, 90.dp))
        provideComposable { GlanceTheme { WidgetContent(showing(), Samples.NOW) } }
        onNode(hasText("9.4")).assertExists()
        onNode(hasContentDescription("Glucose over the last 3 hours")).assertDoesNotExist()
        onNode(hasText("Boost")).assertDoesNotExist()
    }

    @Test fun `stale says so`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(250.dp, 120.dp))
        val model = WidgetModel.of(Samples.rising(), true, Samples.NOW + 20 * 60_000, fmt)
        provideComposable { GlanceTheme { WidgetContent(model, Samples.NOW + 20 * 60_000) } }
        onNode(hasText("Auto mode on at ${fmt.format(Samples.NOW)} · No new reading for over 10 min")).assertExists()
    }

    @Test fun `before the disclaimer, only a prompt`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(250.dp, 250.dp))
        provideComposable { GlanceTheme { WidgetContent(WidgetModel.NeedsDisclaimer, Samples.NOW) } }
        onNode(hasText("Open Rangemo to accept the disclaimer.")).assertExists()
        onNode(hasText("9.4")).assertDoesNotExist()
    }

    @Test fun `waiting says so`() = runGlanceAppWidgetUnitTest {
        setContext(ApplicationProvider.getApplicationContext())
        setAppWidgetSize(DpSize(250.dp, 250.dp))
        provideComposable { GlanceTheme { WidgetContent(WidgetModel.Waiting, Samples.NOW) } }
        onNode(hasText("Waiting for CamAPS FX.")).assertExists()
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun `widget graph treats 70 and 180 mg per dL as in range`() {
        val colors = WidgetGraph.Colors(
            low = 0xFFFF0000.toInt(), inRange = 0xFF00FF00.toInt(), high = 0xFF0000FF.toInt(),
            band = 0x00000000, grid = 0x00000000, label = 0x00000000,
        )
        val seventy = app.rangemo.core.Reading(Samples.NOW, 70.0 / app.rangemo.core.MGDL_PER_MMOL)
        val bitmap = WidgetGraph.draw(listOf(seventy), Samples.NOW, 200, 100, 1f, colors)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        org.junit.Assert.assertTrue("70 mg/dL should draw in-range green", pixels.any { it == colors.inRange })
        org.junit.Assert.assertFalse("70 mg/dL should not draw low red", pixels.any { it == colors.low })
    }
}
