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

/** Shared hourly-grid zoom, so paging does not reset the grid scale. */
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
}.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

internal fun calendarPagerPageForDay(
    kind: CalendarPagerKind,
    start: LocalDate,
    day: LocalDate,
    span: Long,
    pageCount: Int,
): Int = when (kind) {
    CalendarPagerKind.DAY -> ChronoUnit.DAYS.between(start, day)
    CalendarPagerKind.MONTH -> ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(day))
    CalendarPagerKind.WINDOW -> ChronoUnit.DAYS.between(start, day) / span.coerceAtLeast(1)
}.coerceIn(0L, (pageCount - 1).coerceAtLeast(0).toLong()).toInt()

internal fun calendarPagerDayForPage(
    kind: CalendarPagerKind,
    start: LocalDate,
    page: Int,
    span: Long,
): LocalDate = when (kind) {
    CalendarPagerKind.DAY -> start.plusDays(page.toLong())
    CalendarPagerKind.MONTH -> YearMonth.from(start).plusMonths(page.toLong()).atDay(1)
    CalendarPagerKind.WINDOW -> start.plusDays(page.toLong() * span.coerceAtLeast(1))
}

/**
 * Day to publish when the pager settles, or null when it already matches.
 * Comparing the settled page day, not the page the pager started on, is what
 * makes swiping away and back to the first page update the calendar again.
 */
internal fun calendarPagerSettledDayOrNull(
    kind: CalendarPagerKind,
    start: LocalDate,
    settledPage: Int,
    span: Long,
    currentDay: LocalDate,
): LocalDate? = calendarPagerDayForPage(kind, start, settledPage, span)
    .takeUnless { it == currentDay }

/**
 * The one calendar pager for every surface (default four-day grid, week,
 * month, agenda and day detail), using the official Compose HorizontalPager
 * the way open-source pager samples do: the pager owns the horizontal
 * gesture, the neighbouring page follows the finger, and the selected day
 * is published only once a page settles. External day changes (chips, Today,
 * tapping a date) animate the pager; they never fight an in-progress swipe.
 */
@Composable
internal fun CalendarHorizontalPager(
    pagerKey: Any,
    kind: CalendarPagerKind,
    start: LocalDate,
    end: LocalDate,
    day: LocalDate,
    span: Long,
    onDayChange: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (LocalDate) -> Unit,
) {
    val pageCount = calendarPagerPageCount(kind, start, end, span)
    val currentPage = calendarPagerPageForDay(kind, start, day, span, pageCount)
    val latestDay by rememberUpdatedState(day)
    val latestStart by rememberUpdatedState(start)
    val latestKind by rememberUpdatedState(kind)
    val latestSpan by rememberUpdatedState(span)
    val latestOnDayChange by rememberUpdatedState(onDayChange)
    key(pagerKey) {
        val pagerState = rememberPagerState(initialPage = currentPage) { pageCount }
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.settledPage }.collect { settledPage ->
                calendarPagerSettledDayOrNull(
                    kind = latestKind,
                    start = latestStart,
                    settledPage = settledPage,
                    span = latestSpan,
                    currentDay = latestDay,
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
            content(calendarPagerDayForPage(kind, start, page, span))
        }
    }
}
