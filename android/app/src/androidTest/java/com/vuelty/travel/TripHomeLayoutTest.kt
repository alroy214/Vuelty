package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class TripHomeLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val day = LocalDate.of(2026, 12, 11)
    private val trip = Trip("trip-home-fixture", "Nantes weekend fixture", "Nantes, France", day, day.plusDays(2))

    @Test
    fun conciseHomeShowsOneTitleAndOneCreationActionWithNaturalTravelerLabels() {
        val repeated = trip.copy(title = "Peru", destinations = "Peru", travelers = 1, pace = "Balanced")
        withHome(DpSize(360.dp, 640.dp), repeated) { dao, original ->
            assertEquals(1, compose.onAllNodes(hasText("Peru"), useUnmergedTree = true).fetchSemanticsNodes().size)
            compose.onNodeWithText("1 traveler").assertIsDisplayed()
            compose.onNodeWithText("Balanced", substring = true).assertDoesNotExist()
            compose.onNodeWithContentDescription("Create a trip").assertDoesNotExist()
            compose.onNodeWithTag("trip-home-create").assertIsDisplayed().performTouchInput { click() }
            awaitText("Plan your trip")
            assertEquals(original, dao.trip(repeated.id))
        }
        withHome(DpSize(1000.dp, 650.dp), trip.copy(travelers = 2)) { dao, original ->
            compose.onNodeWithText(trip.title).assertIsDisplayed()
            compose.onNodeWithText(trip.destinations).assertIsDisplayed()
            compose.onNodeWithText("2 travelers").assertIsDisplayed()
            compose.onNodeWithTag("trip-home-create").assertIsDisplayed()
            assertEquals(original, dao.trip(trip.id))
        }
    }

    @Test
    fun compactHomeOneOverflowOpensEditAndDeleteConfirmationWithoutChangingTheTrip() {
        withHome(DpSize(360.dp, 640.dp)) { dao, original ->
            val viewport = compose.onNodeWithTag("trip-home-viewport").fetchSemanticsNode().boundsInRoot
            val content = compose.onNodeWithTag("trip-home-content").fetchSemanticsNode().boundsInRoot
            assertTrue(abs(viewport.width - content.width) <= 1f)
            val options = compose.onNodeWithContentDescription("Options for ${trip.title}")
                .assertIsDisplayed()
            compose.onNodeWithText("Edit trip").assertDoesNotExist()
            compose.onNodeWithText("Delete trip").assertDoesNotExist()
            options.performTouchInput { click() }
            compose.onNodeWithText("Edit trip").assertIsDisplayed()
            compose.onNodeWithText("Delete trip").assertIsDisplayed()
            assertEquals(original, dao.trip(trip.id))
            compose.onNodeWithText("Edit trip").performTouchInput { click() }
            awaitText("Plan your trip")
            assertEquals(original, dao.trip(trip.id))
        }
        // A fresh Activity keeps deletion confirmation independent from IME/back behavior of the edit sheet.
        withHome(DpSize(360.dp, 640.dp)) { dao, original ->
            compose.onNodeWithContentDescription("Options for ${trip.title}").performTouchInput { click() }
            compose.onNodeWithText("Delete trip").performTouchInput { click() }
            awaitText("Delete ${trip.title}?")
            assertEquals(original, dao.trip(trip.id))
            compose.onNodeWithText("Cancel").performTouchInput { click() }
            compose.onNodeWithText(trip.title).performTouchInput { click() }
            awaitText("Schedule")
            assertEquals(original, dao.trip(trip.id))
            assertTrue(dao.events(trip.id).isEmpty())
        }
    }

    @Test
    fun normalActivityEditSheetCancelDiscardsTheDraftWithoutSaving() {
        withHome(size = null) { dao, original ->
            compose.onNodeWithContentDescription("Options for ${trip.title}").performTouchInput { click() }
            compose.onNodeWithText("Edit trip").performTouchInput { click() }
            awaitText("Plan your trip")
            compose.onNodeWithText("Trip name").performScrollTo().performTextReplacement("Unsaved rename")
            assertEquals(original, dao.trip(trip.id))
            compose.onNodeWithTag("trip-editor-cancel").performScrollTo().assertIsDisplayed()
                .performTouchInput { click() }
            compose.waitUntil(timeoutMillis = 12_000) {
                compose.onAllNodes(hasText("Plan your trip")).fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(trip.title).assertIsDisplayed()
            assertEquals(original, dao.trip(trip.id))
        }
    }

    @Test
    fun expandedLandscapeHomeCapsAndCentersOnlyTheTripListSurface() {
        withHome(DpSize(1000.dp, 650.dp)) { dao, original ->
            val viewport = compose.onNodeWithTag("trip-home-viewport").fetchSemanticsNode().boundsInRoot
            val content = compose.onNodeWithTag("trip-home-content").fetchSemanticsNode().boundsInRoot
            assertEquals(0.72f, content.width / viewport.width, 0.025f)
            assertEquals(viewport.center.x, content.center.x, 1f)
            compose.onNodeWithText(trip.title).assertIsDisplayed()
            compose.onNodeWithContentDescription("Options for ${trip.title}").assertIsDisplayed()
            assertEquals(original, dao.trip(trip.id))
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 12_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun withHome(size: DpSize?, fixture: Trip = trip, block: (TravelDao, TripRow) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            val row = TripRow(fixture.id, fixture.title, fixture.destinations, fixture.start.toString(), fixture.end.toString(),
                fixture.travelers, fixture.budget, fixture.currency, fixture.interests, fixture.pace, false)
            dao.create(row, emptyList(), emptyList())
            val repository = TripRepository(dao)
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val localTrips = object : TripHomeRepository {
                        override fun load() = repository.trips()
                        override fun create(trip: Trip) = repository.create(trip)
                        override fun edit(trip: Trip) = repository.edit(trip)
                        override fun delete(id: String) = repository.delete(id)
                        override fun demo() = repository.demo()
                    }
                    val localSelection = object : TripSelection {
                        private var selected: String? = null
                        override fun read() = selected
                        override fun write(id: String?) { selected = id }
                    }
                    ViewModelProvider(activity, object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T {
                            require(modelClass == TripHomeViewModel::class.java)
                            return TripHomeViewModel(localTrips, localSelection) as T
                        }
                    })[TripHomeViewModel::class.java]
                    activity.setContent {
                        if (size == null) {
                            MaterialTheme { TripHome(activity, repository) }
                        } else {
                            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                                MaterialTheme { TripHome(activity, repository) }
                            }
                        }
                    }
                }
                awaitText(fixture.title)
                block(dao, row)
            }
        } finally {
            database.close()
        }
    }
}
