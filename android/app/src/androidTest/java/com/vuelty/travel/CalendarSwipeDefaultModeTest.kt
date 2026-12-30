package com.vuelty.travel

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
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
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var previous: Locale
    private val start: LocalDate = LocalDate.of(2026, 9, 18)

    @Before fun setLocale() {
        previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("he-IL"))
    }

    @After fun restoreLocale() { Locale.setDefault(previous) }

    @Test fun defaultModeDiagonalSwipeFromEventCardPagesBothWays() {
        val trip = TripRow(
            id = "t", name = "Paris", destination = "Paris",
            startDay = start.toEpochDay(), endDay = start.plusDays(13).toEpochDay(),
            color = 0xFF176B87.toInt(),
        )
        val event = EventRow(
            id = "e", tripId = "t", title = "Museum", day = start.plusDays(3).toEpochDay(),
            startMinutes = 10 * 60, endMinutes = 11 * 60,
            category = Category.SIGHTSEEING.name, location = "Gallery",
        )
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(application, VueltyDatabase::class.java)
            .allowMainThreadQueries().build()
        val repository = Repository(database)
        repository.insertTrip(trip)
        repository.insertEvent(event)
        rule.setContent {
            TripCalendar(
                activity = rule.activity,
                repository = repository,
                trip = trip,
                onTrips = {},
            )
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
        database.close()
    }
}
