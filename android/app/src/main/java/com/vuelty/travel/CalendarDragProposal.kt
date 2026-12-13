package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

/** The preview and the Move review use the same candidate; none of this mutates the calendar. */
internal fun snappedCalendarDrag(
    event: Event,
    days: List<LocalDate>,
    dayIndex: Int,
    dx: Float,
    dy: Float,
    calendarColumnPx: Float,
    calendarHourPx: Float,
): Event? {
    if (event.locked || days.getOrNull(dayIndex) != event.date ||
        !dx.isFinite() || !dy.isFinite() ||
        !calendarColumnPx.isFinite() || calendarColumnPx <= 0f ||
        !calendarHourPx.isFinite() || calendarHourPx <= 0f
    ) return null
    val columnShift = (dx / calendarColumnPx).coerceIn(-days.size.toFloat(), days.size.toFloat()).roundToInt()
    val targetDay = (dayIndex + columnShift).coerceIn(0, days.lastIndex)
    val start = event.start.hour * 60 + event.start.minute
    val duration = event.end?.let { it.hour * 60 + it.minute - start }
    if (duration != null && duration <= 0) return null
    val latest = 1439 - (duration ?: 0)
    val snapped = (dy / calendarHourPx * 4).coerceIn(-96f, 96f).roundToInt() * 15
    val minute = (start + snapped).coerceIn(0, latest)
    val time = LocalTime.of(minute / 60, minute % 60)
    return event.copy(date = days[targetDay], start = time, end = duration?.let { time.plusMinutes(it.toLong()) })
}
