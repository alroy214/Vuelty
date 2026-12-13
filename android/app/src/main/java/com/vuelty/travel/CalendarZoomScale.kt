package com.vuelty.travel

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
