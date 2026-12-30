package com.vuelty.travel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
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

/**
 * How far the calendar follows the finger: one-to-one with the drag, never past one full
 * surface width, so a long pull cannot fling the page further than the page itself.
 */
internal fun calendarSwipeOffset(dragPx: Float, surfaceWidthPx: Float): Float =
    if (surfaceWidthPx <= 0f) dragPx else dragPx.coerceIn(-surfaceWidthPx, surfaceWidthPx)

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

/**
 * One finger may page only once, even when calendar surfaces nest. The first surface to
 * direction-lock a gesture claims it; every other surface tracking the same finger stands down.
 */
private object CalendarSwipeClaim {
    var owner: Any? = null
}

/**
 * The shared sideways displacement of every calendar surface. The navigation row, the date
 * and stay rows and the calendar body are siblings, so the offset cannot live on the surface
 * being dragged alone -- the rest would stay behind and the page would tear apart. Every
 * surface reads this one offset, so whichever part the finger grabs, the whole page moves.
 */
private object CalendarSwipeMotion {
    var offsetX by mutableFloatStateOf(0f)
    var surfaceWidthPx = 0f
    var hasPreviousPreview = true
    var hasNextPreview = true
    var settleJob: Job? = null; var frameClock: androidx.compose.runtime.MonotonicFrameClock? = null; val scope get() = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main + (frameClock ?: kotlin.coroutines.EmptyCoroutineContext))
}

/**
 * Deliberate horizontal gestures page the entire calendar surface, including from an event card,
 * and the page follows the finger while it does so: it tracks the drag one-to-one, slides out
 * the side the finger was heading towards on a paging release while the next page slides in
 * from the opposite side, and springs back to rest when the swipe falls short.
 *
 * This deliberately does NOT use detectHorizontalDragGestures. That detector waits for
 * horizontal touch slop in the main pass, by which time the vertical scroller and clickable
 * children that cover almost the whole calendar have already consumed the movement and
 * cancelled it -- so on a real finger the swipe never started and nothing paged, in every mode.
 * Instead this tracks the finger in the initial pass, before children and scrollers see each
 * move, and only once the movement is unmistakably horizontal does it consume the moves, which
 * cancels the child's click and keeps the vertical scroller out. A mostly-vertical start breaks
 * out untouched, so scrolling the calendar still works, and a slow horizontal drag keeps
 * following the finger for as long as it lasts instead of expiring mid-gesture.
 */
/** Which adjacent page a swipe offset is revealing: logical next/previous, or zero at rest. */
internal fun calendarAdjacentPreviewPage(offsetPx: Float, rtl: Boolean): Long =
    if (offsetPx == 0f) 0L else calendarSwipePage(offsetPx, rtl)

/**
 * Base translation for the adjacent-page preview: one full surface width to the side being
 * uncovered. The preview content itself rides the shared swipe offset (its surfaces apply
 * [pageFromCalendarSurface] too), so preview and outgoing page stay edge to edge.
 */
internal fun calendarAdjacentPreviewOffset(offsetPx: Float, surfaceWidthPx: Float): Float =
    when {
        offsetPx == 0f || surfaceWidthPx <= 0f -> 0f
        offsetPx < 0f -> surfaceWidthPx
        else -> -surfaceWidthPx
    }

/**
 * Wraps a paging calendar surface so swiping reveals a live preview of the adjacent page
 * (previous/next days) sliding in behind it instead of blank space. The preview is only
 * composed while a swipe is in progress and is hidden from accessibility, since it
 * duplicates the page that is about to arrive. A null preview marks the trip boundary:
 * that side resists the drag and springs back instead of paging.
 */
