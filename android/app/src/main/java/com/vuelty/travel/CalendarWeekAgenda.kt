package com.vuelty.travel

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun CalendarWeekAgenda(
    dates: List<LocalDate>,
    selectedDay: LocalDate,
    events: List<Event>,
    locale: Locale,
    modifier: Modifier = Modifier,
    arrivals: Map<LocalDate, List<Pair<Event, TravelEndpoint>>>?,
    onOpenDay: (LocalDate) -> Unit,
    onEvent: (Event) -> Unit,
    onArrival: (Event, LocalDate) -> Unit,
    stays: List<Stay>,
    onPage: (Long) -> Unit,
    overnight: PlannedOvernightOccupancy? = null,
    revision: Long = -1L, pagerOwnsSwipe: Boolean = false,
) {
    val byDate = remember(dates, events) {
        events.filter { it.date in dates }.groupBy { it.date }
            .mapValues { (_, dayEvents) -> dayEvents.sortedWith(compareBy(Event::start, Event::id)) }
    }
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    LazyColumn(modifier.fillMaxWidth().testTag("calendar-week-agenda")
        .then(if (pagerOwnsSwipe) Modifier else Modifier.calendarBodyPaging(onPage)).padding(horizontal = 10.dp)) {
        if (arrivals == null) {
            item(key = "arrivals-loading") {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("calendar-week-arrivals-loading"))
            }
        }
        for (date in dates) {
            item(key = "day:$date") {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TextButton(
                    onClick = { onOpenDay(date) },
                    modifier = Modifier.testTag("calendar-week-day-$date").semantics { selected = date == selectedDay },
                ) {
                    Text(
                        date.format(format),
                        style = if (date == selectedDay) MaterialTheme.typography.titleSmall
                        else MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            val entries = byDate[date].orEmpty()
            val incoming = arrivals?.get(date).orEmpty()
            val continuations = events.mapNotNull { event ->
                overnight?.continuationOn(event.id, date, revision)?.let { event to it }
            }
            val nightlyStays = stays.filter { date >= it.checkIn && date < it.checkOut }
            for (stay in nightlyStays) {
                item(key = "stay:$date:${stay.id}") {
                    Text(
                        stringResource(R.string.calendar_week_stay, stay.name),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            .testTag("calendar-week-stay-$date-${stay.id}"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (entries.isEmpty() && incoming.isEmpty() && continuations.isEmpty() &&
                nightlyStays.isEmpty() && arrivals != null
            ) {
                item(key = "empty:$date") {
                    Text(
                        stringResource(R.string.calendar_week_no_events),
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            for ((event, continuation) in continuations) {
                item(key = "overnight:$date:${event.id}") {
                    val end = if (continuation.endExclusive.toLocalDate() == date) {
                        continuation.endExclusive.toLocalTime().toString()
                    } else {
                        "24:00"
                    }
                    TextButton(
                        onClick = { onEvent(event) },
                        modifier = Modifier.testTag("week-overnight-$date-${event.id}"),
                    ) {
                        Text(stringResource(overnightContinuationLabel(locale), event.title,
                            continuation.start.toLocalTime().toString(), end))
                    }
                }
            }
            for ((event, arrival) in incoming) {
                item(key = "arrival:${event.id}") {
                    TextButton(
                        modifier = Modifier.testTag("calendar-week-arrival-${event.id}"),
                        onClick = { onArrival(event, date) },
                    ) {
                        Text(stringResource(R.string.calendar_assistant_route_arrival_entry,
                            event.title, arrival.localTime.toLocalTime().toString(), arrival.zone.id))
                    }
                }
            }
            for (event in entries) {
                item(key = "event:${event.id}") {
                    EventCard(event, Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 64.dp)) {
                        onEvent(event)
                    }
                }
            }
        }
    }
}
