package com.vuelty.travel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hotel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import kotlin.math.abs

@Composable
internal fun CalendarMonthOverview(
    weeks: List<List<LocalDate?>>,
    day: LocalDate,
    events: List<Event>,
    stays: List<Stay>,
    labels: CalendarDisplayDates,
    modifier: Modifier = Modifier,
    onPage: (Long) -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val eventsPerDay = remember(events) { events.groupingBy(Event::date).eachCount() }
    val dayHeaders = remember(labels.locale) {
        val first = WeekFields.of(labels.locale).firstDayOfWeek
        (0L..6L).map { first.plus(it).getDisplayName(TextStyle.NARROW_STANDALONE, labels.locale) }
    }
    Column(
        modifier.fillMaxWidth().testTag("calendar-month-overview")
            .calendarBodyPaging(onPage)
            .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            dayHeaders.forEach { heading ->
                Box(Modifier.weight(1f).padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    Text(heading, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        weeks.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { date ->
                    if (date == null) {
                        Box(Modifier.weight(1f).heightIn(min = 48.dp))
                    } else {
                        CalendarMonthDay(
                            date, day, eventsPerDay[date] ?: 0,
                            stays.any { date >= it.checkIn && date < it.checkOut },
                            labels, Modifier.weight(1f), onSelect,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarMonthDay(
    date: LocalDate,
    selectedDay: LocalDate,
    count: Int,
    hasStay: Boolean,
    labels: CalendarDisplayDates,
    modifier: Modifier,
    onSelect: (LocalDate) -> Unit,
    enabled: Boolean = true,
) {
    val active = enabled && date == selectedDay
    val countLabel = pluralStringResource(R.plurals.calendar_month_events, count, count)
    val fullLabel = if (hasStay) {
        stringResource(R.string.calendar_month_day_with_stay, labels.fullDate(date), countLabel)
    } else {
        "${labels.fullDate(date)}, $countLabel"
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier.heightIn(min = 48.dp).testTag("calendar-month-day-$date")
            .semantics {
                contentDescription = fullLabel
                selected = active
            }
            .clickable(enabled = enabled, role = Role.Button) { onSelect(date) },
        shape = MaterialTheme.shapes.small,
        color = if (active) scheme.primaryContainer else if (enabled) scheme.surfaceVariant
            else scheme.surfaceVariant.copy(alpha = 0.40f),
        contentColor = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 5.dp)) {
            Text(labels.dayNumber(date), style = MaterialTheme.typography.labelLarge)
            if (count > 0 || hasStay) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (hasStay) Icon(Icons.Default.Hotel, null, Modifier.size(12.dp))
                    if (count > 0) {
                        Text(
                            NumberFormat.getIntegerInstance(labels.locale).format(count),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/** Compact exact selected range or grouped long-range calendar, independent of hourly zoom. */
@Composable
internal fun CalendarRangeOverview(
    start: LocalDate,
    end: LocalDate,
    selectedDay: LocalDate,
    editableDates: ClosedRange<LocalDate>,
    events: List<Event>,
    stays: List<Stay>,
    labels: CalendarDisplayDates,
    multiMonth: Boolean,
    modifier: Modifier = Modifier,
    onPage: (Long) -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val eventsPerDay = remember(events) { events.groupingBy(Event::date).eachCount() }
    val sections = remember(start, end, multiMonth) {
        if (multiMonth) calendarRangeMonthSections(start, end) else listOf(start to end)
    }
    val weekdayLabels = remember(labels.locale) {
        val first = WeekFields.of(labels.locale).firstDayOfWeek
        (0L..6L).map { first.plus(it).getDisplayName(TextStyle.NARROW_STANDALONE, labels.locale) }
    }
    val monthFormat = remember(labels.locale) { DateTimeFormatter.ofPattern("LLLL uuuu", labels.locale) }
    // A new range/presentation starts at its first section. Reusing the compact
    // weekday anchor in multi-month mode would hide the newly inserted heading.
    // Same-range recomposition and configuration recreation retain their scroll.
    val rangeScroll = key(start, end, multiMonth) { rememberLazyListState() }
    LazyColumn(modifier.fillMaxWidth().testTag(if (multiMonth) "calendar-range-long" else "calendar-range-compact")
        .calendarBodyPaging(onPage).padding(horizontal = 8.dp), state = rangeScroll,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        sections.forEach { (first, last) ->
            if (multiMonth) item(key = "month:$first") {
                Text(first.format(monthFormat), modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                    .testTag("calendar-range-month-$first"), style = MaterialTheme.typography.titleMedium)
            }
            item(key = "weekdays:$first") {
                Row(Modifier.fillMaxWidth()) {
                    weekdayLabels.forEach { name ->
                        Box(Modifier.weight(1f).padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(name, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            calendarRangeRows(first, last, labels.locale).forEachIndexed { index, week ->
                item(key = "range:$first:$index") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        week.forEach { date ->
                            if (date == null) Box(Modifier.weight(1f).heightIn(min = 48.dp))
                            else {
                                val enabled = date in editableDates
                                CalendarMonthDay(date, selectedDay, if (enabled) eventsPerDay[date] ?: 0 else 0,
                                    enabled && stays.any { date >= it.checkIn && date < it.checkOut }, labels,
                                    Modifier.weight(1f), onSelect, enabled = enabled)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Horizontal paging shares the same date bounds as the header arrows. */
internal fun Modifier.calendarBodyPaging(onPage: (Long) -> Unit): Modifier = composed {
    val currentPage = rememberUpdatedState(onPage)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    this.pointerInput(rtl) {
        var distance = 0f
        val threshold = 56.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onDragEnd = {
                if (abs(distance) >= threshold) {
                    currentPage.value(if ((distance < 0f) != rtl) 1L else -1L)
                }
            },
        ) { change, amount ->
            change.consume()
            distance += amount
        }
    }
}
