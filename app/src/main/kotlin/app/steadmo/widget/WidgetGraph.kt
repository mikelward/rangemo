package app.steadmo.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import app.steadmo.BolusColor
import app.steadmo.MARKER_LINE_WIDTH_DP
import app.steadmo.core.GraphMarkerKind
import app.steadmo.core.GraphMarkers
import app.steadmo.core.HIGH_MMOL
import app.steadmo.core.HistoryEvent
import app.steadmo.core.LOW_MMOL
import app.steadmo.core.GlucoseUnit
import app.steadmo.core.RangeSide
import app.steadmo.core.Reading
import app.steadmo.core.side
import app.steadmo.axis
import app.steadmo.gutter
import app.steadmo.TICK_GAP_DP
import app.steadmo.TICK_STRIP_DP
import app.steadmo.TICK_WIDTH_DP

/** Glance has no canvas, so the widget's 3-hour graph is drawn to a bitmap. */
object WidgetGraph {
    private const val WINDOW_MILLIS = GraphMarkers.DEFAULT_WINDOW_MILLIS

    data class Colors(
        val low: Int,
        val inRange: Int,
        val high: Int,
        val band: Int,
        val grid: Int,
        val label: Int,
        val bolus: Int = BolusColor.toArgb(),
    )

    fun draw(
        readings: List<Reading>,
        now: Long,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        colors: Colors,
        unit: GlucoseUnit = GlucoseUnit.MMOL,
        treatments: List<Long> = emptyList(),
        events: List<HistoryEvent> = emptyList(),
    ): Bitmap {
        val bitmap = createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1))
        val canvas = Canvas(bitmap)
        val shown = readings.filter { now - it.timeMillis <= WINDOW_MILLIS }
        val top = maxOf(14.0, (shown.maxOfOrNull { it.mmol } ?: 0.0) + 1.0)
        val bottom = 2.0
        val labelPx = 10 * density
        val left = labelPx * unit.gutter()
        val width = widthPx - left
        fun x(t: Long) = left + width * (1f - (now - t).toFloat() / WINDOW_MILLIS)
        // Room above the top line for its label.
        val pad = labelPx
        // A strip under the plot for marker ticks, so they never cover a reading.
        val plotBottom = heightPx - TICK_STRIP_DP * density
        fun y(v: Double) = (pad + (plotBottom - pad) * (1 - (v - bottom) / (top - bottom))).toFloat()

        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.color = colors.band
        canvas.drawRect(left, y(HIGH_MMOL), widthPx.toFloat(), y(LOW_MMOL), fill)
        val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.grid
            strokeWidth = density
            pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
        }
        listOf(LOW_MMOL, HIGH_MMOL).forEach { canvas.drawLine(left, y(it), widthPx.toFloat(), y(it), grid) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.label; textSize = labelPx }
        listOf(4, 10, 14).forEach { canvas.drawText(unit.axis(it), 0f, y(it.toDouble()) + labelPx / 3, text) }
        // Therapy & treatment markers (SPEC.md §4.10, §4.21): dashed vertical lines behind dots + bottom ticks.
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = MARKER_LINE_WIDTH_DP * density
            pathEffect = DashPathEffect(floatArrayOf(4 * density, 3 * density), 0f)
        }
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = TICK_WIDTH_DP * density
        }
        GraphMarkers.forWindow(events, treatments, now).forEach { marker ->
            val mx = x(marker.timeMillis).coerceIn(left, widthPx.toFloat().coerceAtLeast(left))
            val color = when (marker.kind) {
                GraphMarkerKind.BOLUS -> colors.bolus
                GraphMarkerKind.BOOST -> colors.high
                GraphMarkerKind.EASE_OFF -> colors.inRange
                GraphMarkerKind.TREATED -> colors.low
                GraphMarkerKind.CHANGED -> colors.label
            }
            linePaint.color = color
            linePaint.alpha = 140
            canvas.drawLine(mx, pad, mx, plotBottom, linePaint)
            tickPaint.color = color
            canvas.drawLine(mx, plotBottom + TICK_GAP_DP * density, mx, heightPx.toFloat(), tickPaint)
        }
        shown.forEachIndexed { i, r ->
            fill.color = when (r.side()) {
                RangeSide.LOW -> colors.low
                RangeSide.HIGH -> colors.high
                RangeSide.IN_RANGE -> colors.inRange
            }
            canvas.drawCircle(x(r.timeMillis), y(r.mmol), (if (i == shown.lastIndex) 4f else 2.5f) * density, fill)
        }
        return bitmap
    }
}
