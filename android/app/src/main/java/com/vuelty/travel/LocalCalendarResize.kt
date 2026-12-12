package com.vuelty.travel

import java.time.LocalTime
import kotlin.math.roundToInt

private const val STEP = 15
private val lastLocalResize = LocalTime.of(23, 45)

internal fun canResizeLocalCalendarEvent(event: Event, hasTimingRecord: Boolean): Boolean =
    !hasTimingRecord && !event.locked && reviewedVenueForEventId(event.id) == null &&
        !isNantesReviewedEvent(event.id) &&
        event.end != null && event.end > event.start && event.start < lastLocalResize

internal fun isValidLocalResizeEnd(start: LocalTime, end: LocalTime): Boolean =
    end > start && end <= lastLocalResize && end.minute % STEP == 0 && end.second == 0 && end.nano == 0

/** Delta is gesture preview only; no change occurs until the frozen proposal is confirmed. */
internal fun snappedCalendarResizeEnd(event: Event, deltaMinutes: Float): LocalTime? {
    if (!canResizeLocalCalendarEvent(event, false) || !deltaMinutes.isFinite()) return null
    val end = event.end ?: return null
    val startMinutes = event.start.toSecondOfDay() / 60
    val first = (startMinutes / STEP + 1) * STEP
    val original = end.toSecondOfDay() / 60f
    if (kotlin.math.abs(deltaMinutes) < STEP / 2f) return null
    val proposed = (((original + deltaMinutes) / STEP).roundToInt() * STEP).coerceIn(first, 23 * 60 + 45)
    return LocalTime.of(proposed / 60, proposed % 60).takeIf { it != end }
}
