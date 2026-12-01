package app.rangemo.widget

import androidx.annotation.DrawableRes
import app.rangemo.GlucoseState
import app.rangemo.drawable
import app.rangemo.core.GlucoseUnit
import app.rangemo.core.HistoryEvent
import app.rangemo.core.MealPresets
import app.rangemo.core.rate
import app.rangemo.core.reading
import app.rangemo.core.Reading
import app.rangemo.core.RangeSide
import app.rangemo.core.side
import java.text.DateFormat
import java.util.Date

/** What the home screen widget shows, worked out from the app's state (SPEC.md §4.5). */
sealed interface WidgetModel {
    /** The disclaimer hasn't been accepted: the widget only offers to open the app. */
    data object NeedsDisclaimer : WidgetModel

    /** No reading from CamAPS FX yet. */
    data object Waiting : WidgetModel

    /** Follower mode waiting for the first snapshot from the relay. */
    data class WaitingFollower(val personName: String? = null) : WidgetModel

    data class Showing(
        val value: String,
        @param:DrawableRes val arrow: Int,
        val arrowLabel: String,
        val side: RangeSide,
        /** Older than [STALE_MILLIS]: greyed out, like the app. */
        val stale: Boolean,
        /** When the reading was taken, e.g. "18:42". */
        val time: String,
        val rate: String?,
        /** e.g. "Auto mode on", or "Auto mode on at 18:20" once that report is stale. */
        val autoMode: String?,
        /** e.g. "Boost until 15:30", when active on CamAPS FX's home screen. */
        val activeMode: String? = null,
        val readings: List<Reading>,
        val unit: GlucoseUnit = GlucoseUnit.MMOL,
        val treatments: List<Long> = emptyList(),
        val events: List<HistoryEvent> = emptyList(),
        /** Read-only Follower mode: never shows CamAPS FX action buttons. */
        val readOnly: Boolean = false,
        val personName: String? = null,
        /** Configured meal bolus presets (grams) shown on full-size widgets. */
        val mealPresets: List<Int> = MealPresets.DEFAULT_GRAMS,
    ) : WidgetModel

    companion object {
        const val STALE_MILLIS = 10 * 60_000L

        fun of(
            state: GlucoseState,
            disclaimerAccepted: Boolean,
            now: Long,
            timeFormat: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT),
        ): WidgetModel {
            if (!disclaimerAccepted) return NeedsDisclaimer
            val latest = state.latest ?: return if (state.followerMode) {
                WaitingFollower(state.followingName)
            } else {
                Waiting
            }
            val trend = state.trend
            return Showing(
                value = state.unit.reading(latest),
                arrow = trend?.arrow.drawable(),
                arrowLabel = trend?.arrow?.label ?: "No trend yet",
                side = latest.side(),
                stale = now - latest.timeMillis > STALE_MILLIS,
                time = timeFormat.format(Date(latest.timeMillis)),
                rate = trend?.let { "${state.unit.rate(it.mmolPerMinute)}/min" },
                autoMode = state.status?.autoMode?.let { mode ->
                    val at = state.statusTime ?: latest.timeMillis
                    // An old report must not look like the loop is still running.
                    if (now - at > STALE_MILLIS) "Auto mode ${mode.lowercase()} at ${timeFormat.format(Date(at))}"
                    else "Auto mode ${mode.lowercase()}"
                },
                activeMode = state.activeMode?.takeIf { it.isActive(now) }?.let {
                    it.untilText(timeFormat.format(Date(it.endsAtMillis)))
                },
                readings = state.readings,
                unit = state.unit,
                treatments = state.treatments,
                events = state.events,
                readOnly = state.followerMode,
                personName = state.followingName,
                mealPresets = state.mealPresets.normalized().grams,
            )
        }
    }
}