@Composable
internal fun CalendarAdjacentPreviewSurface(
    modifier: Modifier = Modifier,
    rtl: Boolean,
    enabled: Boolean = true,
    previousPreview: (@Composable () -> Unit)? = null,
    nextPreview: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    SideEffect {
        CalendarSwipeMotion.hasPreviousPreview = previousPreview != null
        CalendarSwipeMotion.hasNextPreview = nextPreview != null
    }
    var surfaceWidthPx by remember { mutableFloatStateOf(0f) }
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged {
                surfaceWidthPx = it.width.toFloat()
                if (it.width > CalendarSwipeMotion.surfaceWidthPx) {
                    CalendarSwipeMotion.surfaceWidthPx = it.width.toFloat()
                }
            },
    ) {
        val offsetX = CalendarSwipeMotion.offsetX
        val preview = when (calendarAdjacentPreviewPage(offsetX, rtl)) {
            1L -> nextPreview
            -1L -> previousPreview
            else -> null
        }
        if (preview != null && surfaceWidthPx > 0f) {
            Box(
                Modifier
                    .matchParentSize()
                    .clearAndSetSemantics { }
                    .graphicsLayer {
                        translationX = calendarAdjacentPreviewOffset(offsetX, surfaceWidthPx)
                    },
            ) { preview() }
        }
        content()
    }
}

internal fun Modifier.pageFromCalendarSurface(rtl: Boolean, onPage: (Long) -> Unit): Modifier = composed {
    val currentRtl by rememberUpdatedState(rtl)
    val currentOnPage by rememberUpdatedState(onPage)
    CalendarSwipeMotion.frameClock = androidx.compose.runtime.rememberCoroutineScope().coroutineContext[androidx.compose.runtime.MonotonicFrameClock]
    this
        .onSizeChanged { size ->
            if (size.width > CalendarSwipeMotion.surfaceWidthPx) {
                CalendarSwipeMotion.surfaceWidthPx = size.width.toFloat()
            }
        }
        .pointerInput(rtl) {
            val owner = Any()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val finishDistance = 48.dp.toPx()
                val flickDistance = 24.dp.toPx()
                val lockDistance = viewConfiguration.touchSlop * 0.75f
                var total = Offset.Zero
                var dragOriginX = 0f
                var locked = false
                var settled = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.any { it.id != down.id && it.pressed }) break
                        total = change.position - down.position
                        if (!locked) { if (change.uptimeMillis - down.uptimeMillis > 500L) break // a long-press drag belongs to the event card, not the page
                            if (abs(total.y) > lockDistance && abs(total.y) > abs(total.x) * 1.5f) break
                            if (abs(total.x) > lockDistance && abs(total.x) > abs(total.y)) {
                                if (CalendarSwipeClaim.owner != null) break
                                CalendarSwipeClaim.owner = owner
                                locked = true
                                dragOriginX = total.x
                                CalendarSwipeMotion.settleJob?.cancel()
                            }
                        }
                        if (locked) {
                            change.consume()
                            val rawOffset = calendarSwipeOffset(total.x - dragOriginX, CalendarSwipeMotion.surfaceWidthPx)
                                val hasPreview = if (calendarSwipePage(rawOffset, currentRtl) > 0L) {
                                    CalendarSwipeMotion.hasNextPreview
                                } else {
                                    CalendarSwipeMotion.hasPreviousPreview
                                }
                                CalendarSwipeMotion.offsetX = if (hasPreview) rawOffset else rawOffset * 0.35f
                            if (event.type == PointerEventType.Release) {
                                settled = true
                                val elapsed = change.uptimeMillis - down.uptimeMillis
                                var pageDelta =
                                    if (abs(total.x) >= finishDistance ||
                                        (abs(total.x) >= flickDistance && elapsed <= 300L)
                                    ) {
                                        calendarSwipePage(total.x, currentRtl)
                                    } else {
                                        0L
                                    }
                                if ((pageDelta > 0L && !CalendarSwipeMotion.hasNextPreview) || (pageDelta < 0L && !CalendarSwipeMotion.hasPreviousPreview)) pageDelta = 0L
                                val width = CalendarSwipeMotion.surfaceWidthPx
                                val exit = calendarSwipeExitOffset(total.x, width, pageDelta)
                                CalendarSwipeMotion.settleJob = CalendarSwipeMotion.scope.launch {
                                    val animation = Animatable(CalendarSwipeMotion.offsetX)
                                    if (exit != 0f) {
                                        animation.animateTo(
                                            exit,
                                            tween(170, easing = FastOutLinearInEasing),
                                        ) { CalendarSwipeMotion.offsetX = value }
                                        currentOnPage(pageDelta)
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
