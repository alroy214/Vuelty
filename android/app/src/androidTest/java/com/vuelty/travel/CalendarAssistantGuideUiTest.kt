package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsNotEnabled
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarAssistantGuideUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun guideActivityRequiresExplicitSameDayTimesAndReviewBeforeLocalApply() =
        exerciseGuideActivity(findFreeSlot = false)

    @Test fun guideActivityFindsAFreeSlotWithoutMovingABookingOrWritingBeforeApply() =
        exerciseGuideActivity(findFreeSlot = true)

    private fun exerciseGuideActivity(findFreeSlot: Boolean) {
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
            val booking = EventRow(trip.id, "protected-train", "Train reservation", date.toString(),
                "10:00", "11:00", Category.TRANSIT.name, "", "", true)
            val originalEvents = if (findFreeSlot) listOf(booking) else emptyList()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(),
                trip.end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                trip.pace, false), originalEvents, emptyList())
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
                compose.onNodeWithText("Jaffa Clock Tower").performScrollTo().performClick()
                val review = target.getString(R.string.travel_guide_plan_review)
                await(review)
                compose.onNodeWithText(review).assertIsNotEnabled()
                if (findFreeSlot) {
                    compose.onNodeWithText(target.getString(R.string.travel_guide_plan_find_slot))
                        .performScrollTo().performClick()
                    compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:15")
                    compose.onNodeWithTag("guide-activity-duration").performScrollTo().performTextReplacement("45")
                } else {
                    compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:15")
                    compose.onNodeWithTag("guide-activity-end").performScrollTo().performTextReplacement("11:00")
                }
                compose.onNodeWithText(review).performClick()
                await(target.getString(R.string.travel_guide_plan_unverified))
                assertEquals(originalEvents, dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)

                val apply = target.getString(R.string.calendar_assistant_apply)
                compose.onNodeWithText(apply).performScrollTo().performClick()
                compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                val persisted = dao.events(trip.id)
                val draft = persisted.single { it.title == "Jaffa Clock Tower" }
                assertEquals(originalEvents, persisted.filter { it.id != draft.id })
                assertEquals(date.toString(), draft.date)
                assertEquals(if (findFreeSlot) "11:00" else "10:15", draft.start)
                assertEquals(if (findFreeSlot) "11:45" else "11:00", draft.end)
                assertTrue(draft.notes.contains("https://en.wikivoyage.org/wiki/Tel_Aviv/Jaffa"))
                assertEquals(2, calls.get())
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }
}
