package app.steadmo.core

import org.junit.Assert.assertEquals
import org.junit.Test

class GraphMarkersTest {
    private val min = 60_000L
    private val now = 10 * 60 * min

    @Test fun `selects bolus, meal, boost, ease-off, treated, and changed inside window and excludes alerts`() {
        val events = listOf(
            // Outside 3h window
            HistoryEvent(now - 200 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 30.0, bolusUnits = 2.0),
            // Non-therapy events excluded from chart lines
            HistoryEvent(now - 90 * min, EventType.LOW),
            HistoryEvent(now - 85 * min, EventType.AUTO_MODE_CHANGED, detail = "On"),
            HistoryEvent(now - 80 * min, EventType.BOOST_ENDED, EventSource.CAMAPS, detail = "Expired"),
            HistoryEvent(now - 75 * min, EventType.FOLLOWER_ESCALATION, EventSource.FOLLOWER),
            // Therapy events included
            HistoryEvent(now - 120 * min, EventType.MEAL_TAPPED, carbsGrams = 40.0),
            HistoryEvent(now - 95 * min, EventType.MEAL_TAPPED),
            HistoryEvent(now - 60 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 45.0, bolusUnits = 3.6),
            HistoryEvent(now - 45 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, bolusUnits = 1.5),
            HistoryEvent(now - 30 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 20 * min, EventType.EASE_OFF_TAPPED),
            HistoryEvent(now - 10 * min, EventType.CHANGED),
        )
        val markers = GraphMarkers.forWindow(
            events = events,
            treatments = listOf(now - 15 * min),
            now = now,
        )
        assertEquals(
            listOf(
                GraphMarker(now - 120 * min, GraphMarkerKind.BOLUS, "40g"),
                GraphMarker(now - 95 * min, GraphMarkerKind.BOLUS, "Meal"),
                GraphMarker(now - 60 * min, GraphMarkerKind.BOLUS, "3.6U·45g"),
                GraphMarker(now - 45 * min, GraphMarkerKind.BOLUS, "1.5U"),
                GraphMarker(now - 30 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 20 * min, GraphMarkerKind.EASE_OFF, "Ease-off"),
                GraphMarker(now - 15 * min, GraphMarkerKind.TREATED, "Treated"),
                GraphMarker(now - 10 * min, GraphMarkerKind.CHANGED, "Changed"),
            ),
            markers,
        )
    }

    @Test fun `collapses taps into confirmed CamAPS FX events and deduplicates treated and bursts`() {
        val events = listOf(
            // Meal tap followed 1 min later by confirmed bolus -> only confirmed bolus shown.
            HistoryEvent(now - 61 * min, EventType.MEAL_TAPPED, carbsGrams = 45.0),
            HistoryEvent(now - 60 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 42.0, bolusUnits = 3.4),
            // Boost tap followed 1 min later by Boost started -> only one Boost marker.
            HistoryEvent(now - 41 * min, EventType.BOOST_TAPPED),
            HistoryEvent(now - 40 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            // Ease-off tap followed 1 min later by Ease-off started -> only one Ease-off marker.
            HistoryEvent(now - 31 * min, EventType.EASE_OFF_TAPPED),
            HistoryEvent(now - 30 * min, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
            // Repeated Boost taps within 5 min collapse to latest.
            HistoryEvent(now - 22 * min, EventType.BOOST_TAPPED),
            HistoryEvent(now - 20 * min, EventType.BOOST_TAPPED),
            // TREATED event + treatments list at same time collapse via 15-min Treatment.marks.
            HistoryEvent(now - 10 * min, EventType.TREATED),
            // Carbs-only or empty-amount BOLUS_DELIVERED labels cleanly.
            HistoryEvent(now - 5 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, carbsGrams = 20.0),
            HistoryEvent(now - 2 * min, EventType.BOLUS_DELIVERED, EventSource.CAMAPS),
        )
        val markers = GraphMarkers.forWindow(
            events = events,
            treatments = listOf(now - 10 * min, now - 8 * min),
            now = now,
        )
        assertEquals(
            listOf(
                GraphMarker(now - 60 * min, GraphMarkerKind.BOLUS, "3.4U·42g"),
                GraphMarker(now - 40 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 30 * min, GraphMarkerKind.EASE_OFF, "Ease-off"),
                GraphMarker(now - 20 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 10 * min, GraphMarkerKind.TREATED, "Treated"),
                GraphMarker(now - 5 * min, GraphMarkerKind.BOLUS, "20g"),
                GraphMarker(now - 2 * min, GraphMarkerKind.BOLUS, "Bolus"),
            ),
            markers,
        )
    }

    @Test fun `tolerates slight positive clock skew between primary and follower but drops far-future events`() {
        val events = listOf(
            HistoryEvent(now + 15_000L, EventType.BOLUS_DELIVERED, EventSource.CAMAPS, bolusUnits = 2.0),
            HistoryEvent(now + 5 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
        )
        assertEquals(
            listOf(GraphMarker(now + 15_000L, GraphMarkerKind.BOLUS, "2U")),
            GraphMarkers.forWindow(events, now = now),
        )
    }

    @Test fun `matches Boost and Ease-off taps against uncollapsed confirmations and preserves original start on extension`() {
        val events = listOf(
            // Boost tapped at -60m, confirmed at -56m, extended at -52m -> single Boost at -56m.
            HistoryEvent(now - 60 * min, EventType.BOOST_TAPPED),
            HistoryEvent(now - 56 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 52 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            // Ease-off tapped at -30m, confirmed at -26m, extended at -22m -> single Ease-off at -26m.
            HistoryEvent(now - 30 * min, EventType.EASE_OFF_TAPPED),
            HistoryEvent(now - 26 * min, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 22 * min, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
        )
        assertEquals(
            listOf(
                GraphMarker(now - 56 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 26 * min, GraphMarkerKind.EASE_OFF, "Ease-off"),
            ),
            GraphMarkers.forWindow(events, now = now),
        )
    }

    @Test fun `preserves confirmed mode restarts separated by ended events or intervening mode switches`() {
        val events = listOf(
            // Boost started, cancelled, and restarted within 5 min -> both starts kept.
            HistoryEvent(now - 60 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 58 * min, EventType.BOOST_ENDED, EventSource.CAMAPS, detail = "Cancelled"),
            HistoryEvent(now - 57 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            // Ease-off started, switched to Boost, switched back to Ease-off within 5 min -> all kept.
            HistoryEvent(now - 30 * min, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 28 * min, EventType.BOOST_STARTED, EventSource.CAMAPS),
            HistoryEvent(now - 26 * min, EventType.EASE_OFF_STARTED, EventSource.CAMAPS),
        )
        assertEquals(
            listOf(
                GraphMarker(now - 60 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 57 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 30 * min, GraphMarkerKind.EASE_OFF, "Ease-off"),
                GraphMarker(now - 28 * min, GraphMarkerKind.BOOST, "Boost"),
                GraphMarker(now - 26 * min, GraphMarkerKind.EASE_OFF, "Ease-off"),
            ),
            GraphMarkers.forWindow(events, now = now),
        )
    }
}
