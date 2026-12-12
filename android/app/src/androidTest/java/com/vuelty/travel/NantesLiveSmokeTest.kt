package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NantesLiveSmokeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun checksPublishedCastleHoursThroughTheInstalledCalendar() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveNantesCastle") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 13)
        val trip = Trip("live-nantes-castle", "Disposable Nantes smoke", "Nantes, France", day, day)
        val booking = EventRow(trip.id, "keep", "Protected fixture", day.toString(), "14:00", "15:00",
            Category.TRANSIT.name, "", "", true)
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(booking), emptyList())
            assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                // Use the app's real clock and initial composition locals, including the fixed HTTPS reader.
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            TripCalendar(activity, repository, trip, onTrips = {})
                        }
                    }
                }
                fun present(text: String): Boolean =
                    compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                val open = context.getString(R.string.itinerary_preview_open)
                compose.waitUntil(timeoutMillis = 12_000) { present(open) }
                compose.onNodeWithText(open).performClick()
                val action = context.getString(R.string.discovery_nantes_check)
                val published = context.getString(R.string.discovery_published_title)
                val unavailable = context.getString(R.string.discovery_nantes_unverified)
                val review = compose.onNodeWithTag("selected-day-review-list")
                // The saved day and confirmed display zone are loaded asynchronously.
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty() ||
                        runCatching { review.performScrollToNode(hasText(action)); true }.getOrDefault(false)
                }
                compose.onNodeWithText(published).assertDoesNotExist()
                compose.onNodeWithText(action).performClick()
                compose.waitUntil(timeoutMillis = 50_000) { present(published) || present(unavailable) }
                check(!present(unavailable)) {
                    "The installed default HTTPS reader did not confirm the Nantes occurrence; no live proof"
                }
                review.performScrollToNode(hasText(context.getString(R.string.discovery_availability_unverified)))
                compose.onNodeWithText("Noël au Château – Grandir comme la rivière").assertExists()
                compose.onNodeWithText(context.getString(R.string.discovery_published_hours,
                    "10:00 +01:00", "18:00 +01:00", "Europe/Paris")).assertExists()
                compose.onNodeWithText(context.getString(R.string.discovery_published_cutoff, "17:30 +01:00"))
                    .assertExists()
                compose.onNodeWithText(context.getString(R.string.discovery_availability_unverified)).assertExists()
                compose.onNodeWithText(context.getString(R.string.itinerary_approve_confirm)).assertDoesNotExist()
                assertEquals(listOf(booking), dao.events(trip.id))
                assertEquals(1L, dao.trip(trip.id)?.revision)
                android.util.Log.i("VueltyLiveNantes", "Installed calendar confirmed fixed public hours and cutoff; Room unchanged")
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }
}
