package app.rangemo

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import app.rangemo.core.TextScale

/**
 * Material You colors, light or dark as the system is set (SPEC.md §1), with text at
 * Android's font size times Rangemo's own [TextSize]; with [pinchToResize], pinching the
 * screen changes it.
 */
@Composable
fun RangemoTheme(
    dark: Boolean = isSystemInDarkTheme(),
    pinchToResize: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val themed: @Composable () -> Unit = {
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, TextScale.combined(density.fontScale, TextSize.scale)),
        ) {
            MaterialTheme(
                colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context),
                content = content,
            )
        }
    }
    // The pinch detector stays outside the scaled density: Compose restarts a pointer
    // handler whose density changes, which would cut a pinch off after its first resize.
    if (pinchToResize) Box(Modifier.pinchToResizeText(context)) { themed() } else themed()
}
