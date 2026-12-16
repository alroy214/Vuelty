package com.vuelty.travel

import kotlin.math.ceil

internal const val CALENDAR_ZOOM_MIN = 0.75f
internal const val CALENDAR_ZOOM_DEFAULT = 1f
internal const val CALENDAR_ZOOM_MAX = 2f
internal const val CALENDAR_ZOOM_STEP = 1.2f

internal fun scaleCalendarZoom(current: Float, factor: Float): Float {
    val bounded = if (current.isFinite() && current > 0f) {
        current.coerceIn(CALENDAR_ZOOM_MIN, CALENDAR_ZOOM_MAX)
    } else {
        CALENDAR_ZOOM_DEFAULT
    }
    return if (!factor.isFinite() || factor <= 0f) bounded
    else (bounded * factor).coerceIn(CALENDAR_ZOOM_MIN, CALENDAR_ZOOM_MAX)
}

/** A top-of-grid clock position, kept within one pixel across zoom changes. */
internal fun calendarZoomAnchorOffset(anchorHours: Float, hourPixels: Float): Int =
    ceil(anchorHours * hourPixels).toInt()


/** Clock position anchored either at the top (buttons) or at the pinch focus. */
internal data class CalendarZoomAnchor private constructor(val hour: Float, val focalY: Float) {
    fun offsetAt(hourPixels: Float): Int =
        ceil(hour * hourPixels - focalY).toInt().coerceAtLeast(0)

    companion object {
        fun capture(scrollPixels: Int, focalY: Float, hourPixels: Float): CalendarZoomAnchor =
            CalendarZoomAnchor((scrollPixels + focalY) / hourPixels, focalY)
    }
}
