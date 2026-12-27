package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OriginalLocalScheduleUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun dateRangeAndPresentationAreIndependent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-choices-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        val start = LocalDate.of(2026, 12, 22)
        val end = start.plusDays(9)
        val trip = Trip(title = "Calendar view fixture", destinations = "Lima", start = start, end = end)
        fun tap(tag: String) = compose.onNodeWithTag(tag).performClick()
        try {
            db.travelDao().create(TripRow(trip.id, trip.title, trip.destinations, start.toString(), end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), emptyList(), emptyList())
            val repository = TripRepository(db.travelDao())
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("calendar-grid-dates").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(3)}").assertIsDisplayed()
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(4)}").assertDoesNotExist()
                val actions = compose.onNodeWithTag("calendar-compact-actions").assertIsDisplayed()
                compose.onNodeWithTag("calendar-assistant-open").assertIsDisplayed()
                compose.onNodeWithTag("calendar-review-selected-day").assertIsDisplayed()
                compose.onNodeWithTag("start-trip-itinerary").assertIsDisplayed()
                compose.onNodeWithTag("calendar-zoom-controls").assertIsDisplayed()
                compose.onNodeWithTag("calendar-month-toggle").assertDoesNotExist()
                val actionBounds = actions.fetchSemanticsNode().boundsInRoot
                val gridBounds = compose.onNodeWithTag("calendar-grid-dates").fetchSemanticsNode().boundsInRoot
                assertTrue("Schedule actions overlap date grid: actions=$actionBounds dates=$gridBounds", actionBounds.bottom <= gridBounds.top)
                val maxActionPx = 120 * context.resources.displayMetrics.density
                assertTrue("Schedule actions exceed 120dp: height=${actionBounds.height} max=$maxActionPx", actionBounds.height <= maxActionPx)
                tap("calendar-date-range")
                compose.onNodeWithTag("calendar-range-dialog").assertIsDisplayed()
                compose.onNodeWithTag("calendar-range-4").assertIsSelected()
                compose.onNodeWithTag("calendar-range-14").assertDoesNotExist()
                compose.onNodeWithTag("calendar-custom-range-input").assertIsDisplayed().assertTextContains("4")
                tap("calendar-range-7")
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(6)}").assertIsDisplayed()
                tap("calendar-view-mode")
                tap("calendar-view-agenda")
                compose.onNodeWithTag("calendar-grid-dates").assertDoesNotExist()
                tap("calendar-date-range")
                tap("calendar-range-1")
                compose.onNodeWithTag("calendar-grid-dates").assertDoesNotExist()
                tap("calendar-date-range")
                tap("calendar-range-7")
                compose.onNodeWithTag("calendar-grid-dates").assertDoesNotExist()
                tap("calendar-view-mode")
                tap("calendar-view-grid")
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(6)}").assertIsDisplayed()
                tap("calendar-date-range")
                tap("calendar-range-1")
                compose.onNodeWithTag("calendar-grid-date-$start").assertIsDisplayed()
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(1)}").assertDoesNotExist()
                compose.onNodeWithTag("calendar-assistant-open").assertIsDisplayed()
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun shortTripStillShowsExactSelectedRangeAndLongRangeCanUseManualHourlyPages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val start = LocalDate.of(2026, 6, 5)
        val end = start.plusDays(3)
        val trip = Trip(title = "Short trip range fixture", destinations = "Prague", start = start, end = end)
        val dao = db.travelDao()
        val original = TripRow(trip.id, trip.title, trip.destinations, start.toString(), end.toString(),
            trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false)
        fun tap(tag: String) = compose.onNodeWithTag(tag).performClick()
        fun visible(tag: String) = try {
            compose.onNodeWithTag(tag).assertIsDisplayed()
        } catch (failure: AssertionError) {
            throw AssertionError("Selected range expected displayed node: $tag", failure)
        }
        fun choose(count: Int) {
            tap("calendar-date-range")
            if (count in listOf(1, 4, 7)) compose.onNodeWithTag("calendar-range-$count").assertIsDisplayed().performClick()
            else {
                compose.onNodeWithTag("calendar-custom-range-input").performTextReplacement(count.toString())
                tap("calendar-custom-range-apply")
            }
        }
        try {
            dao.create(original, emptyList(), emptyList())
            val repository = TripRepository(dao)
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("calendar-grid-dates").fetchSemanticsNodes().isNotEmpty() }
                choose(7)
                val container = compose.onNodeWithTag("calendar-grid-dates").fetchSemanticsNode().boundsInRoot
                val columns = (0L..6L).map { offset ->
                    val node = visible("calendar-grid-date-${start.plusDays(offset)}")
                    if (offset <= 3L) node.assertIsEnabled() else node.assertIsNotEnabled()
                    node.fetchSemanticsNode().boundsInRoot
                }
                assertTrue(columns.all { it.width > 0 && it.left >= container.left && it.right <= container.right })
                assertTrue(columns.map { it.center.x }.distinct().size == 7)
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(7)}").assertDoesNotExist()
                val locale = context.resources.configuration.locales[0]
                val display = CalendarDisplayDates(locale,
                    android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMd"),
                    android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMd"),
                    android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd"),
                    android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEMMMMd"))
                compose.onNodeWithTag("calendar-date-jump").assertTextContains(display.range(start, start.plusDays(6)))
                choose(14)
                visible("calendar-range-compact")
                compose.onNodeWithTag("calendar-month-day-${start.plusDays(4)}").assertIsNotEnabled()
                choose(180)
                visible("calendar-range-long")
                visible("calendar-range-month-$start")
                tap("calendar-date-range")
                 compose.onNodeWithTag("calendar-custom-range-input").performTextReplacement("200")
                tap("calendar-custom-range-apply")
                visible("calendar-range-long")
                compose.onNodeWithTag("calendar-date-jump").assertTextContains(display.range(start, start.plusDays(199), showYear = true))
                tap("calendar-view-mode")
                tap("calendar-view-grid")
                visible("calendar-grid-date-${start.plusDays(6)}")
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(7)}").assertDoesNotExist()
                compose.onNodeWithTag("calendar-date-jump").assertTextContains(display.range(start, start.plusDays(6)))
                choose(14)
                visible("calendar-grid-date-${start.plusDays(6)}")
                compose.onNodeWithTag("calendar-grid-date-${start.plusDays(7)}").assertDoesNotExist()
                compose.onNodeWithTag("calendar-range-compact").assertDoesNotExist()
                tap("calendar-view-mode")
                tap("calendar-view-auto")
                visible("calendar-range-compact")
                choose(7)
                visible("calendar-grid-date-${start.plusDays(6)}")
                assertEquals(original, dao.trip(trip.id))
                assertTrue(dao.events(trip.id).isEmpty())
            }
        } finally { db.close() }
    }

    @Test fun manualRescheduleSavesEarliestKnownClocksAndActualTimesStaySeparateOnOfflineReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "original-clock-${UUID.randomUUID()}.db"
        fun database() = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Schedule fixture", destinations = "Madrid", start = day, end = day)
        val event = Event("plain", "Local lunch", day, LocalTime.of(12, 0), LocalTime.of(13, 0), Category.FOOD)
        val protected = event.copy(id = "booking", title = "Protected appointment", start = LocalTime.of(11, 0),
            end = LocalTime.of(11, 10), locked = true)
        fun Event.row() = EventRow(trip.id, id, title, date.toString(), start.toString(), end?.toString(),
            category.name, location, notes, locked)
        fun click(text: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(text).performClick()
        }
        fun withCalendar(repository: TripRepository, title: String = event.title, block: () -> Unit) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("calendar-grid-date-$day").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("calendar-grid-date-$day").performClick()
                click(title)
                val expand = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
                if (compose.onAllNodes(expand).fetchSemanticsNodes().isNotEmpty()) {
                    compose.onNode(expand).performSemanticsAction(SemanticsActions.Expand)
                }
                block()
            }
        }

        try {
            val seed = database()
            try {
                val dao = seed.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(event.row(), protected.row()), emptyList())
                val repository = TripRepository(dao)
                val actual = EventCompletion.fromPlanned(event).copy(actualStart = LocalTime.of(12, 10), actualEnd = LocalTime.of(12, 55))
                assertTrue(repository.saveEventCompletion(trip.id, event, 0, null, actual))
                assertNull(repository.originalLocalSchedule(trip.id, event.id, 0))
                assertFalse(repository.persistManualClockEdit(trip.id, event.id,
                    CalendarSnapshot(2, listOf(event.copy(start = LocalTime.of(11, 0)), protected)), emptySet()))
                assertNull(repository.originalLocalSchedule(trip.id, event.id, 0))
                withCalendar(repository, protected.title) {
                    compose.onNodeWithText(context.getString(R.string.trip_calendar_locked)).assertIsDisplayed()
                    compose.onNodeWithTag("calendar-event-edit").assertDoesNotExist()
                    compose.onNodeWithTag("event-completion-open").assertDoesNotExist()
                    compose.onNodeWithText("Delete").assertIsDisplayed()
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(protected.row(), dao.event(trip.id, protected.id))
                }
                withCalendar(repository) {
                    compose.onNodeWithTag("calendar-event-edit").assertIsDisplayed()
                    click("Edit")
                    val startField = compose.onNodeWithTag("event-edit-start").performScrollTo()
                    // This fixture verifies schedule persistence, not system keyboard insets.
                    startField.performSemanticsAction(SemanticsActions.SetText) { setText ->
                        assertTrue("The start field did not accept the synthetic value", setText(AnnotatedString("11:30")))
                    }
                    startField.assertTextContains("11:30")
                    compose.onNodeWithText("Save event").performScrollTo().assertIsDisplayed().assertIsEnabled()
                        .performSemanticsAction(SemanticsActions.OnClick)
                    compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                    assertEquals(LocalTime.of(11, 30).toString(), dao.event(trip.id, event.id)?.start)
                    assertEquals(protected.row(), dao.event(trip.id, protected.id))
                }
            } finally { seed.close() }

            val reopened = database()
            try {
                val dao = reopened.travelDao()
                val repository = TripRepository(dao)
                assertEquals(EventCompletion.fromPlanned(event), repository.originalLocalSchedule(trip.id, event.id, 1))
                val again = event.copy(start = LocalTime.of(11, 15))
                assertTrue(repository.persistManualClockEdit(trip.id, event.id,
                    CalendarSnapshot(2, listOf(again, protected)), emptySet()))
                assertEquals(EventCompletion.fromPlanned(event), repository.originalLocalSchedule(trip.id, event.id, 2))
                withCalendar(repository) {
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("event-original-schedule").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("event-original-schedule").assertIsDisplayed()
                    compose.onNodeWithText("Earliest known schedule: 2026-12-15 · 12:00–13:00").assertIsDisplayed()
                    compose.onNodeWithText("Current schedule: 2026-12-15 · 11:15 – 13:00").assertIsDisplayed()
                    compose.onNodeWithText("Actual times entered for 2026-12-15: 12:10–12:55").assertIsDisplayed()
                }
                assertEquals(protected.row(), dao.event(trip.id, protected.id))
                assertTrue(repository.persist(trip.id, CalendarSnapshot(3, listOf(protected)), emptySet()))
                assertNull(dao.meta(originalLocalScheduleKey(trip.id, event.id)))
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }
}
