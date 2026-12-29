package com.vuelty.travel

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Logical next follows the visual leading-to-trailing day order in either layout direction. */
internal fun calendarSwipePage(distance: Float, rtl: Boolean): Long =
    if ((distance < 0f) != rtl) 1L else -1L

/**
 * Deliberate horizontal gestures page the entire calendar surface, including an event card.
 *
 * This uses the platform [detectHorizontalDragGestures] detector instead of a hand-rolled
 * initial-pass loop. The detector waits for horizontal touch slop in the main pass, so taps,
 * vertical scrolling, held event drags/resize, and pinch zoom keep ownership: a child or
 * scroller that consumes the movement cancels this detector before it starts. Once horizontal
 * slop is crossed, every change is explicitly consumed with `change.consume()`. That is the
 * arbitration signal nested calendar surfaces and the surrounding scroller rely on -- the
 * innermost surface that starts the drag consumes it, so an ancestor surface cannot page a
 * second time for the same finger, and the page cannot scroll away mid-swipe.
 *
 * The page callback is always the latest one (the pointer-input block itself is not restarted
 * when the visible week or view mode changes).
 */
internal fun Modifier.pageFromCalendarSurface(rtl: Boolean, onPage: (Long) -> Unit): Modifier =
    composed {
        val currentOnPage by rememberUpdatedState(onPage)
        pointerInput(rtl) {
            val finishDistance = 48.dp.toPx()
            val flickDistance = 24.dp.toPx()
            var totalDrag = 0f
            var dragStartedAt = 0L
            var lastDragAt = 0L
            detectHorizontalDragGestures(
                onDragStart = {
                    totalDrag = 0f
                    dragStartedAt = 0L
                    lastDragAt = 0L
                },
                onDragEnd = {
                    val distance = abs(totalDrag)
                    val elapsed = if (dragStartedAt == 0L) Long.MAX_VALUE else lastDragAt - dragStartedAt
                    if (distance >= finishDistance || (distance >= flickDistance && elapsed <= 300L)) {
                        currentOnPage(calendarSwipePage(totalDrag, rtl))
                    }
                    totalDrag = 0f
                },
                onDragCancel = {
                    totalDrag = 0f
                },
                onHorizontalDrag = { change, dragAmount ->
                    // Consume before accumulating so no ancestor surface, clickable, or
                    // scroller can also act on this movement.
                    change.consume()
                    if (dragStartedAt == 0L) dragStartedAt = change.uptimeMillis
                    lastDragAt = change.uptimeMillis
                    totalDrag += dragAmount
                },
            )
        }
    }
