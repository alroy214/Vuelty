package com.vuelty.travel

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Logical next follows the visual leading-to-trailing day order in either layout direction. */
internal fun calendarSwipePage(distance: Float, rtl: Boolean): Long =
    if ((distance < 0f) != rtl) 1L else -1L

/**
 * Deliberate horizontal gestures page the entire calendar surface, including an event card. Taps,
 * slow/held event drags and resize, vertical scrolling, and multi-touch zoom retain ownership.
 */
internal fun Modifier.pageFromCalendarSurface(rtl: Boolean, onPage: (Long) -> Unit): Modifier =
    pointerInput(rtl) {
        val finishDistance = 48.dp.toPx()
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var horizontal = false
            while (true) {
                // Decide horizontal ownership before a nested clickable or vertical scroller sees this move.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == first.id } ?: break
                if (event.changes.any { it.id != first.id && it.pressed }) break
                if (!change.pressed) {
                    if (horizontal) {
                        val distance = change.position.x - first.position.x
                        // An owned horizontal gesture finishes once, even if a child would consume up.
                        change.consume()
                        if (abs(distance) >= finishDistance) onPage(calendarSwipePage(distance, rtl))
                    }
                    break
                }
                if (change.isConsumed) break
                val delta = change.position - first.position
                if (!horizontal) {
                    // A held pointer belongs to the existing event long-press drag, never paging.
                    if (change.uptimeMillis - first.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                    val x = abs(delta.x)
                    val y = abs(delta.y)
                    if (y >= viewConfiguration.touchSlop && x <= y * 1.4f) break
                    horizontal = x >= viewConfiguration.touchSlop && x > y * 1.4f
                }
                if (horizontal) change.consume()
            }
        }
    }
