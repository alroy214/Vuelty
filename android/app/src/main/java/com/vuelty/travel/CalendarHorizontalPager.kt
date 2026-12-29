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
}.toInt().coerceAtLeast(1)

internal fun calendarPagerCurrentPage(
    kind: CalendarPagerKind,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): Int {
    val clamped = day.coerceIn(start, end)
    val page = when (kind) {
        CalendarPagerKind.DAY -> ChronoUnit.DAYS.between(start, clamped)
        CalendarPagerKind.MONTH ->
            ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(clamped))
        CalendarPagerKind.WINDOW ->
            ChronoUnit.DAYS.between(start, clamped) / span.coerceAtLeast(1)
    }
    return page.toInt().coerceIn(0, calendarPagerPageCount(kind, start, end, span) - 1)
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
    CalendarPagerKind.MONTH -> {
        val month = YearMonth.from(start).plusMonths(page.toLong())
        month.atDay(min(day.dayOfMonth, month.lengthOfMonth()))
    }
    CalendarPagerKind.WINDOW -> start.plusDays(page.toLong() * span.coerceAtLeast(1))
}.coerceIn(start, end)

/**
 * Official Compose [HorizontalPager] for every calendar surface. Pages are the
 * same trip-anchored windows (or days / months) the calendar already used, and
 * each page renders the existing surface unchanged, so there is no design
 * change: only the swipe itself is now the platform pager instead of a custom
 * drag detector. External day changes (arrows, date jump) scroll the pager to
 * match; a settled swipe reports its page day back through [onDayChange].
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
    key(pagerKey) {
        val pagerState = rememberPagerState(initialPage = currentPage) { pageCount }
        val latestDay by rememberUpdatedState(day)
        val latestCurrentPage by rememberUpdatedState(currentPage)
        val latestOnDayChange by rememberUpdatedState(onDayChange)
        LaunchedEffect(pagerState) {
            snapshotFlow { pagerState.settledPage }.collect { settledPage ->
                if (settledPage != latestCurrentPage) {
                    latestOnDayChange(
                        calendarPagerDayForPage(
                            kind, settledPage, latestDay, tripStart, tripEnd, span,
                        ),
                    )
                }
            }
        }
        LaunchedEffect(currentPage) {
            if (pagerState.currentPage != currentPage && !pagerState.isScrollInProgress) {
                if (abs(pagerState.currentPage - currentPage) == 1) {
                    pagerState.animateScrollToPage(currentPage)
                } else {
                    pagerState.scrollToPage(currentPage)
                }
            }
        }
        HorizontalPager(state = pagerState, modifier = modifier) { page ->
            content(calendarPagerDayForPage(kind, page, day, tripStart, tripEnd, span))
        }
    }
}
