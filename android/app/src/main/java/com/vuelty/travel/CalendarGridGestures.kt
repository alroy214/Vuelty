package com.vuelty.travel

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUpOrCanceled
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Logical next follows the visual leading-to-trailing day order in either layout direction. */
internal fun calendarSwipePage(distance: Float, rtl: Boolean): Long =
    if ((distance < 0f) != rtl) 1L else -1L

/**
 * One finger may page only once, even when calendar surfaces nest. The first surface to
 * direction-lock a gesture claims it; every other surface tracking the same finger stands down.
 */
private object CalendarSwipeClaim {
    var owner: Any? = null
}

/**
 * Deliberate horizontal gestures page the entire calendar surface, including from an event card.
 *
 * This deliberately does NOT use [androidx.compose.foundation.gestures.detectHorizontalDragGestures].
 * That detector waits for horizontal touch slop in the main pass, by which time the vertical
 * scroller and clickable children that cover almost the whole calendar have already consumed the
 * movement and cancelled it -- so on a real finger the swipe never started and nothing paged, in
 * every mode. Instead this tracks the finger in the initial pass, before children and scrollers
 * see each move, and direction-locks:
 *
 * - Nothing is consumed on down, so taps, long-presses and held event drags are untouched.
 * - If vertical movement wins, the gesture is abandoned without consuming anything, so vertical
 *   scrolling behaves exactly as before.
 * - If horizontal movement wins, moves are consumed from that point on, so the scroller cannot
 *   steal the swipe mid-gesture and clickable children cancel their press.
 * - A second finger abandons the gesture, so pinch zoom keeps ownership.
 *
 * Release pages once past 48dp, or on a quick flick past 24dp. No layout or drawing is changed:
 * the calendar looks exactly as before, at rest and while swiping.
 */
internal fun Modifier.pageFromCalendarSurface(rtl: Boolean, onPage: (Long) -> Unit): Modifier =
    composed {
        val currentOnPage by rememberUpdatedState(onPage)
        val claimToken = remember { Any() }
        pointerInput(rtl) {
            val finishDistance = 48.dp.toPx()
            val flickDistance = 24.dp.toPx()
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var total = Offset.Zero
                var lastPosition = down.position
                var locked = false
                var abandoned = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) {
                            abandoned = true
                            break
                        }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpOrCanceled()) {
                            if (locked && event.type == PointerEventType.Release) {
                                val elapsed = change.uptimeMillis - down.uptimeMillis
                                val distance = abs(total.x)
                                if (distance >= finishDistance ||
                                    (distance >= flickDistance && elapsed <= 300L)
                                ) {
                                    currentOnPage(calendarSwipePage(total.x, rtl))
                                }
                            }
                            break
                        }
                        total += change.position - lastPosition
                        lastPosition = change.position
                        if (!locked) {
                            val horizontal = abs(total.x)
                            val vertical = abs(total.y)
                            when {
                                horizontal > touchSlop * 0.75f && horizontal > vertical -> {
                                    if (CalendarSwipeClaim.owner != null &&
                                        CalendarSwipeClaim.owner !== claimToken
                                    ) {
                                        abandoned = true
                                        break
                                    }
                                    CalendarSwipeClaim.owner = claimToken
                                    locked = true
                                }
                                vertical > touchSlop && vertical > horizontal * 1.5f -> {
                                    abandoned = true
                                    break
                                }
                            }
                        }
                        if (locked) change.consume()
                    }
                } finally {
                    if (CalendarSwipeClaim.owner === claimToken) {
                        CalendarSwipeClaim.owner = null
                    }
                }
            }
        }
    }
