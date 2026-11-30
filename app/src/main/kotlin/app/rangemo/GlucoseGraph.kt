package app.rangemo

import android.graphics.Paint
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import app.rangemo.core.GraphMarkerKind
import app.rangemo.core.GraphMarkers
import app.rangemo.core.GraphTimeAxis
import app.rangemo.core.HIGH_MMOL
import app.rangemo.core.HistoryEvent
import app.rangemo.core.LOW_MMOL
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.value
import app.rangemo.core.Reading
import java.time.ZoneId

private const val WINDOW_MILLIS = GraphMarkers.DEFAULT_WINDOW_MILLIS

/** The last three hours, with the 3.9–10 target band, x-axis time labels, and therapy/treatment markers. */
@Composable
fun GlucoseGraph(
    readings: List<Reading>,
    now: Long,
    modifier: Modifier = Modifier,
    unit: GlucoseUnit = GlucoseUnit.MMOL,
    treatments: List<Long> = emptyList(),
    events: List<HistoryEvent> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean? = null,
) {
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelPx = with(LocalDensity.current) { 11.sp.toPx() }
    val timeLabelPx = with(LocalDensity.current) { 10.sp.toPx() }
    val markerLabelPx = with(LocalDensity.current) { 9.5.sp.toPx() }
    val dp = LocalDensity.current.density
    val context = LocalContext.current
    val use24Hour = is24Hour ?: DateFormat.is24HourFormat(context)
    val shown = readings.filter { now - it.timeMillis <= WINDOW_MILLIS }
    val markers = GraphMarkers.forWindow(events, treatments, now)
    val timeTicks = GraphTimeAxis.ticks(now, zone = zone, is24Hour = use24Hour)
    val top = maxOf(14.0, (shown.maxOfOrNull { it.mmol } ?: 0.0) + 1.0)
    val bottom = 2.0

    Canvas(modifier.semantics { contentDescription = "Glucose over the last 3 hours" }) {
        val left = labelPx * unit.gutter()
        val width = size.width - left
        fun x(t: Long) = left + width * (1f - (now - t).toFloat() / WINDOW_MILLIS)
        val markerPaint = Paint().apply { textSize = markerLabelPx; isAntiAlias = true }
        val markerTextHeight = markerPaint.fontMetrics.descent - markerPaint.fontMetrics.ascent
        val timePaint = Paint().apply { color = labelColor; textSize = timeLabelPx; isAntiAlias = true }
        val timeTextHeight = timePaint.fontMetrics.descent - timePaint.fontMetrics.ascent
        // Room above the top line for the top axis label, plus event labels when markers exist.
        val pad = if (markers.isEmpty()) {
            labelPx
        } else {
            maxOf(labelPx, markerTextHeight + (TICK_HEIGHT_DP + TICK_GAP_DP + 1f) * dp)
        }
        // Bottom x-axis strip for whole-hour ticks and time labels, never covering a reading.
        val strip = maxOf(TICK_STRIP_DP * dp, (TICK_GAP_DP + TIME_TICK_HEIGHT_DP + 1f) * dp + timeTextHeight)
        val plotBottom = (size.height - strip).coerceAtLeast(pad + 1f)
        fun y(v: Double) = (pad + (plotBottom - pad) * (1 - (v - bottom) / (top - bottom))).toFloat()

        drawRect(
            color = InRangeColor.copy(alpha = 0.12f),
            topLeft = Offset(left, y(HIGH_MMOL)),
            size = Size(width, y(LOW_MMOL) - y(HIGH_MMOL)),
        )
        // Subtle whole-hour vertical grid lines and x-axis time labels.
        val timeTickTop = plotBottom + TICK_GAP_DP * dp
        val timeTickBottom = timeTickTop + TIME_TICK_HEIGHT_DP * dp
        val timeBaseline = timeTickBottom + 1f * dp - timePaint.fontMetrics.ascent
        var lastTimeRight = Float.NEGATIVE_INFINITY
        timeTicks.forEach { tick ->
            val tx = x(tick.timeMillis).coerceIn(left, size.width.coerceAtLeast(left))
            drawLine(
                gridColor.copy(alpha = 0.45f),
                Offset(tx, pad),
                Offset(tx, plotBottom),
                strokeWidth = 0.75f * dp,
            )
            drawLine(
                gridColor,
                Offset(tx, timeTickTop),
                Offset(tx, timeTickBottom),
                strokeWidth = 1f * dp,
            )
            val textWidth = timePaint.measureText(tick.label)
            val maxLabelX = (size.width - textWidth).coerceAtLeast(left)
            val labelX = (tx - textWidth / 2f).coerceIn(left, maxLabelX)
            if (labelX >= lastTimeRight + 4f * dp && labelX + textWidth <= size.width + 1f) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(tick.label, labelX, timeBaseline, timePaint)
                }
                lastTimeRight = labelX + textWidth
            }
        }
        val paint = Paint().apply { color = labelColor; textSize = labelPx; isAntiAlias = true }
        listOf(LOW_MMOL, HIGH_MMOL).forEach { v ->
            drawLine(gridColor, Offset(left, y(v)), Offset(size.width, y(v)), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        }
        drawIntoCanvas { canvas ->
            listOf(4, 10, 14).forEach { v ->
                canvas.nativeCanvas.drawText(unit.axis(v), 0f, y(v.toDouble()) + labelPx / 3, paint)
            }
        }
        // Therapy & treatment markers (SPEC.md §4.10, §4.21): dashed vertical line behind dots, tick and label above.
        val markerDash = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 3f * dp))
        val tickBottom = pad - TICK_GAP_DP * dp
        val tickTop = tickBottom - TICK_HEIGHT_DP * dp
        val labelBaseline = tickTop - 1f * dp - markerPaint.fontMetrics.descent
        var lastLabelRight = Float.NEGATIVE_INFINITY
        markers.forEach { marker ->
            val mx = x(marker.timeMillis).coerceIn(left, size.width.coerceAtLeast(left))
            val markerColor = markerColor(marker.kind, Color(labelColor))
            drawLine(
                markerColor.copy(alpha = 0.55f),
                Offset(mx, pad),
                Offset(mx, plotBottom),
                strokeWidth = MARKER_LINE_WIDTH_DP * dp,
                pathEffect = markerDash,
            )
            drawLine(
                markerColor,
                Offset(mx, tickTop),
                Offset(mx, tickBottom),
                strokeWidth = TICK_WIDTH_DP * dp,
            )
            markerPaint.color = markerColor.toArgb()
            val textWidth = markerPaint.measureText(marker.label)
            val maxLabelX = (size.width - textWidth).coerceAtLeast(left)
            val labelX = (mx - textWidth / 2f).coerceIn(left, maxLabelX)
            if (labelX >= lastLabelRight + 4f * dp && labelX + textWidth <= size.width + 1f) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawText(marker.label, labelX, labelBaseline, markerPaint)
                }
                lastLabelRight = labelX + textWidth
            }
        }
        shown.forEachIndexed { i, r ->
            val last = i == shown.lastIndex
            drawCircle(rangeColor(r.mmol), radius = if (last) 7f else 4.5f, center = Offset(x(r.timeMillis), y(r.mmol)))
        }
    }
}

private fun markerColor(kind: GraphMarkerKind, muted: Color): Color = when (kind) {
    GraphMarkerKind.BOLUS -> BolusColor
    GraphMarkerKind.BOOST -> HighColor
    GraphMarkerKind.EASE_OFF -> InRangeColor
    GraphMarkerKind.TREATED -> LowColor
    GraphMarkerKind.CHANGED -> muted
}

/** Height, gap above and width of the ticks on a graph, in dp. */
internal const val TICK_STRIP_DP = 12f
internal const val TICK_GAP_DP = 2f
internal const val TICK_HEIGHT_DP = 4f
internal const val TIME_TICK_HEIGHT_DP = 3f
internal const val TICK_WIDTH_DP = 2f
internal const val MARKER_LINE_WIDTH_DP = 1.25f

/** An axis label at [mmol] (4, 10 or 14): "4" in mmol/L, "72" in mg/dL. */
internal fun GlucoseUnit.axis(mmol: Int): String = value(mmol.toDouble()).removeSuffix(".0")

/** Label width, in text heights, left of a graph: wider for three-digit mg/dL. */
internal fun GlucoseUnit.gutter(): Float = if (this == GlucoseUnit.MGDL) 2.6f else 2f
