package app.steadmo

import android.content.Context

/**
 * The last low reading the user was alarmed about or treated, so "Back in
 * range" (SPEC.md §4.20) knows there's a low to recover from, across restarts.
 */
object BackInRangeMark {
    private const val PREFS = "back_in_range"
    private const val KEY_LAST_LOW = "last_low_at"

    fun lastLowAt(context: Context): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_LOW, 0L).takeIf { it > 0 }

    fun mark(context: Context, at: Long) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_LOW, at).apply()

    fun clear(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LAST_LOW).apply()
}
