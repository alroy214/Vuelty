package com.vuelty.travel

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VueltyRetainedMaterialIconsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun retainedVectorsRenderAndCalendarZoomStillWorks() {
        val icons = with(Icons.Default) {
            listOf(AutoAwesome, CalendarMonth, ChevronLeft, ChevronRight, Directions,
                ExpandLess, ExpandMore, Hotel, Map, Redo, Remove, Schedule, Train, Undo)
        }
        val zooms = mutableListOf<Float>()
        val startingZoom = CALENDAR_ZOOM_DEFAULT

        compose.setContent {
            Column {
                CalendarZoomControls(startingZoom) { zooms.add(it) }
                icons.chunked(4).forEachIndexed { row, group ->
                    Row {
                        group.forEachIndexed { column, vector ->
                            val index = row * 4 + column
                            Icon(
                                imageVector = vector,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp).testTag("retained-icon-$index"),
                                tint = Color.Magenta,
                            )
                        }
                    }
                }
            }
        }

        repeat(icons.size) { index ->
            val pixels = compose.onNodeWithTag("retained-icon-$index").captureToImage().toPixelMap()
            assertTrue("Retained vector $index did not draw", (0 until pixels.height).any { y ->
                (0 until pixels.width).any { x ->
                    val pixel = pixels[x, y]
                    pixel.red > 0.55f && pixel.blue > 0.55f && pixel.green < 0.45f
                }
            })
        }

        compose.onNodeWithTag("calendar-zoom-in").performClick()
        compose.onNodeWithTag("calendar-zoom-out").performClick()
        compose.runOnIdle {
            assertEquals(listOf(
                scaleCalendarZoom(startingZoom, CALENDAR_ZOOM_STEP),
                scaleCalendarZoom(startingZoom, 1f / CALENDAR_ZOOM_STEP),
            ), zooms)
        }
    }
}
