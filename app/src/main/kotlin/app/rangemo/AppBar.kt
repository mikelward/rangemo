package app.rangemo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal const val RANGEMO_LOGO_TAG = "rangemo_logo"

// Target Ribbon (2A) cropped to its visible bounds inside the 108×108
// ic_launcher_foreground.xml viewport (2:1 aspect ratio).
private const val LOGO_LEFT = 25.0f
private const val LOGO_TOP = 39.4f
private const val LOGO_WIDTH = 58.4f
private const val LOGO_HEIGHT = 29.2f

private val LogoRailLight = Color(0xFF9FD0D6)
private val LogoCurveLight = Color(0xFF0A7C8C)
private val LogoHaloLight = Color(0x2E1F9D55)
private val LogoDotLight = Color(0xFF1F9D55)

private val LogoRailDark = Color(0xFF4D8890)
private val LogoCurveDark = Color(0xFF3CB8C8)
private val LogoHaloDark = Color(0x3D30A46C)
private val LogoDotDark = Color(0xFF30A46C)

/**
 * Rangemo's Target Ribbon mark, mirroring the exact geometry of
 * `res/drawable/ic_launcher_foreground.xml` with light and dark theme colors.
 */
@Composable
internal fun RangemoLogo(modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val railColor = if (dark) LogoRailDark else LogoRailLight
    val curveColor = if (dark) LogoCurveDark else LogoCurveLight
    val haloColor = if (dark) LogoHaloDark else LogoHaloLight
    val dotColor = if (dark) LogoDotDark else LogoDotLight

    Canvas(
        modifier = modifier
            .size(width = 40.dp, height = 20.dp)
            .testTag(RANGEMO_LOGO_TAG),
    ) {
        val scale = minOf(size.width / LOGO_WIDTH, size.height / LOGO_HEIGHT)
        val offsetX = (size.width - LOGO_WIDTH * scale) / 2f - LOGO_LEFT * scale
        val offsetY = (size.height - LOGO_HEIGHT * scale) / 2f - LOGO_TOP * scale
        fun x(v: Float) = offsetX + v * scale
        fun y(v: Float) = offsetY + v * scale

        val railStroke = 1.15f * scale
        for (railY in listOf(41.76f, 66.24f)) {
            val py = y(railY)
            for (i in 0 until 10) {
                val startX = 26.64f + i * 5.76f
                drawLine(
                    color = railColor,
                    start = Offset(x(startX), py),
                    end = Offset(x(startX + 2.88f), py),
                    strokeWidth = railStroke,
                    cap = StrokeCap.Round,
                )
            }
        }

        val curve = Path().apply {
            moveTo(x(28.08f), y(43.20f))
            cubicTo(x(33.12f), y(43.20f), x(35.28f), y(63.36f), x(41.04f), y(63.36f))
            cubicTo(x(46.80f), y(63.36f), x(48.96f), y(46.08f), x(54.72f), y(46.08f))
            cubicTo(x(59.76f), y(46.08f), x(61.92f), y(54.00f), x(66.96f), y(54.00f))
            lineTo(x(76.32f), y(54.00f))
        }
        drawPath(
            path = curve,
            color = curveColor,
            style = Stroke(width = 2.88f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        val dotCenter = Offset(x(76.32f), y(54.00f))
        drawCircle(color = haloColor, radius = 6.12f * scale, center = dotCenter)
        drawCircle(color = dotColor, radius = 3.31f * scale, center = dotCenter)
    }
}

/**
 * Shared top app bar with the Rangemo logo in the top-left beside the title
 * (after the Back arrow on child screens).
 */
@Composable
internal fun RangemoAppBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(
                start = if (onBack != null) 4.dp else 16.dp,
                end = 4.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
            }
        }
        RangemoLogo(modifier = Modifier.padding(end = 12.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
                .semantics { heading() },
        )
        actions()
    }
}
