package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EventCompletionRoomTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun completionResourcesUseHebrewAndSpanishAndKeepOvernightEndpointsOrdered() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun text(language: String, label: CompletionLabel, vararg values: String): String {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(Locale.forLanguageTag(language))
            return eventCompletionText(context.createConfigurationContext(config), label, *values)
        }
        assertEquals("רישום השלמה", text("he", CompletionLabel.OPEN))
        assertEquals("Registrar finalización", text("es", CompletionLabel.OPEN))
        assertEquals("השעות בפועל: מ־\u20662026-12-15 23:50\u2069 עד \u20662026-12-16 00:15\u2069",
            text("he", CompletionLabel.ACTUAL_DATES, "2026-12-15", "23:50", "2026-12-16", "00:15"))
    }

    @Test fun explicitCompletionPersistsWithoutChangingPlainScheduleOrProtectedBooking() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "completion-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, file).build()
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Local fixture", destinations = "Madrid", start = day, end = day)
        val event = Event("fixture-ordinary", "Lunch plan", day, LocalTime.of(12, 0), LocalTime.of(13, 0), Category.FOOD)
        val protected = event.copy(id = "fixture-booking", title = "Protected booking", start = LocalTime.of(14, 0),
            end = LocalTime.of(15, 0), locked = true)
        fun Event.row() = EventRow(trip.id, id, title, date.toString(), start.toString(), end?.toString(),
            category.name, location, notes, locked)
        try {
            val seed = open()
            try {
                val dao = seed.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(event.row(), protected.row()), emptyList())
                val repo = TripRepository(dao)
                assertFalse(repo.saveEventCompletion(trip.id, protected, 0, null, EventCompletion.fromPlanned(protected)))
                assertFalse(repo.saveEventCompletion(trip.id, event, 1, null, EventCompletion.fromPlanned(event)))
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            MaterialTheme { EventCompletionEntry(repo, trip.id, event, revision = 0) }
                        }
                    }
                    fun await(text: String) = compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("event-completion-open").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("event-completion-open").performClick()
                    compose.onNodeWithTag("event-actual-start").performScrollTo().performTextReplacement("12:10")
                    compose.onNodeWithText("Cancel").performClick()
                    // The dialog title and the underlying button share "Record completion".
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("event-actual-start").fetchSemanticsNodes().isEmpty()
                    }
                    assertNull(repo.eventCompletion(trip.id, event.id, 0))
                    compose.onNodeWithTag("event-completion-open").assertIsDisplayed().performClick()
                    val blankClock = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))
                    compose.onNodeWithTag("event-actual-start").assert(blankClock)
                    compose.onNodeWithTag("event-actual-end").assert(blankClock)
                    compose.onNodeWithText("Save completion").assertIsDisplayed().assertIsEnabled().performClick()
                    await("No actual times entered.")
                    assertEquals(EventCompletion.fromPlanned(event), repo.eventCompletion(trip.id, event.id, 0))
                    compose.onNodeWithTag("event-completion-open").performClick()
                    compose.onNodeWithTag("event-actual-start").performScrollTo().performTextReplacement("23:50")
                    compose.onNodeWithTag("event-actual-end").performScrollTo().performTextReplacement("00:15")
                    compose.onNodeWithTag("event-actual-end-date").performScrollTo().performTextReplacement("2026-12-16")
                    compose.onNodeWithText("Save completion").performClick()
                    await("Actual times entered: 2026-12-15 23:50 → 2026-12-16 00:15")
                    compose.onNodeWithText("Scheduled when recorded: 2026-12-15 · 12:00–13:00").assertIsDisplayed()
                }
                assertEquals(listOf(event.row(), protected.row()), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
            } finally { seed.close() }
            val reopened = open()
            try {
                val dao = reopened.travelDao()
                val repo = TripRepository(dao)
                val recorded = EventCompletion.fromPlanned(event).copy(actualStart = LocalTime.of(23, 50), actualEnd = LocalTime.of(0, 15),
                    actualStartDate = day, actualEndDate = day.plusDays(1))
                assertEquals(recorded, repo.eventCompletion(trip.id, event.id, 0))
                assertNull(EventCompletion.decode(recorded.copy(actualEndDate = day).encode()))
                val oldFormat = EventCompletion.fromPlanned(event).copy(
                    actualStart = LocalTime.of(12, 10), actualEnd = LocalTime.of(12, 55),
                )
                assertEquals(oldFormat, EventCompletion.decode(oldFormat.encode()))
                val changed = event.copy(start = LocalTime.of(11, 30))
                assertTrue(repo.persist(trip.id, CalendarSnapshot(1, listOf(changed, protected)), emptySet()))
                assertEquals(recorded, repo.eventCompletion(trip.id, event.id, 1))
                assertEquals(protected.row(), dao.event(trip.id, protected.id))
                assertTrue(repo.persist(trip.id, CalendarSnapshot(2, listOf(protected)), emptySet()))
                assertNull(dao.meta(eventCompletionKey(trip.id, event.id)))
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }
}
