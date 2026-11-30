package app.rangemo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rangemo.core.RangemoLog
import app.rangemo.core.TimelyInsight
import app.rangemo.core.TimelyInsightKind
import app.rangemo.core.TimelyInsights
import app.rangemo.core.WeeklyReport

/**
 * Persistence for the opt-out timely insights setting, cooldown timestamps,
 * and the currently active dismissible home-screen insight card (`SPEC.md` §4.16).
 */
object TimelyInsightsStore {
    private const val PREFS = "timely_insights"
    const val ACTION_DISMISS = "app.rangemo.TIMELY_INSIGHT_DISMISS"
    private const val KEY_ON = "on"
    private const val KEY_LAST_SHOWN_AT = "last_shown_at"
    private const val KEY_KIND_PREFIX = "kind_"
    private const val KEY_ACTIVE_KIND = "active_kind"
    private const val KEY_ACTIVE_SEVERITY = "active_severity"
    private const val KEY_ACTIVE_TITLE = "active_title"
    private const val KEY_ACTIVE_DETAIL = "active_detail"
    private const val KEY_ACTIVE_SUGGESTION = "active_suggestion"
    private const val KEY_ACTIVE_AT = "active_at"

    /** Opt-out: enabled by default on Primary. */
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    fun setEnabled(context: Context, on: Boolean) {
        RangemoLog.event("insights: timely insights %s", if (on) "on" else "off")
        val edit = prefs(context).edit().putBoolean(KEY_ON, on)
        if (!on) {
            clearActiveFields(edit)
            StatusNotifier(context).cancelTimelyInsight()
        }
        edit.apply()
    }

    fun lastShownAt(context: Context): Long? =
        prefs(context).getLong(KEY_LAST_SHOWN_AT, -1L).takeIf { it >= 0L }

    fun lastShownByKind(context: Context): Map<TimelyInsightKind, Long> {
        val p = prefs(context)
        return TimelyInsightKind.entries.mapNotNull { kind ->
            p.getLong(KEY_KIND_PREFIX + kind.name, -1L).takeIf { it >= 0L }?.let { kind to it }
        }.toMap()
    }

    /** Returns the active home-screen insight card if enabled and within 24h, clearing expired state. */
    fun activeCard(context: Context, now: Long = System.currentTimeMillis()): TimelyInsight? {
        if (!enabled(context)) return null
        val p = prefs(context)
        val kindName = p.getString(KEY_ACTIVE_KIND, null) ?: return null
        val kind = TimelyInsightKind.entries.firstOrNull { it.name == kindName }
        val severityName = p.getString(KEY_ACTIVE_SEVERITY, null)
        val severity = WeeklyReport.IssueSeverity.entries.firstOrNull { it.name == severityName }
        val title = p.getString(KEY_ACTIVE_TITLE, null)
        val detail = p.getString(KEY_ACTIVE_DETAIL, null)
        val suggestion = p.getString(KEY_ACTIVE_SUGGESTION, null)
        val detectedAt = p.getLong(KEY_ACTIVE_AT, -1L)
        if (kind == null || severity == null || title == null || detail == null || detectedAt < 0L) {
            clearActiveCard(context)
            return null
        }
        val insight = TimelyInsight(kind, severity, title, detail, suggestion, detectedAt)
        if (!TimelyInsights.isActiveCard(insight, now)) {
            clearActiveCard(context)
            return null
        }
        return insight
    }

    fun recordShown(context: Context, insight: TimelyInsight) {
        prefs(context).edit()
            .putLong(KEY_LAST_SHOWN_AT, insight.detectedAt)
            .putLong(KEY_KIND_PREFIX + insight.kind.name, insight.detectedAt)
            .putString(KEY_ACTIVE_KIND, insight.kind.name)
            .putString(KEY_ACTIVE_SEVERITY, insight.severity.name)
            .putString(KEY_ACTIVE_TITLE, insight.title)
            .putString(KEY_ACTIVE_DETAIL, insight.detail)
            .putString(KEY_ACTIVE_SUGGESTION, insight.suggestion)
            .putLong(KEY_ACTIVE_AT, insight.detectedAt)
            .apply()
    }

    /** Dismisses the active home-screen card and cancels its notification without disabling future insights. */
    fun dismiss(context: Context) {
        clearActiveCard(context)
        StatusNotifier(context).cancelTimelyInsight()
    }

    /** Suspends timely insights in Follower mode without changing the user's saved opt-out preference. */
    fun suspend(context: Context) {
        clearActiveCard(context)
        StatusNotifier(context).cancelTimelyInsight()
    }

    private fun clearActiveCard(context: Context) {
        prefs(context).edit().also(::clearActiveFields).apply()
    }

    private fun clearActiveFields(edit: android.content.SharedPreferences.Editor) {
        edit.remove(KEY_ACTIVE_KIND)
            .remove(KEY_ACTIVE_SEVERITY)
            .remove(KEY_ACTIVE_TITLE)
            .remove(KEY_ACTIVE_DETAIL)
            .remove(KEY_ACTIVE_SUGGESTION)
            .remove(KEY_ACTIVE_AT)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Handles the Dismiss action button on a timely insight notification. */
class TimelyInsightDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TimelyInsightsStore.ACTION_DISMISS) return
        RangemoLog.event("insights: dismissed from notification")
        context.repository.dismissActiveInsight()
    }
}
