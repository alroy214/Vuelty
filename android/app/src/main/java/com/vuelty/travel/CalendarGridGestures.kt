package com.vuelty.travel

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Logical next follows the visual leading-to-trailing day order in either layout direction. */
internal fun calendarSwipePage(distance: Float, rtl: Boolean): Long =
    if ((distance < 0f) != rtl) 1L else -1L

/**
 * Deliberate horizontal gestures page the entire calendar surface, including an event card. Taps,
 * held event drags and resize, vertical scrolling, and multi-touch zoom retain ownership.
 *
 * Ownership is decided in the initial pass, before nested clickables and scrollers see a move, but
 * a child consuming the down (or an early move) must not cancel paging: on a real device the finger
 * usually starts on a clickable day/event and arcs diagonally, unlike a synthetic straight swipe.
 * Arbitration therefore keeps watching a diagonal start until it is clearly horizontal or clearly
 * vertical, and the page callback is always the latest one (the pointer-input block itself is not
 * restarted when the visible week or view mode changes).
 */
internal fun Modifier.pageFromCalendarSurface(rtl: Boolean, onPage: (Long) -> Unit): Modifier =
    composed {
        val currentOnPage by rememberUpdatedState(onPage)
        pointerInput(rtl) {
            val finishDistance = 48.dp.toPx()
            val flickDistance = 24.dp.toPx()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var horizontal = false
                var movementStartedAt: Long? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == first.id } ?: break
                    if (event.changes.any { it.id != first.id && it.pressed }) break
                    val delta = change.position - first.position
                    val x = abs(delta.x)
                    val y = abs(delta.y)
                    if (!change.pressed) {
                        val elapsed = change.uptimeMillis - first.uptimeMillis
                        val finished = x >= finishDistance || (x >= flickDistance && elapsed <= 300L)
                        if (finished && (horizontal || x > y)) {
                            change.consume()
                            currentOnPage(calendarSwipePage(delta.x, rtl))
                        }
                        break
                    }
                    if (!horizontal) {
                        if (movementStartedAt == null && (x > viewConfiguration.touchSlop / 2f || y > viewConfiguration.touchSlop / 2f)) {
                            movementStartedAt = change.uptimeMillis
                            if (change.uptimeMillis - first.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        }
                        horizontal = x >= viewConfiguration.touchSlop && x > y
                        if (!horizontal && y >= viewConfiguration.touchSlop * 2f && y > x * 1.4f) break
                    }
                    if (horizontal) change.consume()
                }
            }
        }
    }
