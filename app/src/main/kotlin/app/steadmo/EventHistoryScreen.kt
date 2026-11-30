package app.steadmo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.steadmo.core.EventCategory
import app.steadmo.core.EventLog
import app.steadmo.core.EventSource
import app.steadmo.core.EventType
import app.steadmo.core.GlucoseUnit
import app.steadmo.core.HistoryEvent
import app.steadmo.core.Reading
import app.steadmo.core.reading
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Reverse-chronological event history on Primary and Follower with CSV export (`SPEC.md` §4.21). */
@Composable
fun EventHistoryScreen(
    events: List<HistoryEvent>,
    readings: List<Reading>,
    unit: GlucoseUnit,
    followerMode: Boolean = false,
    followingName: String? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    now: Long = System.currentTimeMillis(),
    onSaveCsv: () -> Unit = {},
    onShareCsv: () -> Unit = {},
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var selectedCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedCategory = selectedCategoryName?.let { name -> EventCategory.entries.firstOrNull { it.name == name } }

    val filtered = remember(events, selectedCategory) {
        events
            .asSequence()
            .filter { selectedCategory == null || it.type.category == selectedCategory }
            .sortedByDescending { it.timeMillis }
            .toList()
    }
    val today = remember(now, zone) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
    val grouped = remember(filtered, zone) {
        filtered.groupBy { Instant.ofEpochMilli(it.timeMillis).atZone(zone).toLocalDate() }
    }
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm", Locale.US) }
    val dateFmt = remember { DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US) }
    val yearDateFmt = remember { DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US) }
    val hasExportableData = readings.isNotEmpty() || events.isNotEmpty()
    val title = if (followerMode && !followingName.isNullOrBlank()) {
        "$followingName's events"
    } else {
        "Event history"
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.safeDrawingPadding().fillMaxSize()) {
            SteadmoAppBar(title = title, onBack = onBack)

            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val readingWord = if (readings.size == 1) "reading" else "readings"
                        val eventWord = if (events.size == 1) "event" else "events"
                        Text(
                            "${readings.size} $readingWord · ${events.size} $eventWord · last 90 days",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(onClick = onSaveCsv, enabled = hasExportableData) {
                                Text("Save CSV")
                            }
                            OutlinedButton(onClick = onShareCsv, enabled = hasExportableData) {
                                Text("Share CSV")
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = selectedCategory == null,
                                onClick = { selectedCategoryName = null },
                                label = { Text("All") },
                            )
                            EventCategory.entries.forEach { category ->
                                FilterChip(
                                    selected = selectedCategory == category,
                                    onClick = {
                                        selectedCategoryName = if (selectedCategory == category) null else category.name
                                    },
                                    label = { Text(category.label) },
                                )
                            }
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    if (events.isEmpty()) "No events recorded yet" else "No ${selectedCategory?.label?.lowercase(Locale.US)} events yet",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    if (followerMode) {
                                        "Synced alerts, actions, loop changes, and local follower alerts will appear here."
                                    } else {
                                        "Alerts, actions, Auto mode changes, and Boost/Ease-off or bolus events will appear here."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    grouped.forEach { (date, dayEvents) ->
                        item(key = "day-$date") {
                            Text(
                                text = formatDayHeader(date, today, dateFmt, yearDateFmt),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
                            )
                        }
                        item(key = "card-$date") {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column {
                                    dayEvents.forEachIndexed { index, event ->
                                        val timeText = Instant.ofEpochMilli(event.timeMillis).atZone(zone).format(timeFmt)
                                        val nearest = EventLog.nearestReading(event.timeMillis, readings)
                                        EventRow(
                                            event = event,
                                            timeText = timeText,
                                            nearest = nearest,
                                            unit = unit,
                                            followerMode = followerMode,
                                        )
                                        if (index < dayEvents.lastIndex) {
                                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "footer") {
                    Text(
                        "CSV includes all stored readings and events in chronological order for analysis.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EventRow(
    event: HistoryEvent,
    timeText: String,
    nearest: Reading?,
    unit: GlucoseUnit,
    followerMode: Boolean,
) {
    val accent = eventAccentColor(event.type)
    val subtitle = event.subtitle()
    val sourceTag = when {
        event.source == EventSource.CAMAPS -> "CamAPS FX"
        followerMode && event.source == EventSource.FOLLOWER -> "This phone"
        else -> null
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = timeText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = event.type.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = accent,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (sourceTag != null) {
                Text(
                    text = sourceTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (nearest != null) {
            Text(
                text = "${unit.reading(nearest)} ${unit.label}",
                style = MaterialTheme.typography.labelLarge,
                color = rangeColor(nearest.mmol),
            )
        }
    }
}

@Composable
private fun eventAccentColor(type: EventType): Color = when (type) {
    EventType.URGENT_LOW, EventType.LOW, EventType.LOW_SOON, EventType.FALLING_FAST,
    EventType.HELP, EventType.FOLLOWER_ESCALATION -> LowColor
    EventType.VERY_HIGH, EventType.STUCK_HIGH, EventType.HIGH_SOON, EventType.RISING_FAST,
    EventType.SIGNAL_LOSS -> HighColor
    EventType.BACK_IN_RANGE -> InRangeColor
    else -> MaterialTheme.colorScheme.onSurface
}

private fun formatDayHeader(
    date: LocalDate,
    today: LocalDate,
    dateFmt: DateTimeFormatter,
    yearDateFmt: DateTimeFormatter,
): String = when (date) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> if (date.year == today.year) date.format(dateFmt) else date.format(yearDateFmt)
}
