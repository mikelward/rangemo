package app.rangemo

import android.content.Context
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import app.rangemo.core.RangemoLog
import app.rangemo.core.TextScale

/**
 * Rangemo's own text size (SPEC.md §1), on top of Android's font size: set in
 * Settings, or by pinching any screen. Every screen's [RangemoTheme] reads [scale].
 */
object TextSize {
    private const val PREFS = "text_size"
    private const val KEY_SCALE = "scale"

    /** The scale screens draw with; follows a pinch as it happens. */
    var scale by mutableFloatStateOf(TextScale.DEFAULT)
        private set

    fun load(context: Context) {
        scale = TextScale.snap(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_SCALE, TextScale.DEFAULT),
        )
    }

    /** Sets and keeps [value], snapped to a step. */
    fun set(context: Context, value: Float) {
        val snapped = TextScale.snap(value)
        scale = snapped
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_SCALE, snapped).apply()
        RangemoLog.event("text size: %s", TextScale.label(snapped))
    }

    /** Follows a pinch without keeping it, until [set]. */
    fun preview(value: Float) {
        scale = TextScale.clamp(value)
    }
}

/**
 * Two fingers pinching or spreading anywhere on the screen change [TextSize]; one finger
 * scrolls and taps as usual. The size follows the pinch and snaps to a step on release.
 */
fun Modifier.pinchToResizeText(context: Context): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var startSpan = 0f
        var startScale = TextSize.scale
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                val span = (pressed[0].position - pressed[1].position).getDistance()
                if (!pinching) {
                    pinching = true
                    startSpan = span
                    startScale = TextSize.scale
                } else if (startSpan > 0f) {
                    TextSize.preview(startScale * span / startSpan)
                }
                // A pinch isn't a scroll or a tap on what's under it.
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) TextSize.set(context, TextSize.scale)
    }
}
