package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Regression: swipe must page in the untouched default mode (no range switch first), starting
 * on an event card, with the diagonal drift of a real finger. Vertical scrolling must not page.
 */
class CalendarSwipeDefaultModeTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var previous: Locale
    private val start: LocalDate = LocalDate.of(2026, 9, 18)

    @Before fun setLocale() {
        previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("he-IL"))
    }

    @After fun restoreLocale() { Locale.setDefault(previous) }

    @Test fun defaultModeDiagonalSwipeFromEventCardPagesBothWays() {
        val trip = Trip(
            id = "t", name = "Paris", destination = "Paris",
            start = start, end = start.plusDays(13), color = 0xFF176B87.toInt(),
        )
        val event = Event(
            id = "e", tripId = "t", title = "Museum", date = start.plusDays(3),
            start = LocalTime.of(10, 0), end = LocalTime.of(11, 0),
            category = Category.SIGHTSEEING, location = "Gallery",
        )
        rule.setContent {
            MaterialTheme {
                var day by remember { mutableStateOf(start) }
                CalendarScreen(
                    trip = trip,
                    events = listOf(event),
                    selectedDay = day,
                    stays = emptyList(),
                    hotelOptions = emptyList(),
                    onSelectDay = { day = it },
                    onAddEvent = {},
                    onOpenEvent = {},
                    onOpenStay = {},
                    onOpenStayOptions = {},
                    onOpenTrip = {},
                )
            }
        }
        rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
        rule.onNodeWithTag("calendar-grid-body").performTouchInput { swipeUp(durationMillis = 500) }
        rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
        rule.onNodeWithTag("calendar-event-e").performTouchInput {
            swipe(
                start = Offset(width * 0.05f, height / 2f),
                end = Offset(width * 0.95f, height / 2f + 140f),
                durationMillis = 500,
            )
        }
        rule.onNodeWithTag("calendar-grid-date-${start.plusDays(4)}").assertIsSelected()
        rule.onNodeWithTag("calendar-grid-body").performTouchInput {
            swipe(
                start = Offset(width * 0.95f, height * 0.3f),
                end = Offset(width * 0.05f, height * 0.3f + 140f),
                durationMillis = 500,
            )
        }
        rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
    }
}
