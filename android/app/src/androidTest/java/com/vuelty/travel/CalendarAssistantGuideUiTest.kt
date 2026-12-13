package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarAssistantGuideUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun askRoutesStraightToOptInGuideWithoutChangingTheTrip() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Private trip title", destinations = "Tel Aviv, Israel",
            start = date, end = date.plusDays(1))
        val calls = AtomicInteger()
        val guide = OnlineTravelGuide { uri ->
            when (calls.getAndIncrement()) {
                0 -> {
                    assertEquals("q=Tel Aviv&limit=5", uri.query)
                    """{"pages":[{"title":"Tel Aviv/Jaffa","key":"Tel_Aviv/Jaffa"}]}"""
                }
                1 -> {
                    assertEquals("action=parse&prop=wikitext&format=json&formatversion=2&page=Tel_Aviv/Jaffa",
                        uri.query)
                    """{"parse":{"title":"Tel Aviv/Jaffa","wikitext":"* {{see | name=Jaffa Clock Tower }}"}}"""
                }
                else -> error("Unexpected travel guide request")
            }
        }
        val db = Room.inMemoryDatabaseBuilder(target, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(),
                trip.end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                trip.pace, false), emptyList(), emptyList())
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalOnlineTravelGuide provides guide) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun await(value: String) {
                    compose.waitUntil(10_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("calendar-assistant-open").performClick()
                val input = compose.onNodeWithTag("calendar-assistant-input")
                input.performTextReplacement("Find things to do")
                input.performImeAction()
                val search = target.getString(R.string.travel_guide_find_activities)
                await(search)
                assertEquals(0, calls.get())
                compose.onNodeWithText(search).performScrollTo().performClick()
                await("Tel Aviv/Jaffa")
                assertEquals(1, calls.get())
                compose.onNodeWithText("Tel Aviv/Jaffa").performScrollTo().performClick()
                await("Jaffa Clock Tower")
                await(target.getString(R.string.travel_guide_verify))
                assertEquals(2, calls.get())
                assertEquals(emptyList<EventRow>(), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }
}
