package app.rangemo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.rangemo.core.MealPresets
import app.rangemo.core.RangemoLog
import app.rangemo.widget.WidgetActionActivity

/**
 * Long-press shortcuts on Rangemo's launcher icon: the configured meal presets
 * and Boost. They go through the same UI-less activity as the widget's buttons,
 * so they copy the grams, open CamAPS FX, and (with CamAPS FX shortcuts on) go
 * straight to its screen; before the disclaimer is accepted they open Rangemo.
 */
object LauncherShortcuts {
    private data class Spec(val id: String, val label: String, val path: String, val icon: Int)

    fun publish(context: Context, mealPresetsGrams: List<Int> = MealPresets.DEFAULT_GRAMS) {
        val grams = MealPresets(mealPresetsGrams).normalized().grams
        val specs = grams.map { g ->
            Spec("meal_$g", "$g g", "meal/$g", R.drawable.ic_shortcut_meal)
        } + Spec("boost", "Boost", "camaps/boost", R.drawable.ic_shortcut_boost)
        val shortcuts = specs.mapIndexed { rank, spec ->
            ShortcutInfoCompat.Builder(context, spec.id)
                .setShortLabel(spec.label)
                .setLongLabel(if (spec.path.startsWith("meal/")) "Meal, ${spec.label}" else spec.label)
                .setIcon(IconCompat.createWithResource(context, spec.icon))
                .setRank(rank)
                .setIntent(
                    Intent(context, WidgetActionActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .setData(Uri.parse("${WidgetActionActivity.SCHEME}://widget/${spec.path}")),
                )
                .build()
        }
        val ok = ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        RangemoLog.event("shortcuts: launcher shortcuts %s", if (ok) "published" else "rate-limited; kept the old ones")
    }

    /** Removes CamAPS FX meal/Boost launcher shortcuts when in read-only Follower mode. */
    fun clear(context: Context) {
        ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        RangemoLog.event("shortcuts: launcher shortcuts cleared")
    }
}
