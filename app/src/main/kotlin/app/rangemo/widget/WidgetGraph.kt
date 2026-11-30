package app.rangemo.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import app.rangemo.BolusColor
import app.rangemo.MARKER_LINE_WIDTH_DP
import app.rangemo.TIME_TICK_HEIGHT_DP
import app.rangemo.TICK_HEIGHT_DP
import app.rangemo.core.GraphMarkerKind
import app.rangemo.core.GraphMarkers
import app.rangemo.core.GraphTimeAxis
import app.rangemo.core.HIGH_MMOL
import app.rangemo.core.HistoryEvent
import app.rangemo.core.LOW_MMOL
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.RangeSide
import app.rangemo.core.Reading
import app.rangemo.core.side
import app.rangemo.axis
import app.rangemo.gutter
import app.rangemo.TICK_GAP_DP
import app.rangemo.TICK_STRIP_DP
import app.rangemo.TICK_WIDTH_DP
import java.time.ZoneId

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
        zone: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean = true,
    ): Bitmap {
        val bitmap = createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1))
        val canvas = Canvas(bitmap)
        val shown = readings.filter { now - it.timeMillis <= WINDOW_MILLIS }
        val top = maxOf(14.0, (shown.maxOfOrNull { it.mmol } ?: 0.0) + 1.0)
        val bottom = 2.0
        val labelPx = 10 * density
        val timeLabelPx = 9 * density
        val left = labelPx * unit.gutter()
        val width = widthPx - left
        fun x(t: Long) = left + width * (1f - (now - t).toFloat() / WINDOW_MILLIS)
        // Room above the top line for its label and top event ticks.
        val pad = labelPx
        val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.label; textSize = timeLabelPx }
        val timeTextHeight = timePaint.fontMetrics.descent - timePaint.fontMetrics.ascent
        // Bottom x-axis strip for whole-hour ticks and time labels, never covering a reading.
        val strip = maxOf(TICK_STRIP_DP * density, (TICK_GAP_DP + TIME_TICK_HEIGHT_DP + 1f) * density + timeTextHeight)
        val plotBottom = (heightPx - strip).coerceAtLeast(pad + 1f)
        fun y(v: Double) = (pad + (plotBottom - pad) * (1 - (v - bottom) / (top - bottom))).toFloat()

        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.color = colors.band
        canvas.drawRect(left, y(HIGH_MMOL), widthPx.toFloat(), y(LOW_MMOL), fill)
        // Subtle whole-hour vertical grid lines and x-axis time labels.
        val timeGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.grid
            alpha = (android.graphics.Color.alpha(colors.grid) * 0.45f).toInt()
            strokeWidth = 0.75f * density
        }
        val timeTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.grid
            strokeWidth = density
        }
        val timeTickTop = plotBottom + TICK_GAP_DP * density
        val timeTickBottom = timeTickTop + TIME_TICK_HEIGHT_DP * density
        val timeBaseline = timeTickBottom + 1f * density - timePaint.fontMetrics.ascent
        var lastTimeRight = Float.NEGATIVE_INFINITY
        GraphTimeAxis.ticks(now, zone = zone, is24Hour = is24Hour).forEach { tick ->
            val tx = x(tick.timeMillis).coerceIn(left, widthPx.toFloat().coerceAtLeast(left))
            canvas.drawLine(tx, pad, tx, plotBottom, timeGrid)
            canvas.drawLine(tx, timeTickTop, tx, timeTickBottom, timeTickPaint)
            if (heightPx >= pad + strip) {
                val textWidth = timePaint.measureText(tick.label)
                val maxLabelX = (widthPx - textWidth).coerceAtLeast(left)
                val labelX = (tx - textWidth / 2f).coerceIn(left, maxLabelX)
                if (labelX >= lastTimeRight + 4f * density && labelX + textWidth <= widthPx + 1f) {
                    canvas.drawText(tick.label, labelX, timeBaseline, timePaint)
                    lastTimeRight = labelX + textWidth
                }
            }
        }
        val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.grid
            strokeWidth = density
            pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
        }
        listOf(LOW_MMOL, HIGH_MMOL).forEach { canvas.drawLine(left, y(it), widthPx.toFloat(), y(it), grid) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.label; textSize = labelPx }
        listOf(4, 10, 14).forEach { canvas.drawText(unit.axis(it), 0f, y(it.toDouble()) + labelPx / 3, text) }
        // Therapy & treatment markers (SPEC.md §4.10, §4.21): dashed vertical lines behind dots + top ticks.
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = MARKER_LINE_WIDTH_DP * density
            pathEffect = DashPathEffect(floatArrayOf(4 * density, 3 * density), 0f)
        }
        val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = TICK_WIDTH_DP * density
        }
        val markerTickBottom = (pad - TICK_GAP_DP * density).coerceAtLeast(0f)
        val markerTickTop = (markerTickBottom - TICK_HEIGHT_DP * density).coerceAtLeast(0f)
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
            linePaint.alpha = (android.graphics.Color.alpha(color) * 0.55f).toInt()
            canvas.drawLine(mx, pad, mx, plotBottom, linePaint)
            tickPaint.color = color
            canvas.drawLine(mx, markerTickTop, mx, markerTickBottom, tickPaint)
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
