package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.intl.LocaleList
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class CalendarLocaleUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun frenchDayGridWeekAndTripDatesAreDisplayOnlyAcrossNewYear() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val start = LocalDate.of(2026, 12, 31)
        val end = start.plusDays(6)
        val trip = Trip("french-calendar-labels", "Locale display fixture", "Nantes, France", start, end)
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            val original = TripRow(trip.id, trip.title, trip.destinations, start.toString(),
                end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false)
            dao.create(original, emptyList(), emptyList())
            val repository = TripRepository(dao)
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("fr-FR"))) {
                            MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) }
                        }
                    }
                }
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodes(hasTestTag("calendar-date-jump")).fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithText("31 déc. 2026 – 6 janv. 2027").assertIsDisplayed()
                val dateJump = compose.onNodeWithTag("calendar-date-jump")
                dateJump.assertTextContains("31 déc. 2026 – 3 janv. 2027")
                compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                compose.onNodeWithContentDescription("jeudi 31 décembre 2026").assertIsDisplayed()
                val firstJanuary = start.plusDays(1)
                compose.onNodeWithTag("calendar-grid-date-$firstJanuary").performClick()
                compose.onNodeWithText("vendredi 1 janvier").assertIsDisplayed()
                dateJump.assertTextContains("1 janv.")

                compose.onNodeWithTag("calendar-view-mode").performClick()
                compose.onNodeWithTag("calendar-view-agenda").performClick()
                compose.onNodeWithContentDescription("Next dates").performClick()
                val finalWindowStart = start.plusDays(4)
                compose.onNodeWithTag("calendar-week-day-$finalWindowStart").assertIsSelected()
                dateJump.assertTextContains("4 janv. – 6 janv. 2027")

                dateJump.performClick()
                val first = "calendar-date-option-$start"
                compose.onNodeWithTag("calendar-date-options").performScrollToNode(hasTestTag(first))
                compose.onNodeWithTag(first).assertTextContains("jeudi 31 décembre 2026").performClick()
                dateJump.assertTextContains("31 déc. 2026 – 3 janv. 2027")
                compose.onNodeWithTag("calendar-week-day-$start").assertIsSelected()
                assertEquals(original, dao.trip(trip.id))
                assertTrue(dao.events(trip.id).isEmpty())
            }
        } finally {
            database.close()
        }
    }
}
