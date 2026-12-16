package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedWalkProvenanceUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun reopenedCalendarRouteShowsHistoricalCheckDatesWithoutFetchingOrWriting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "saved-walk-history-${UUID.randomUUID()}.db"
        fun database() = Room.databaseBuilder(context, TravelDatabase::class.java, dbName).build()
        val date = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Offline route fixture", destinations = "Paris, France", start = date, end = date)
        val ids = reviewedParisWalkPairIds(date)
        fun entry(part: String, title: String, start: String, end: String, category: Category, notes: String = ""): EventRow {
            val interval = TravelInterval(
                TravelEndpoint.resolve(date.atTime(LocalTime.parse(start)), parisReviewZone),
                TravelEndpoint.resolve(date.atTime(LocalTime.parse(end)), parisReviewZone))
            return EventRow(trip.id, ids.single { it.endsWith(":$part") }, title,
                date.toString(), start, end, category.name, "Paris fixture", notes, false, TravelIntervalStorage.encode(interval))
        }
        val rows = listOf(
            entry("NELSON", "Garden fixture", "10:00", "10:30", Category.SIGHTSEEING),
            entry("WALK", "Walk fixture", "10:30", "11:15", Category.TRANSIT,
                "Reviewed walking plan (Paris time). No booking or live access guarantee.\n" +
                    "IGN pedestrian estimate checked 2026-12-15T08:30:00Z. Graph: 2026-12-12. 3400.0 m, 2400.0 s.\n" +
                    "Source: ${pinnedMonceauWalkRequest()}"),
            entry("MONCEAU", "Park fixture", "11:15", "12:00", Category.SIGHTSEEING),
        )
        val calls = AtomicInteger()
        val clock = NantesPreviewRuntime({ Instant.parse("2026-12-16T00:00:00Z") }) { _, _, _ ->
            calls.incrementAndGet()
            error("Offline history must not fetch")
        }
        try {
            val seed = database()
            try {
                val dao = seed.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), date.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), rows, emptyList())
                dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, date), parisReviewZone.id))
            } finally {
                seed.close()
            }
            val db = database()
            try {
                val dao = db.travelDao()
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            MaterialTheme {
                                CompositionLocalProvider(
                                    LocalNantesPreviewRuntime provides clock,
                                    LocalOnlineTravelGuide provides OnlineTravelGuide { calls.incrementAndGet(); error("offline") },
                                ) {
                                    TripCalendar(activity, TripRepository(dao), trip, onTrips = {})
                                }
                            }
                        }
                    }
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("calendar-assistant-open").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    input.performTextReplacement("Show my route")
                    input.performImeAction()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("saved-walk-historical").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("saved-walk-historical").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Last checked in Paris: 2026-12-15 at 09:30").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Map data date: 2026-12-12").performScrollTo().assertIsDisplayed()
                    assertEquals(rows, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(0, calls.get())
                }
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }
}
