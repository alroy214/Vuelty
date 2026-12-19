package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TransportComparisonCalendarUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun compareOpensFromCalendarAndCancellingDoesNotChangeTheTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val dao = db.travelDao()
        val day = LocalDate.of(2026, 10, 25)
        val trip = Trip(title = "Transport test trip", destinations = "Paris", start = day, end = day.plusDays(1))
        val booking = EventRow(trip.id, "protected", "Fixture booking", day.toString(), "11:00", "12:00",
            Category.TRANSIT.name, "private station", "", true, null)
        try {
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(booking), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                fun awaitTag(tag: String) = compose.waitUntil(12_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                awaitTag("trip-day-clock-settings")
                compose.onNodeWithTag("trip-day-clock-settings").performClick()
                compose.onNodeWithTag("transport-compare-open").performClick()
                awaitTag("transport-compare-form")
                compose.onNodeWithTag("transport-compare-origin").performTextReplacement("Paris")
                compose.onNodeWithTag("transport-compare-origin-zone").performScrollTo().performClick()
                awaitTag("transport-compare-zone-search")
                compose.onNodeWithTag("transport-compare-zone-search").performTextReplacement("Paris")
                compose.onNodeWithTag("transport-compare-zone-Europe/Paris").performScrollTo().performClick()
                compose.onNodeWithTag("transport-compare-result").assertDoesNotExist()
                compose.onNodeWithTag("transport-fares-group-result").assertDoesNotExist()
                compose.onNodeWithTag("transport-fares-toggle").performScrollTo().performClick()
                compose.onNodeWithTag("transport-fares-currency").performScrollTo().performTextReplacement("EUR")
                compose.onNodeWithTag("transport-fares-travelers").performScrollTo().performTextReplacement("3")
                compose.onNodeWithTag("transport-fares-total-0").performScrollTo().performTextReplacement("10.01")
                compose.onNodeWithTag("transport-fares-group-result").assertDoesNotExist()
                compose.onNodeWithTag("transport-fares-total-1").performScrollTo().performTextReplacement("10.02")
                compose.onNodeWithTag("transport-fares-group-result").performScrollTo().assertIsDisplayed()
                    .assertTextEquals(context.getString(R.string.transport_fares_group_cheaper,
                        context.getString(R.string.transport_compare_option, 1), "0.01", "EUR"))
                compose.onNodeWithTag("transport-fares-toggle").performScrollTo().performClick()
                compose.onNodeWithTag("transport-quote-dates-toggle").performScrollTo().performClick()
                compose.onNodeWithTag("transport-quote-date-status-1").performScrollTo()
                    .assertTextEquals(context.getString(R.string.transport_quote_date_unknown))
                compose.onNodeWithTag("transport-quote-date-0").performScrollTo().performTextReplacement("2026-02-30")
                compose.onNodeWithTag("transport-quote-date-status-0").performScrollTo()
                    .assertTextEquals(context.getString(R.string.transport_quote_date_invalid))
                compose.onNodeWithTag("transport-quote-date-0").performScrollTo().performTextReplacement("2026-10-21")
                compose.onNodeWithTag("transport-quote-date-status-0").performScrollTo().assertIsDisplayed()
                    .assert(hasText(context.getString(R.string.transport_quote_date_entered, "").trim(), substring = true))
                compose.onNodeWithTag("transport-quote-dates-toggle").performScrollTo().performClick()
                compose.onNodeWithTag("transport-cancellation-0").assertDoesNotExist()
                compose.onNodeWithTag("transport-cancellation-toggle").performScrollTo().performClick()
                compose.onNodeWithTag("transport-cancellation-0").performScrollTo().performTextReplacement("Refund before departure")
                compose.onNodeWithTag("transport-cancellation-1").performScrollTo().performTextReplacement("No refunds")
                compose.onNodeWithTag("transport-cancellation-0").performScrollTo().assertTextContains("Refund before departure")
                compose.onNodeWithTag("transport-cancellation-1").performScrollTo().assertTextContains("No refunds")
                compose.onNodeWithTag("transport-compare-close").performClick()
                compose.onNodeWithTag("transport-compare-form").assertDoesNotExist()
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertEquals(booking, dao.event(trip.id, booking.id))
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }
    @Test fun calendarComparesOvernightSchedulesEnteredWithNativePickersWithoutWriting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val dao = db.travelDao()
        val day = LocalDate.of(2026, 2, 10)
        val trip = Trip(title = "Overnight transport test trip", destinations = "Tel Aviv", start = day, end = day.plusDays(2))
        val booking = EventRow(trip.id, "protected", "Fixture booking", day.toString(), "11:00", "12:00",
            Category.TRANSIT.name, "private station", "", true, null)
        try {
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(booking), emptyList())
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                fun awaitTag(tag: String) = compose.waitUntil(12_000) {
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                }
                fun chooseZone(endpoint: String, query: String, zone: String) {
                    compose.onNodeWithTag("transport-compare-$endpoint-zone").performScrollTo().performClick()
                    awaitTag("transport-compare-zone-search")
                    compose.onNodeWithTag("transport-compare-zone-search").performTextReplacement(query)
                    compose.onNodeWithTag("transport-compare-zone-$zone").performScrollTo().performClick()
                }
                fun acceptNoon(index: Int) {
                    compose.onNodeWithTag("transport-compare-time-$index").performScrollTo().performClick()
                    awaitTag("event-picker-time")
                    compose.onNodeWithTag("event-picker-accept").performClick()
                }
                fun chooseArrivalDate(index: Int, monthAndDay: String) {
                    compose.onNodeWithTag("transport-compare-date-$index").performScrollTo().performClick()
                    awaitTag("event-picker-date")
                    // Material exposes each day surface as a button with a full spoken date.
                    val nativeDay = hasText(monthAndDay, substring = true) and hasClickAction() and
                        hasAnyAncestor(hasTestTag("event-picker-date"))
                    compose.onNode(nativeDay).assertIsDisplayed().performClick()
                    compose.onNodeWithTag("event-picker-accept").performClick()
                }

                awaitTag("trip-day-clock-settings")
                compose.onNodeWithTag("trip-day-clock-settings").performClick()
                compose.onNodeWithTag("transport-compare-open").performClick()
                awaitTag("transport-compare-form")
                compose.onNodeWithTag("transport-compare-origin").performTextReplacement("Paris")
                chooseZone("origin", "Paris", "Europe/Paris")
                compose.onNodeWithTag("transport-compare-destination").performScrollTo().performTextReplacement("Tel Aviv")
                chooseZone("destination", "Jerusalem", "Asia/Jerusalem")
                (0..3).forEach { acceptNoon(it) }
                chooseArrivalDate(1, "February 11")
                compose.onNodeWithTag("transport-compare-result").assertDoesNotExist()
                chooseArrivalDate(3, "February 12")

                fun duration(hours: Long) = context.getString(R.string.transport_compare_duration, hours, 0L)
                compose.onNodeWithTag("transport-compare-result").performScrollTo().assertIsDisplayed()
                    .assertTextEquals(context.getString(R.string.transport_compare_result, duration(23), duration(47)))
                compose.onNodeWithTag("transport-compare-shorter").performScrollTo().assertIsDisplayed()
                    .assertTextEquals(context.getString(R.string.transport_compare_shorter, 1, duration(24)))
                compose.onNodeWithTag("transport-option-name-0").performScrollTo().performTextReplacement("Night train")
                val named = context.getString(R.string.transport_option_named, 1, "Night train")
                compose.onNodeWithTag("transport-compare-result").performScrollTo().assertIsDisplayed()
                    .assertTextEquals(context.getString(R.string.transport_option_named_duration, named, duration(23),
                        context.getString(R.string.transport_compare_option, 2), duration(47)))
                compose.onNodeWithTag("transport-compare-shorter").performScrollTo().assertIsDisplayed()
                    .assertTextEquals(context.getString(R.string.transport_option_named_shorter, named, duration(24)))
                compose.onNodeWithTag("transport-compare-close").performClick()
                compose.onNodeWithTag("transport-compare-form").assertDoesNotExist()
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertEquals(booking, dao.event(trip.id, booking.id))
            }
        } finally {
            db.close()
        }
    }
}
