package com.vuelty.travel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

internal val LocalCalendarGridZoom =
    compositionLocalOf<MutableFloatState> { mutableFloatStateOf(1f) }

internal enum class CalendarPagerKind { DAY, WINDOW, MONTH }

internal fun calendarPagerPageCount(
    kind: CalendarPagerKind,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): Int = when (kind) {
    CalendarPagerKind.DAY -> (ChronoUnit.DAYS.between(start, end) + 1).toInt()
    CalendarPagerKind.MONTH ->
        (ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(end)) + 1).toInt()
    CalendarPagerKind.WINDOW ->
        (ChronoUnit.DAYS.between(start, end) / span.coerceAtLeast(1) + 1).toInt()
}.coerceAtLeast(1)

internal fun calendarPagerPageIndexForDate(
    kind: CalendarPagerKind,
    start: LocalDate,
    end: LocalDate,
    span: Long,
    day: LocalDate,
): Int {
    val boundedDay = day.coerceIn(start, end)
    val index = when (kind) {
        CalendarPagerKind.DAY -> ChronoUnit.DAYS.between(start, boundedDay)
        CalendarPagerKind.MONTH ->
            ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(boundedDay))
        CalendarPagerKind.WINDOW ->
            ChronoUnit.DAYS.between(start, boundedDay) / span.coerceAtLeast(1)
    }
    return index.toInt().coerceIn(0, calendarPagerPageCount(kind, start, end, span) - 1)
}

internal fun calendarPagerPageDayForIndex(
    kind: CalendarPagerKind,
    start: LocalDate,
    end: LocalDate,
    span: Long,
    page: Int,
    day: LocalDate,
): LocalDate {
    val safePage = page.coerceIn(0, calendarPagerPageCount(kind, start, end, span) - 1)
    return when (kind) {
        CalendarPagerKind.DAY -> start.plusDays(safePage.toLong())
        CalendarPagerKind.MONTH -> {
            val month = YearMonth.from(start).plusMonths(safePage.toLong())
            month.atDay(min(day.dayOfMonth, month.lengthOfMonth()))
        }
        CalendarPagerKind.WINDOW -> start.plusDays(span.coerceAtLeast(1) * safePage)
    }.coerceIn(start, end)
}

// Rebuilt calendar pager (zero design, swipe first).
//
// Why not HorizontalPager: the page content contains vertical scroll,
// pinch-zoom, long-press drag and click handlers, and several modes used to
// have exactly one page (agenda / compact / long / single-month), so a swipe
// had nowhere to go. This engine instead:
//  * watches touches in the Initial pass, before any child can claim them;
//  * locks onto a clearly horizontal drag, consumes it, and slides the
//    neighbouring page in with the finger;
//  * leaves taps, vertical scroll and two-finger pinch to the content;
//  * steps by at most 7 days in window modes (1 in day mode, 1 month in
//    multi-month mode), so every mode has pages to swipe between whenever
//    the trip is longer than one day;
//  * offers plain Prev/Next buttons as a no-gesture fallback.
// Swipe left = next page, swipe right = previous page, in every mode.

private fun rebuiltStepDays(
    kind: CalendarPagerKind,
    span: Long,
    tripStart: LocalDate,
    tripEnd: LocalDate,
): Long = when (kind) {
    CalendarPagerKind.DAY -> 1L
    // 0 = step by calendar month (only when the trip spans months).
    CalendarPagerKind.MONTH ->
        if (YearMonth.from(tripStart) == YearMonth.from(tripEnd)) 7L else 0L
    CalendarPagerKind.WINDOW -> span.coerceIn(1L, 7L)
}

private fun rebuiltAlignedPageDay(
    kind: CalendarPagerKind,
    span: Long,
    tripStart: LocalDate,
    tripEnd: LocalDate,
    day: LocalDate,
): LocalDate {
    val bounded = day.coerceIn(tripStart, tripEnd)
    val step = rebuiltStepDays(kind, span, tripStart, tripEnd)
    return when {
        kind == CalendarPagerKind.DAY -> bounded
        step == 0L -> {
            val month = YearMonth.from(bounded)
            month.atDay(min(bounded.dayOfMonth, month.lengthOfMonth()))
                .coerceIn(tripStart, tripEnd)
        }
        else -> {
            val elapsed = ChronoUnit.DAYS.between(tripStart, bounded)
            tripStart.plusDays(elapsed / step * step).coerceIn(tripStart, tripEnd)
        }
    }
}

