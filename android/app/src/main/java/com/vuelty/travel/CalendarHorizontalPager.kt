package com.vuelty.travel

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.min

internal val LocalCalendarGridZoom =
    compositionLocalOf<MutableFloatState> { mutableFloatStateOf(1f) }

internal enum class CalendarPagerKind { DAY, WINDOW, MONTH }

internal fun calendarPagerPageCount(
    kind: CalendarPagerKind,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): Int = when (kind) {
    CalendarPagerKind.DAY -> ChronoUnit.DAYS.between(start, end) + 1
    CalendarPagerKind.MONTH ->
        ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(end)) + 1
    CalendarPagerKind.WINDOW -> ChronoUnit.DAYS.between(start, end) / span.coerceAtLeast(1) + 1
}.toInt().coerceAtLeast(1)

internal fun calendarPagerCurrentPage(
    kind: CalendarPagerKind,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): Int {
    val clampedDay = day.coerceIn(start, end)
    val pageCount = calendarPagerPageCount(kind, start, end, span)
    val page = when (kind) {
        CalendarPagerKind.DAY -> ChronoUnit.DAYS.between(start, clampedDay)
        CalendarPagerKind.MONTH ->
            ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(clampedDay))
        CalendarPagerKind.WINDOW ->
            ChronoUnit.DAYS.between(start, clampedDay) / span.coerceAtLeast(1)
    }
    return page.toInt().coerceIn(0, pageCount - 1)
}

internal fun calendarPagerDayForPage(
    kind: CalendarPagerKind,
    page: Int,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): LocalDate = when (kind) {
    CalendarPagerKind.DAY -> start.plusDays(page.toLong())
    CalendarPagerKind.MONTH -> YearMonth.from(start).plusMonths(page.toLong()).let { month ->
        month.atDay(min(day.dayOfMonth, month.lengthOfMonth()))
    }
    CalendarPagerKind.WINDOW -> start.plusDays(page.toLong() * span.coerceAtLeast(1))
}.coerceIn(start, end)

/**
 * Day to publish when the pager settles, or null when the settled page is
 * already the selected one. Comparing pages (not days) keeps a selected day
 * inside a multi-day window from being reset to the window start, while
 * swiping away and back still publishes because the latest page is read.
 */
internal fun calendarPagerSettledDayOrNull(
    kind: CalendarPagerKind,
    settledPage: Int,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): LocalDate? = if (settledPage == calendarPagerCurrentPage(kind, day, start, end, span)) {
    null
} else {
    calendarPagerDayForPage(kind, settledPage, day, start, end, span)
}

/**
 * The one calendar pager for every surface (default four-day grid, week,
 * month, agenda and day detail), using the official Compose HorizontalPager
 * the way open-source pager samples do: the pager owns the horizontal
 * gesture, the neighbouring page is pre-composed so it follows the finger
 * from the first pixel, and the selected day is published only once a page
 * settles. External day changes animate the pager and never fight a swipe.
 */
@Composable
internal fun CalendarHorizontalPager(
    day: LocalDate,
    tripStart: LocalDate,
    tripEnd: LocalDate,
    span: Long,
    kind: CalendarPagerKind,
    pagerKey: Any,
    onDayChange: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (LocalDate) -> Unit,
) {
    val pageCount = calendarPagerPageCount(kind, tripStart, tripEnd, span)
    val currentPage = calendarPagerCurrentPage(kind, day, tripStart, tripEnd, span)
    val latestDay by rememberUpdatedState(day)
    val latestTripStart by rememberUpdatedState(tripStart)
    val latestTripEnd by rememberUpdatedState(tripEnd)
    val latestSpan by rememberUpdatedState(span)
    val latestKind by rememberUpdatedState(kind)
    val latestOnDayChange by rememberUpdatedState(onDayChange)
    key(pagerKey) {
        val pagerState = rememberPagerState(initialPage = currentPage) { pageCount }
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.settledPage }.collect { settledPage ->
                calendarPagerSettledDayOrNull(
                    kind = latestKind,
                    settledPage = settledPage,
                    day = latestDay,
                    start = latestTripStart,
                    end = latestTripEnd,
                    span = latestSpan,
                )?.let(latestOnDayChange)
            }
        }
        LaunchedEffect(currentPage, pagerState) {
            if (!pagerState.isScrollInProgress && pagerState.settledPage != currentPage) {
                if (abs(pagerState.settledPage - currentPage) > 1) {
                    pagerState.scrollToPage(currentPage)
                } else {
                    pagerState.animateScrollToPage(currentPage)
                }
            }
        }
        HorizontalPager(
            state = pagerState,
            modifier = modifier,
            userScrollEnabled = true,
            pageSpacing = 0.dp,
            beyondViewportPageCount = 1,
        ) { page ->
            content(calendarPagerDayForPage(kind, page, day, tripStart, tripEnd, span))
        }
    }
}
