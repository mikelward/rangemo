package app.rangemo

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rangemo.core.RangemoLog
import com.mikelward.androidzoom.FontSizeSettings
import com.mikelward.androidzoom.MAX_FONT_SCALE
import com.mikelward.androidzoom.MIN_FONT_SCALE
import com.mikelward.androidzoom.clampFontScale
import com.mikelward.androidzoom.compose.FontSizeState
import com.mikelward.androidzoom.compose.LocalFontSizeState
import com.mikelward.androidzoom.compose.StableInputDensity
import com.mikelward.androidzoom.compose.rememberFontSizeState
import com.mikelward.androidzoom.fontScalePercent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Rangemo's starting text size: Android's own, as before the setting existed. */
const val DEFAULT_TEXT_SCALE = 1f

/**
 * Where Rangemo keeps its text size (mikelward/androidzoom, SPEC.md §1): the scale and
 * whether a pinch may change it. Held in memory too, so every screen sees a change at once.
 */
object FontSizePrefs {
    private const val PREFS = "text_size"
    private const val KEY_SCALE = "scale"
    private const val KEY_PINCH = "pinch"

    private val _settings = MutableStateFlow(FontSizeSettings(scale = DEFAULT_TEXT_SCALE, pinchEnabled = true))
    val settings: StateFlow<FontSizeSettings> = _settings

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _settings.value = FontSizeSettings(
            scale = clampFontScale(prefs.getFloat(KEY_SCALE, DEFAULT_TEXT_SCALE), DEFAULT_TEXT_SCALE),
            pinchEnabled = prefs.getBoolean(KEY_PINCH, true),
        )
    }

    fun setScale(context: Context, scale: Float) {
        val clamped = clampFontScale(scale, DEFAULT_TEXT_SCALE)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY_SCALE, clamped).apply()
        _settings.value = _settings.value.copy(scale = clamped)
        RangemoLog.event("text size: %s%%", fontScalePercent(clamped))
    }

    fun setPinch(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PINCH, enabled).apply()
        _settings.value = _settings.value.copy(pinchEnabled = enabled)
        RangemoLog.event("text size: pinch %s", if (enabled) "on" else "off")
    }
}

/** The text size for a screen, kept in [FontSizePrefs]; pass it to [RangemoTheme]. */
@Composable
fun rememberRangemoFontSize(): FontSizeState {
    val context = LocalContext.current.applicationContext
    val persisted by FontSizePrefs.settings.collectAsStateWithLifecycle()
    return rememberFontSizeState(
        persisted = persisted,
        onScaleSettled = { FontSizePrefs.setScale(context, it) },
        onPinchEnabledChange = { FontSizePrefs.setPinch(context, it) },
        defaultScale = DEFAULT_TEXT_SCALE,
    )
}

/**
 * The size one minus or plus tap away: [deltaPercent] whole points of the percentage shown,
 * stepping from what's shown since the slider and pinch are continuous (as clothescast does).
 */
internal fun stepFontScale(scale: Float, deltaPercent: Int): Float {
    val shown = fontScalePercent(clampFontScale(scale, DEFAULT_TEXT_SCALE))
    return clampFontScale((shown + deltaPercent) / 100f, DEFAULT_TEXT_SCALE)
}

internal const val TEXT_SIZE_SMALLER_TAG = "text_size_smaller"
internal const val TEXT_SIZE_LARGER_TAG = "text_size_larger"

/** Settings' summary of the text size: "100%", with "pinch off" when the pinch is off. */
internal fun textSizeSummary(state: FontSizeState): String =
    "${fontScalePercent(state.scale)}%" + if (state.pinchEnabled) "" else " · pinch off"

/**
 * The text size dialog, styled like Rangemo's other settings: the percentage, a slider with
 * minus and plus at its ends (one percent a tap), and the pinch switch. It moves the shared
 * state every screen is sized by (mikelward/androidzoom), so the screen behind is the preview.
 */
@Composable
internal fun TextSizeDialog(state: FontSizeState, onDismiss: () -> Unit) {
    val percent = fontScalePercent(state.scale)
    // Leaving mid-drag still keeps the size on screen: disposal never calls
    // onValueChangeFinished, and an unfinished drag would hold back later stored values.
    var dragging by remember { mutableStateOf(false) }
    DisposableEffect(state) {
        onDispose { if (dragging) state.commit(state.scale) }
    }
    val step = { delta: Int ->
        val stepped = stepFontScale(state.scale, delta)
        state.preview(stepped)
        state.commit(stepped)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Text size") },
        text = {
            DialogBody(spacing = 0.dp) {
                Text("$percent%", style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { step(-1) },
                        enabled = percent > fontScalePercent(MIN_FONT_SCALE),
                        modifier = Modifier.testTag(TEXT_SIZE_SMALLER_TAG),
                    ) { Icon(RemoveIcon, contentDescription = "Smaller") }
                    // At the unscaled density: the drag changes the scaled one every frame,
                    // which would otherwise restart its own gesture.
                    Box(modifier = Modifier.weight(1f)) {
                        StableInputDensity {
                            Slider(
                                value = state.scale,
                                onValueChange = {
                                    dragging = true
                                    state.preview(it)
                                },
                                onValueChangeFinished = {
                                    dragging = false
                                    state.commit(state.scale)
                                },
                                valueRange = MIN_FONT_SCALE..MAX_FONT_SCALE,
                                modifier = Modifier.semantics { stateDescription = "$percent%" },
                            )
                        }
                    }
                    IconButton(
                        onClick = { step(+1) },
                        enabled = percent < fontScalePercent(MAX_FONT_SCALE),
                        modifier = Modifier.testTag(TEXT_SIZE_LARGER_TAG),
                    ) { Icon(AddIcon, contentDescription = "Larger") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .toggleable(value = state.pinchEnabled, role = Role.Switch, onValueChange = state::choosePinch)
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Pinch to change", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Two fingers on any screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = state.pinchEnabled, onCheckedChange = null)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Material's "remove" glyph, hand-rolled: material-icons-core leaves it out. */
internal val RemoveIcon: ImageVector by lazy { glyph("Remove") { moveTo(19f, 13f); horizontalLineTo(5f); verticalLineToRelative(-2f); horizontalLineToRelative(14f); verticalLineToRelative(2f); close() } }

/** Material's "add" glyph, hand-rolled for the same reason. */
internal val AddIcon: ImageVector by lazy {
    glyph("Add") {
        moveTo(19f, 13f); horizontalLineToRelative(-6f); verticalLineToRelative(6f); horizontalLineToRelative(-2f)
        verticalLineToRelative(-6f); horizontalLineTo(5f); verticalLineToRelative(-2f); horizontalLineToRelative(6f)
        verticalLineTo(5f); horizontalLineToRelative(2f); verticalLineToRelative(6f); horizontalLineToRelative(6f)
        verticalLineToRelative(2f); close()
    }
}

private fun glyph(name: String, path: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply { path(fill = SolidColor(Color.Black), pathBuilder = path) }
        .build()
