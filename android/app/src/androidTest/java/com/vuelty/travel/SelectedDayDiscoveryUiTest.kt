package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectedDayDiscoveryUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun rendersQualifiedPublishedEventWithoutBookingAndClearsStaleEvidence() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 11)
        val now = Instant.parse("2026-12-11T08:00:00Z")
        val zone = ZoneId.of("Europe/Paris")
        val trip = Trip("discovery-preview", "Disposable preview trip", "Nantes, France", day, day)
        val existing = EventRow(trip.id, "kept", "Protected fixture", day.toString(), "15:00", "16:00",
            Category.TRANSIT.name, "", "Keep", true)
        val scope = DayPreviewContext(trip.id, 1, day, zone)
        val key = DiscoveryOccurrenceKey("300001_8", "example-venue", day, zone)
        val listing = """
            {"total_count":1,"results":[{"id_agenda_in":"300001_8","date":"$day","ville":"Nantes",
              "lieu":"Fixture venue","nom":"Disposable published event","heure_debut":"10:00","heure_fin":"12:00",
              "annule":"non","complet":"non","reporte":"non","date_report":null}]}
        """.trimIndent()
        val publisher = ConfirmedDiscoverySchedule(
            key, now.minusSeconds(15), LocalTime.of(10, 30), LocalTime.of(12, 0),
            DiscoveryReservation.Required, LocalTime.of(11, 30),
        )
        fun prepare(
            destination: String = trip.destinations,
            body: String = listing,
            schedule: ConfirmedDiscoverySchedule = publisher,
        ) = prepareNantesSelectedDayDiscovery(
            scope, destination, body, now.minusSeconds(60), "Fixture venue", schedule, now,
        )
        assertNull(prepare(destination = "Paris, France"))
        assertNull(prepare(body = listing.replace("Fixture venue", "Different venue")))
        assertNull(prepare(schedule = publisher.copy(observedAt = now.minusSeconds(900))))
        val eligible = checkNotNull(prepare())
        assertEquals(now.plusSeconds(840), eligible.expiresAt)
        val source = mutableStateOf<SelectedDayDiscoveryInput?>(null)
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(existing), emptyList())
            assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, zone.id))
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CompositionLocalProvider(
                                LocalSelectedDayDiscoveryInput provides source.value,
                                LocalParisGardenReviewRuntime provides ParisGardenReviewRuntime({ now }) {
                                    error("Discovery presentation must not read a provider")
                                },
                            ) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                fun awaitLabel(id: Int) = compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
                }
                awaitLabel(R.string.itinerary_preview_open)
                label(R.string.itinerary_preview_open).performClick()
                awaitLabel(R.string.itinerary_ask_open)
                label(R.string.discovery_published_title).assertDoesNotExist()
                compose.runOnIdle { source.value = eligible.copy(scope = eligible.scope.copy(revision = 0)) }
                label(R.string.discovery_published_title).assertDoesNotExist()

                compose.runOnIdle { source.value = eligible }
                awaitLabel(R.string.discovery_published_title)
                label(R.string.discovery_published_title).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Disposable published event").assertExists()
                compose.onNodeWithText(context.getString(R.string.discovery_published_hours,
                    "10:30 +01:00", "12:00 +01:00", "Europe/Paris")).assertExists()
                label(R.string.discovery_reservation_required).assertExists()
                label(R.string.discovery_availability_unverified).assertExists()
                compose.onNodeWithText(context.getString(R.string.discovery_published_cutoff, "11:30 +01:00"))
                    .assertExists()
                label(R.string.itinerary_approve_confirm).assertDoesNotExist()
                compose.runOnIdle { source.value = eligible.copy(checkedAt = now.minusSeconds(600), expiresAt = now) }
                label(R.string.discovery_published_title).assertDoesNotExist()
                assertEquals(listOf(existing), dao.events(trip.id))
                assertEquals(1L, dao.trip(trip.id)?.revision)
            } finally {
                scenario.close()
            }
        } finally {
            database.close()
        }
    }
}