private fun rebuiltNeighbourPageDay(
    kind: CalendarPagerKind,
    span: Long,
    tripStart: LocalDate,
    tripEnd: LocalDate,
    current: LocalDate,
    direction: Int,
): LocalDate? {
    val step = rebuiltStepDays(kind, span, tripStart, tripEnd)
    val candidate = if (step == 0L) {
        val month = YearMonth.from(current).plusMonths(direction.toLong())
        month.atDay(min(current.dayOfMonth, month.lengthOfMonth()))
            .coerceIn(tripStart, tripEnd)
    } else {
        current.plusDays(step * direction).coerceIn(tripStart, tripEnd)
    }
    return candidate.takeIf { if (direction > 0) it.isAfter(current) else it.isBefore(current) }
}

private fun rebuiltPageContains(
    kind: CalendarPagerKind,
    span: Long,
    tripStart: LocalDate,
    tripEnd: LocalDate,
    pageDay: LocalDate,
    day: LocalDate,
): Boolean {
    val bounded = day.coerceIn(tripStart, tripEnd)
    val step = rebuiltStepDays(kind, span, tripStart, tripEnd)
    return when {
        kind == CalendarPagerKind.DAY -> bounded == pageDay
        step == 0L -> YearMonth.from(bounded) == YearMonth.from(pageDay)
        else -> !bounded.isBefore(pageDay) &&
            bounded.isBefore(pageDay.plusDays(span.coerceAtLeast(step)))
    }
}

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
    val latestOnDayChange by rememberUpdatedState(onDayChange)
    val pageDayState = remember(pagerKey, kind, span, tripStart, tripEnd) {
        mutableStateOf(rebuiltAlignedPageDay(kind, span, tripStart, tripEnd, day))
    }
    val offsetState = remember(pagerKey, kind, span, tripStart, tripEnd) {
        mutableFloatStateOf(0f)
    }
    val pendingState = remember { mutableStateOf<Triple<Float, LocalDate?, Float>?>(null) }; val widthState = remember { mutableIntStateOf(0) }
    val pageDay = pageDayState.value
    val previousPageDay =
        rebuiltNeighbourPageDay(kind, span, tripStart, tripEnd, pageDay, -1)
    val nextPageDay =
        rebuiltNeighbourPageDay(kind, span, tripStart, tripEnd, pageDay, 1)

    // Follow outside changes (arrows, mode/range switches, date taps in
    // another page) without fighting taps inside the visible page.
    LaunchedEffect(pendingState.value) { val pending = pendingState.value ?: return@LaunchedEffect; val anim = Animatable(pending.third); anim.animateTo(pending.first, tween(180)) { offsetState.floatValue = value }; pending.second?.let { pageDayState.value = it; offsetState.floatValue = 0f; latestOnDayChange(it) }; pendingState.value = null }; LaunchedEffect(day, kind, span, tripStart, tripEnd) {
        if (!rebuiltPageContains(kind, span, tripStart, tripEnd, pageDayState.value, day)) {
            pageDayState.value =
                rebuiltAlignedPageDay(kind, span, tripStart, tripEnd, day)
            offsetState.floatValue = 0f
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { widthState.intValue = it.width }
            .testTag("calendar-horizontal-pager")
            .pointerInput(pageDay, previousPageDay, nextPageDay, widthState.intValue) {
                val width = widthState.intValue.toFloat()
                if (width <= 0f) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val startX = down.position.x
                        val startY = down.position.y
                        var lastX = startX
                        var lastTime = down.uptimeMillis
                        var velocityX = 0f
                        var locked = false
                        var released = false
                        while (!released) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) break
                            // A second finger before lock means pinch-zoom:
                            // hand the gesture back to the content.
                            if (!locked && event.changes.count { it.pressed } > 1) break
                            if (!change.pressed) {
                                released = true
                                if (locked) {
                                    change.consume()
                                    val offset = offsetState.floatValue
                                    val target = when {
                                        (offset < -width * 0.15f || velocityX < -900f) &&
                                            nextPageDay != null -> nextPageDay
                                        (offset > width * 0.15f || velocityX > 900f) &&
                                            previousPageDay != null -> previousPageDay
                                        else -> null
                                    }
                                    val endOffset = when (target) {
                                        nextPageDay -> -width
                                        previousPageDay -> width
                                        else -> 0f
                                    }
                                    pendingState.value = Triple(endOffset, target, offset)
                                    if (target != null) {
                                        // committed by the pending-animation effect
                                        offsetState.floatValue = 0f
                                        //
                                    }
                                }
                                break
                            }
                            val totalX = change.position.x - startX
                            val totalY = change.position.y - startY
                            if (!locked) {
                                val slop = viewConfiguration.touchSlop
                                when {
                                    abs(totalX) > slop &&
                                        abs(totalX) > abs(totalY) * 1.2f -> locked = true
                                    // Clearly vertical: content scrolls.
                                    abs(totalY) > slop &&
                                        abs(totalY) >= abs(totalX) -> break
                                    else -> continue
                                }
                            }
                            change.consume()
                            val elapsed = (change.uptimeMillis - lastTime).coerceAtLeast(1L)
                            velocityX = (change.position.x - lastX) * 1000f / elapsed
                            lastX = change.position.x
                            lastTime = change.uptimeMillis
                            var drag = totalX - sign(totalX) * viewConfiguration.touchSlop
                            if ((drag > 0f && previousPageDay == null) ||
                                (drag < 0f && nextPageDay == null)
                            ) {
                                drag *= 0.25f
                            }
                            offsetState.floatValue = drag.coerceIn(-width, width)
                        }
                        if (!locked && offsetState.floatValue != 0f) {
                            pendingState.value = Triple(0f, null, offsetState.floatValue)
                        }
                    }
                }
            },
    ) {
        val pageWidth = maxWidth
        val widthPx = widthState.intValue
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .width(pageWidth * 3)
                .offset {
                    IntOffset(
                        x = -widthPx + offsetState.floatValue.roundToInt(),
                        y = 0,
                    )
                },
        ) {
            Box(Modifier.width(pageWidth).fillMaxHeight()) {
                if (previousPageDay != null && offsetState.floatValue > 0.5f) {
                    content(previousPageDay)
                }
            }
            Box(Modifier.width(pageWidth).fillMaxHeight()) {
                content(pageDay)
            }
            Box(Modifier.width(pageWidth).fillMaxHeight()) {
                if (nextPageDay != null && offsetState.floatValue < -0.5f) {
                    content(nextPageDay)
                }
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 2.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
        ) {
            TextButton(
                onClick = {
                    previousPageDay?.let {
                        pageDayState.value = it
                        latestOnDayChange(it)
                    }
                },
                enabled = previousPageDay != null,
                modifier = Modifier.testTag("calendar-previous-page"),
            ) { Text("< Prev") }
            TextButton(
                onClick = {
                    nextPageDay?.let {
                        pageDayState.value = it
                        latestOnDayChange(it)
                    }
                },
                enabled = nextPageDay != null,
                modifier = Modifier.testTag("calendar-next-page"),
            ) { Text("Next >") }
        }
    }
}

// Original page-math helpers, kept for existing callers and tests.
internal fun calendarPagerCurrentPage(
    kind: CalendarPagerKind,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): Int = calendarPagerPageIndexForDate(kind, start, end, span, day)

internal fun calendarPagerDayForPage(
    kind: CalendarPagerKind,
    page: Int,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): LocalDate = calendarPagerPageDayForIndex(kind, start, end, span, page, day)

internal fun calendarPagerSettledDayOrNull(
    kind: CalendarPagerKind,
    settledPage: Int,
    day: LocalDate,
    start: LocalDate,
    end: LocalDate,
    span: Long,
): LocalDate? {
    if (settledPage == calendarPagerCurrentPage(kind, day, start, end, span)) return null
    return calendarPagerDayForPage(kind, settledPage, day, start, end, span)
}
