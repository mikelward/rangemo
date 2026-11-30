package app.steadmo.core

/** Therapy or treatment event drawn as a vertical marker line on the 3-hour glucose chart. */
enum class GraphMarkerKind {
    BOLUS,
    BOOST,
    EASE_OFF,
    TREATED,
    CHANGED,
}

/** One deduplicated event marker positioned on the glucose chart. */
data class GraphMarker(
    val timeMillis: Long,
    val kind: GraphMarkerKind,
    val label: String,
)

/**
 * Selects and deduplicates therapy/treatment events for the 3-hour glucose chart on
 * both Primary and Follower (`SPEC.md` §4.10, §4.21).
 *
 * Collapses Steadmo button taps (`MEAL_TAPPED`, `BOOST_TAPPED`, `EASE_OFF_TAPPED`) into
 * their confirmed CamAPS FX events (`BOLUS_DELIVERED`, `BOOST_STARTED`, `EASE_OFF_STARTED`)
 * within [COLLAPSE_WINDOW_MILLIS] so a single action draws one clean line instead of two.
 */
object GraphMarkers {
    const val DEFAULT_WINDOW_MILLIS = 3 * 60 * 60_000L
    const val COLLAPSE_WINDOW_MILLIS = 5 * 60_000L
    private const val BACKWARD_SKEW_MILLIS = 60_000L

    fun forWindow(
        events: List<HistoryEvent>,
        treatments: List<Long> = emptyList(),
        now: Long,
        windowMillis: Long = DEFAULT_WINDOW_MILLIS,
    ): List<GraphMarker> {
        val windowStart = now - windowMillis
        val lookbackStart = windowStart - COLLAPSE_WINDOW_MILLIS
        val upperBound = now + BACKWARD_SKEW_MILLIS
        val recent = events
            .filter { it.timeMillis in lookbackStart..upperBound }
            .sortedBy { it.timeMillis }

        val out = mutableListOf<GraphMarker>()

        // 1. Bolus / Meal (collapse prefill Meal taps into confirmed CamAPS FX boluses within 5 min).
        val boluses = recent.filter { it.type == EventType.BOLUS_DELIVERED }
        val mealTaps = collapseBursts(
            recent.filter { it.type == EventType.MEAL_TAPPED }
                .filterNot { tap ->
                    boluses.any { b -> b.timeMillis in (tap.timeMillis - BACKWARD_SKEW_MILLIS)..(tap.timeMillis + COLLAPSE_WINDOW_MILLIS) }
                },
        )
        for (b in boluses) {
            out += GraphMarker(b.timeMillis, GraphMarkerKind.BOLUS, bolusLabel(b))
        }
        for (m in mealTaps) {
            out += GraphMarker(m.timeMillis, GraphMarkerKind.BOLUS, mealTapLabel(m))
        }

        // 2. Boost (match taps against uncollapsed starts; collapse uninterrupted extensions into original start).
        val rawBoostStarted = recent.filter { it.type == EventType.BOOST_STARTED }
        val boostTaps = collapseBursts(
            recent.filter { it.type == EventType.BOOST_TAPPED }
                .filterNot { tap ->
                    rawBoostStarted.any { s -> s.timeMillis in (tap.timeMillis - BACKWARD_SKEW_MILLIS)..(tap.timeMillis + COLLAPSE_WINDOW_MILLIS) }
                },
        )
        val boostStarted = collapseConfirmedModeStarts(
            recent,
            startType = EventType.BOOST_STARTED,
            boundaryTypes = setOf(EventType.BOOST_ENDED, EventType.EASE_OFF_STARTED),
        )
        (boostStarted + boostTaps).forEach { e ->
            out += GraphMarker(e.timeMillis, GraphMarkerKind.BOOST, "Boost")
        }

        // 3. Ease-off (match taps against uncollapsed starts; collapse uninterrupted extensions into original start).
        val rawEaseStarted = recent.filter { it.type == EventType.EASE_OFF_STARTED }
        val easeTaps = collapseBursts(
            recent.filter { it.type == EventType.EASE_OFF_TAPPED }
                .filterNot { tap ->
                    rawEaseStarted.any { s -> s.timeMillis in (tap.timeMillis - BACKWARD_SKEW_MILLIS)..(tap.timeMillis + COLLAPSE_WINDOW_MILLIS) }
                },
        )
        val easeStarted = collapseConfirmedModeStarts(
            recent,
            startType = EventType.EASE_OFF_STARTED,
            boundaryTypes = setOf(EventType.EASE_OFF_ENDED, EventType.BOOST_STARTED),
        )
        (easeStarted + easeTaps).forEach { e ->
            out += GraphMarker(e.timeMillis, GraphMarkerKind.EASE_OFF, "Ease-off")
        }

        // 4. Treated (combines TREATED events and legacy treatments list via 15-minute burst rule).
        val treatedTimes = events.asSequence()
            .filter { it.type == EventType.TREATED }
            .map { it.timeMillis }
            .plus(treatments)
            .toList()
        Treatment.marks(treatedTimes).forEach { t ->
            out += GraphMarker(t, GraphMarkerKind.TREATED, "Treated")
        }

        // 5. Infusion set / site changed.
        collapseBursts(recent.filter { it.type == EventType.CHANGED }).forEach { e ->
            out += GraphMarker(e.timeMillis, GraphMarkerKind.CHANGED, "Changed")
        }

        return out
            .filter { it.timeMillis in windowStart..upperBound }
            .sortedWith(compareBy<GraphMarker>({ it.timeMillis }, { it.kind.ordinal }))
    }

    /**
     * Collapses repeated confirmed mode-start observations (e.g. extending Boost within 5 min)
     * into the session's original start, while splitting whenever the mode ended or switched.
     */
    private fun collapseConfirmedModeStarts(
        recent: List<HistoryEvent>,
        startType: EventType,
        boundaryTypes: Set<EventType>,
    ): List<HistoryEvent> {
        val kept = mutableListOf<HistoryEvent>()
        var lastSeenTime: Long? = null
        for (e in recent) {
            when {
                e.type == startType -> {
                    if (lastSeenTime == null || e.timeMillis - lastSeenTime > COLLAPSE_WINDOW_MILLIS) {
                        kept += e
                    }
                    lastSeenTime = e.timeMillis
                }
                e.type in boundaryTypes -> lastSeenTime = null
            }
        }
        return kept
    }

    private fun collapseBursts(sorted: List<HistoryEvent>): List<HistoryEvent> {
        val kept = mutableListOf<HistoryEvent>()
        var lastSeenTime: Long? = null
        for (e in sorted) {
            if (lastSeenTime != null && e.timeMillis - lastSeenTime <= COLLAPSE_WINDOW_MILLIS) {
                kept[kept.lastIndex] = e
            } else {
                kept += e
            }
            lastSeenTime = e.timeMillis
        }
        return kept
    }

    private fun bolusLabel(event: HistoryEvent): String {
        val units = event.bolusUnits?.let { "${HistoryEvent.formatAmount(it)}U" }
        val carbs = event.carbsGrams?.let { "${HistoryEvent.formatAmount(it)}g" }
        return listOfNotNull(units, carbs).joinToString("·").ifEmpty { "Bolus" }
    }

    private fun mealTapLabel(event: HistoryEvent): String =
        event.carbsGrams?.let { "${HistoryEvent.formatAmount(it)}g" } ?: "Meal"
}
