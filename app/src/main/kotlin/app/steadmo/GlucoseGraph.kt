package app.steadmo

import android.graphics.Paint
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import app.steadmo.core.GraphMarkerKind
import app.steadmo.core.GraphMarkers
import app.steadmo.core.HIGH_MMOL
import app.steadmo.core.HistoryEvent
import app.steadmo.core.LOW_MMOL
import app.steadmo.core.GlucoseUnit
import app.steadmo.core.value
import app.steadmo.core.Reading

private const val WINDOW_MILLIS = GraphMarkers.DEFAULT_WINDOW_MILLIS

/** The last three hours, with the 3.9–10 target band and therapy/treatment markers. */
@Composable
fun GlucoseGraph(
    readings: List<Reading>,
    now: Long,
    modifier: Modifier = Modifier,
    unit: GlucoseUnit = GlucoseUnit.MMOL,
    treatments: List<Long> = emptyList(),
    events: List<HistoryEvent> = emptyList(),
) {
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelPx = with(LocalDensity.current) { 11.sp.toPx() }
    val markerLabelPx = with(LocalDensity.current) { 9.5.sp.toPx() }
    val dp = LocalDensity.current.density
    val shown = readings.filter { now - it.timeMillis <= WINDOW_MILLIS }
    val markers = GraphMarkers.forWindow(events, treatments, now)
    val top = maxOf(14.0, (shown.maxOfOrNull { it.mmol } ?: 0.0) + 1.0)
    val bottom = 2.0

    Canvas(modifier.semantics { contentDescription = "Glucose over the last 3 hours" }) {
        val left = labelPx * unit.gutter()
        val width = size.width - left
        fun x(t: Long) = left + width * (1f - (now - t).toFloat() / WINDOW_MILLIS)
        // Room above the top line for its label, even at large font sizes.
        val pad = labelPx
        val markerPaint = Paint().apply { textSize = markerLabelPx; isAntiAlias = true }
        val markerTextHeight = markerPaint.fontMetrics.descent - markerPaint.fontMetrics.ascent
        // A strip under the plot for ticks (and labels when events exist), so they never cover a reading.
        val strip = if (markers.isEmpty()) {
            TICK_STRIP_DP * dp
        } else {
            maxOf(TICK_STRIP_DP * dp, (TICK_GAP_DP + TICK_HEIGHT_DP + 1f) * dp + markerTextHeight)
        }
        val plotBottom = size.height - strip
        fun y(v: Double) = (pad + (plotBottom - pad) * (1 - (v - bottom) / (top - bottom))).toFloat()

        drawRect(
            color = InRangeColor.copy(alpha = 0.12f),
            topLeft = Offset(left, y(HIGH_MMOL)),
            size = Size(width, y(LOW_MMOL) - y(HIGH_MMOL)),
        )
        val paint = Paint().apply { color = labelColor; textSize = labelPx; isAntiAlias = true }
        listOf(LOW_MMOL, HIGH_MMOL).forEach { v ->
            drawLine(gridColor, Offset(left, y(v)), Offset(size.width, y(v)), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        }
        drawIntoCanvas { canvas ->
            listOf(4, 10, 14).forEach { v ->
                canvas.nativeCanvas.drawText(unit.axis(v), 0f, y(v.toDouble()) + labelPx / 3, paint)
            }
        }
        // Therapy & treatment markers (SPEC.md §4.10, §4.21): dashed vertical line behind dots, tick and label below.
        val markerDash = PathEffect.dashPathEffect(floatArrayOf(4f * dp, 3f * dp))
        val tickTop = plotBottom + TICK_GAP_DP * dp
        val tickBottom = tickTop + TICK_HEIGHT_DP * dp
        val labelBaseline = tickBottom + 1f * dp - markerPaint.fontMetrics.ascent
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

/** Height, gap above and width of the marker ticks under a graph, in dp. */
internal const val TICK_STRIP_DP = 12f
internal const val TICK_GAP_DP = 2f
internal const val TICK_HEIGHT_DP = 4f
internal const val TICK_WIDTH_DP = 2f
internal const val MARKER_LINE_WIDTH_DP = 1.25f

/** An axis label at [mmol] (4, 10 or 14): "4" in mmol/L, "72" in mg/dL. */
internal fun GlucoseUnit.axis(mmol: Int): String = value(mmol.toDouble()).removeSuffix(".0")

/** Label width, in text heights, left of a graph: wider for three-digit mg/dL. */
internal fun GlucoseUnit.gutter(): Float = if (this == GlucoseUnit.MGDL) 2.6f else 2f
