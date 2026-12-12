package com.vuelty.travel

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Installed only on the empty time-slot layer, behind event cards. A tap still opens its slot,
 * vertical movement stays with the scroll container, and a second finger leaves zoom in charge.
 */
internal fun Modifier.pageFromEmptyCalendarSlots(onPage: (Long) -> Unit): Modifier =
    pointerInput(Unit) {
        val finishDistance = 48.dp.toPx()
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            var horizontal = false
            var distance = 0f
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == first.id } ?: break
                if (event.changes.any { it.id != first.id && it.pressed }) break
                if (!change.pressed) {
                    if (horizontal && abs(distance) >= finishDistance && !change.isConsumed) {
                        onPage(if (distance < 0f) 1L else -1L)
                    }
                    break
                }
                if (change.isConsumed) break
                val delta = change.position - first.position
                if (!horizontal) {
                    val x = abs(delta.x)
                    val y = abs(delta.y)
                    if (y >= viewConfiguration.touchSlop && x <= y * 1.4f) break
                    horizontal = x >= viewConfiguration.touchSlop && x > y * 1.4f
                }
                if (horizontal) {
                    distance = delta.x
                    change.consume()
                }
            }
        }
    }
