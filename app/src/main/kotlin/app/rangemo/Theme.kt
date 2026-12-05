package app.rangemo

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.mikelward.androidzoom.compose.FontSizeState
import com.mikelward.androidzoom.compose.ProvideFontSize

/**
 * Material You colors, light or dark as the system is set (SPEC.md §1). With [fontSize]
 * (mikelward/androidzoom, from [rememberRangemoFontSize]), text is drawn at Android's size
 * times the user's own and a two-finger pinch anywhere resizes it; without, Android's size,
 * as tests and previews use.
 */
@Composable
fun RangemoTheme(
    dark: Boolean = isSystemInDarkTheme(),
    fontSize: FontSizeState? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)) {
        if (fontSize == null) content() else ProvideFontSize(fontSize, content = content)
    }
}
