package app.rangemo.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.updateAll
import app.rangemo.GlucoseState
import app.rangemo.RangemoApp
import app.rangemo.core.RangemoLog
import app.rangemo.repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RangemoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = RangemoWidget()
}

/**
 * Keeps placed widgets current: redrawn on each new reading, and once more
 * when that reading goes stale via an idle-allowed alarm, so an old value
 * greys out on time even during Doze (SPEC.md §4.5, §4.17).
 */
object WidgetUpdates {
    private val _ticks = MutableStateFlow(0L)

    /** Incremented on every refresh so a live Glance session recomposes even when [GlucoseState] hasn't changed. */
    internal val ticks: StateFlow<Long> = _ticks

    /** Nudges any live Glance composition to re-read non-flow state (disclaimer acceptance, clock). */
    internal fun bump() {
        _ticks.update { it + 1 }
    }

    suspend fun onState(context: Context, state: GlucoseState, now: Long = System.currentTimeMillis()) {
        bump()
        val ids = try {
            GlanceAppWidgetManager(context).getGlanceIds(RangemoWidget::class.java)
        } catch (e: Exception) {
            RangemoLog.failure(e, "widget: couldn't list placed widgets")
            return
        }
        if (ids.isEmpty()) return
        RangemoWidget().updateAll(context)
        scheduleStale(context, state, now)
        RangemoLog.verbose("widget: %s updated", ids.size)
    }

    /**
     * When the widget next needs redrawing because something on it went
     * stale: the reading or the Auto mode report, whichever expires first
     * after [now]. The redraw re-arms for the other ([WidgetStaleReceiver]).
     */
    fun nextStaleRedraw(state: GlucoseState, now: Long): Long? =
        (listOfNotNull(state.latest?.timeMillis, state.statusTime)
            .map { it + WidgetModel.STALE_MILLIS + 5_000 } +
            listOfNotNull(state.activeMode?.endsAtMillis?.let { it + 5_000 }))
            .filter { it > now }
            .minOrNull()

    /**
     * Schedules an alarm once the next thing on the widget goes stale. Uses a
     * non-AllowWhileIdle RTC alarm so it never consumes the app's Doze
     * allow-while-idle quota needed by [app.rangemo.SignalWatch] (the screen is
     * off during Doze, and SignalWatch also refreshes widgets at 15 minutes).
     */
    fun scheduleStale(context: Context, state: GlucoseState, now: Long = System.currentTimeMillis()) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val at = nextStaleRedraw(state, now)
        if (at == null) {
            alarms.cancel(pending(context))
            return
        }
        val op = pending(context)
        if (alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExact(AlarmManager.RTC, at, op)
                RangemoLog.verbose("widget: exact stale redraw at %s", at)
                return
            } catch (e: SecurityException) {
                RangemoLog.failure(e, "widget: exact alarms revoked; setting an inexact stale redraw")
            }
        }
        alarms.set(AlarmManager.RTC, at, op)
        RangemoLog.verbose("widget: stale redraw at %s", at)
    }

    /** Redraws placed widgets and re-arms for whatever expires next (reading, Auto mode or Boost/Ease-off). */
    suspend fun redrawStale(context: Context) {
        RangemoLog.event("widget: something went stale; redrawing")
        context.repository.pruneActiveMode(redrawStatus = true)
        bump()
        RangemoWidget().updateAll(context)
        scheduleStale(context, context.repository.state.value)
    }

    internal fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, WidgetStaleReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** The alarm [WidgetUpdates.scheduleStale] sets so stale values grey out during Doze. */
class WidgetStaleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val scope = (context.applicationContext as? RangemoApp)?.appScope ?: CoroutineScope(Dispatchers.Default)
        scope.launch {
            try {
                WidgetUpdates.redrawStale(context.applicationContext)
            } catch (e: Exception) {
                RangemoLog.failure(e, "widget: stale redraw failed")
            } finally {
                result?.finish()
            }
        }
    }
}
