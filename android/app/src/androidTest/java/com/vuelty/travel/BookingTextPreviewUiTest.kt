package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookingTextPreviewUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun importTabShowsEditableUnverifiedDuplicateAndDiscardsWithoutWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("booking-preview", "Disposable itinerary", "Paris, France", day, day)
        val protected = EventRow(trip.id, "protected", "Reserved train", day.toString(),
            "10:00", "11:00", Category.TRANSIT.name, "Fixture station", "Keep", true,
            "1|${day}T10:00|Europe/Paris|+01:00|${day}T11:00|Europe/Paris|+01:00")
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(protected), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            TripCalendar(activity, repository, trip, onTrips = {})
                        }
                    }
                }
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText("Import").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Import").performClick()
                val input = compose.onNodeWithTag("booking-text-input")
                input.performScrollTo().performTextReplacement("Reserved train tomorrow at 10:00")
                label(R.string.booking_text_preview).performScrollTo().performClick()
                label(R.string.booking_text_bad_format).performScrollTo().assertIsDisplayed()
                input.performScrollTo().performTextReplacement(
                    "Title: Reserved train\nDate: $day\nStart: 10:00\nEnd: 11:00\nZone: Europe/Paris")
                label(R.string.booking_text_preview).performScrollTo().performClick()
                label(R.string.booking_text_source).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_duplicate).performScrollTo().assertIsDisplayed()
                val zone = compose.onNodeWithTag("booking-draft-zone")
                zone.performScrollTo().performTextReplacement("CET")
                label(R.string.booking_text_bad_zone).performScrollTo().assertIsDisplayed()
                zone.performScrollTo().performTextReplacement("Europe/Paris")
                compose.onNodeWithTag("booking-draft-title").performScrollTo().performTextReplacement("Different train")
                label(R.string.booking_text_duplicate).assertDoesNotExist()
                label(R.string.booking_text_valid_preview).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_discard).performScrollTo().performClick()
                label(R.string.booking_text_source).assertDoesNotExist()
                assertEquals(listOf(protected), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
            } finally {
                scenario.close()
            }
        } finally {
            database.close()
        }
    }
}
