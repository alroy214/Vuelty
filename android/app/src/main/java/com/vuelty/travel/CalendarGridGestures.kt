package com.vuelty.travel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
// Layout direction is passed in by callers, who know the calendar day order.
// (see above)
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Logical next follows the visual leading-to-trailing day order in either layout direction. */
internal fun calendarSwipePage(distance: Float, rtl: Boolean): Long =
    if ((distance < 0f) != rtl) 1L else -1L

/** Read-only view of the proven finger-following offset, for rendering-only adjacent preview. */
internal fun calendarSwipeOffsetXPx(): Float = CalendarSwipeMotion.offsetX

/**
 * How far the calendar follows the finger: one-to-one with the drag, never past one full
 * surface width, so a long pull cannot fling the page further than the page itself.
 */
internal fun calendarSwipeOffset(dragPx: Float, surfaceWidthPx: Float): Float =
    if (surfaceWidthPx <= 0f) dragPx else dragPx.coerceIn(-surfaceWidthPx, surfaceWidthPx)

/** Logical page a sideways displacement is revealing: +1 next, -1 previous. */
internal fun calendarSwipeDirection(offsetPx: Float, rtl: Boolean): Long =
    if ((offsetPx < 0f) != rtl) 1L else -1L

/**
 * Displacement to draw while dragging. A page that exists follows the finger
 * one-to-one so its adjacent preview stays glued to the seam; at the trip edge
 * the preview still shows, under rubber-band resistance, and snaps back.
 */
internal fun calendarSwipeDisplayOffset(dragPx: Float, surfaceWidthPx: Float, rtl: Boolean, canPage: (Long) -> Boolean): Float {
    val raw = calendarSwipeOffset(dragPx, surfaceWidthPx)
    return if (raw == 0f || canPage(calendarSwipeDirection(raw, rtl))) raw else raw * 0.35f
}

/**
 * Where a paging swipe carries the outgoing page before the incoming page takes its place:
 * fully off the side the finger was heading towards. Zero when the swipe does not page, so
 * the page simply springs back to rest.
 */
internal fun calendarSwipeExitOffset(dragPx: Float, surfaceWidthPx: Float, pageDelta: Long): Float =
    when {
        pageDelta == 0L || surfaceWidthPx <= 0f -> 0f
        dragPx < 0f -> -surfaceWidthPx
        else -> surfaceWidthPx
    }

    
                                        CalendarSwipeMotion.offsetX = -exit
                                        animation.snapTo(-exit)
                                        animation.animateTo(
                                            0f,
                                            tween(230, easing = LinearOutSlowInEasing),
                                        ) { CalendarSwipeMotion.offsetX = value }
                                    } else {
                                        if (pageDelta != 0L) currentOnPage(pageDelta)
                                        animation.animateTo(
                                            0f,
                                            spring(
                                                dampingRatio = 0.75f,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                        ) { CalendarSwipeMotion.offsetX = value }
                                    }
                                    CalendarSwipeMotion.offsetX = 0f
                                }
                                break
                            }
                        }
                    }
                } finally {
                    if (CalendarSwipeClaim.owner === owner) CalendarSwipeClaim.owner = null
                    if (locked && !settled && CalendarSwipeMotion.offsetX != 0f) {
                        CalendarSwipeMotion.settleJob = CalendarSwipeMotion.scope.launch {
                            Animatable(CalendarSwipeMotion.offsetX).animateTo(
                                0f,
                                spring(
                                    dampingRatio = 0.75f,
                                    stiffness = Spring.StiffnessMedium,
                                ),
                            ) { CalendarSwipeMotion.offsetX = value }
                            CalendarSwipeMotion.offsetX = 0f
                        }
                    }
                }
            }
        }
        .graphicsLayer { translationX = CalendarSwipeMotion.offsetX }
}
