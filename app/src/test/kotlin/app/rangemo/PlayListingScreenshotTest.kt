package app.rangemo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.rangemo.core.GlucoseUnit
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Play listing's graphics (docs/play-store/README.md): the 512 px icon, the feature graphic
 * and the phone screenshots, written into `play/`. Android draws them, from the launcher icon's
 * own layers and the app's own screens with the screenshot fixtures, so they can't drift from
 * the app; CI re-records them and fails on any difference, like the other screenshots.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayListingScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val icon get() = compose.activity.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable

    @Test fun appIcon() {
        val size = 512
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // A launcher shows the middle 72dp of an adaptive icon's 108dp layers, so draw them at
        // 108/72 and keep the middle: the mark is the size people see on their home screen.
        val layer = size * ADAPTIVE_CANVAS / ADAPTIVE_VISIBLE
        val inset = ((layer - size) / 2).toInt()
        for (drawable in listOf(icon.background, icon.foreground)) {
            drawable.setBounds(-inset, -inset, size + inset, size + inset)
            drawable.draw(canvas)
        }
        // Play masks the corners itself and rejects an icon that isn't opaque.
        val pixels = IntArray(size * size).also { bitmap.getPixels(it, 0, size, 0, 0, size, size) }
        assertTrue("The Play icon must be opaque", pixels.all { Color.alpha(it) == 255 })
        bitmap.captureRoboImage(filePath = "$PLAY/icon-512.png")
    }

    @Test fun featureGraphic() {
        val width = 1024
        val height = 500
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)

        // The mark: the icon's foreground, cropped to what it paints (ic_launcher_foreground.xml's
        // comment gives the extent in its 108-unit viewport).
        val markWidth = 280f
        val scale = markWidth / (MARK_RIGHT - MARK_LEFT)
        val markHeight = (MARK_BOTTOM - MARK_TOP) * scale
        val markX = SAFE_MARGIN
        val markY = (height - markHeight) / 2
        canvas.save()
        canvas.translate(markX - MARK_LEFT * scale, markY - MARK_TOP * scale)
        icon.foreground.setBounds(0, 0, (ADAPTIVE_CANVAS * scale).toInt(), (ADAPTIVE_CANVAS * scale).toInt())
        icon.foreground.draw(canvas)
        canvas.restore()

        val textX = markX + markWidth + 40f
        val textWidth = (width - SAFE_MARGIN - textX).toInt()
        val name = layout(compose.activity.getString(R.string.app_name), 112f, bold = true, textWidth, INK)
        val tagline = layout(TAGLINE, 36f, bold = false, textWidth, INK_MUTED)
        assertEquals("The name must fit on one line", 1, name.lineCount)
        assertTrue("The tagline must fit on two lines", tagline.lineCount <= 2)
        val gap = 20f
        val top = (height - name.height - gap - tagline.height) / 2
        canvas.save()
        canvas.translate(textX, top)
        name.draw(canvas)
        canvas.translate(0f, name.height + gap)
        tagline.draw(canvas)
        canvas.restore()

        bitmap.captureRoboImage(filePath = "$LISTING/feature-graphic.png")
    }

    @Test fun phoneScreenshots() {
        val zone = java.time.ZoneOffset.UTC
        screenshot("01-at-a-glance", "Glucose, trend and CamAPS FX at a glance", dark = false) {
            HomeScreen(Samples.rising(), true, true, {}, {}, {}, {}, clock = { Samples.NOW }, ticking = false)
        }
        screenshot("02-urgent-low", "An urgent low alarm, even on the lock screen", dark = false) {
            UrgentLowScreen("2.8 mmol/L", "just now", stale = false, onTreated = {}, onOk = {})
        }
        screenshot("03-camaps-fx", "Meals, Boost and Ease-off open in CamAPS FX", dark = true) {
            HomeScreen(
                Samples.rising().copy(
                    activeMode = app.rangemo.core.ActiveCamapsMode(app.rangemo.core.CamapsMode.BOOST, Samples.NOW + 84 * MINUTE),
                ),
                true, true, {}, {}, {}, {}, clock = { Samples.NOW }, ticking = false,
            )
        }
        screenshot("04-history", "90 days of readings and events", dark = false) {
            EventHistoryScreen(
                events = Samples.historyEvents(),
                readings = Samples.historyReadings(),
                unit = GlucoseUnit.MMOL,
                zone = zone,
                now = Samples.HISTORY_NOW,
                onBack = {},
            )
        }
        screenshot("05-weekly-report", "Time in range, week by week", dark = false) {
            WeeklyReportScreen(summary = Samples.weeklySummary(), unit = GlucoseUnit.MMOL, zone = zone, onShare = {}, onBack = {})
        }
    }

    /** One phone screenshot: a caption over the screen in a phone frame, 1080 × 2160 (Play's 2:1 maximum). */
    private fun screenshot(name: String, caption: String, dark: Boolean, content: @Composable () -> Unit) {
        val screen = render(compose, dark, content)
        val width = 1080
        val height = 2160
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)

        val text = layout(caption, 72f, bold = true, width - 2 * 96, INK, Layout.Alignment.ALIGN_CENTER)
        assertTrue("\"$caption\" must fit on two lines", text.lineCount <= 2)
        val captionTop = 120f
        canvas.save()
        canvas.translate(96f, captionTop + (CAPTION_HEIGHT - text.height) / 2)
        text.draw(canvas)
        canvas.restore()

        // The screen, scaled into a dark bezel; the bezel runs off the bottom edge like a phone
        // held in frame, so the screen's top is what shows.
        val screenWidth = 760f
        val screenHeight = screenWidth * screen.height / screen.width
        val bezel = 18f
        val left = (width - screenWidth) / 2
        val top = captionTop + CAPTION_HEIGHT + 72f
        val frame = RectF(left - bezel, top - bezel, left + screenWidth + bezel, top + screenHeight + bezel)
        canvas.drawRoundRect(frame, 72f, 72f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BEZEL })
        val screenRect = RectF(left, top, left + screenWidth, top + screenHeight)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(screenRect, 54f, 54f, Path.Direction.CW) })
        canvas.drawBitmap(screen, null, screenRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restore()

        bitmap.captureRoboImage(filePath = "$LISTING/phone-screenshots/$name.png")
    }

    private fun layout(
        text: String,
        size: Float,
        bold: Boolean,
        width: Int,
        color: Int,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) 700 else 400, false)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(alignment)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setLineSpacing(0f, 1.1f)
            .setIncludePad(false)
            .build()
    }

    private companion object {
        const val PLAY = "../play"
        const val LISTING = "$PLAY/listings/en-US"

        /** Must match play/listings/en-US/short-description.txt's first sentence. */
        const val TAGLINE = "Your glucose, trend and CamAPS FX status in one place."

        /** The icon's colors (ic_launcher_foreground.xml): its teal, darkened for text. */
        val BACKGROUND = Color.parseColor("#E6F3F5")
        val INK = Color.parseColor("#0A3F47")
        val INK_MUTED = Color.parseColor("#2E5F66")
        val BEZEL = Color.parseColor("#171717")

        const val CAPTION_HEIGHT = 180f

        /** Play crops the feature graphic's edges on some surfaces; keep everything inside this. */
        const val SAFE_MARGIN = 72f

        const val ADAPTIVE_CANVAS = 108f
        const val ADAPTIVE_VISIBLE = 72f

        /** What the foreground paints, halo included, in its 108-unit viewport. */
        const val MARK_LEFT = 26f
        const val MARK_RIGHT = 83.2f
        const val MARK_TOP = 41f
        const val MARK_BOTTOM = 67f
    }
}
