package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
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

    @Test
    fun fastSwipeFromEventCardPagesSevenDaysInBothDirectionsWithoutWriting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for ((language, rtl) in listOf("en-US" to false, "he-IL" to true)) {
            val start = LocalDate.of(2026, 12, 22)
            val end = start.plusDays(13)
            val trip = Trip("swipe-$language", "Swipe fixture", "Kyoto, Japan", start, end)
            val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
            try {
                val dao = db.travelDao()
                val original = TripRow(trip.id, trip.title, trip.destinations, start.toString(),
                    end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false)
                val event = EventRow(trip.id, "gesture-card", "Gesture anchor", start.plusDays(3).toString(),
                    "10:00", "11:30", Category.OTHER.name, "", "", false)
                dao.create(original, listOf(event), emptyList())
                val repository = TripRepository(dao)
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(language))) {
                                MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) }
                            }
                        }
                    }
                    compose.waitUntil(12_000) {
                        compose.onAllNodes(hasTestTag("calendar-grid-dates")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-date-range").performClick()
                    compose.onNodeWithTag("calendar-range-7").performClick()
                    compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                    val grid = compose.onNodeWithTag("calendar-grid-body")
                    val bounds = grid.fetchSemanticsNode().boundsInRoot
                    val card = compose.onNodeWithText("Gesture anchor").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    val from = Offset(card.center.x - bounds.left, card.center.y - bounds.top)
                    grid.performTouchInput {
                        val targetX = if (rtl) width * 0.95f else width * 0.05f
                        swipe(start = from, end = Offset(targetX, from.y), durationMillis = 220L)
                    }
                    val second = start.plusDays(7)
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    compose.onNodeWithTag("calendar-grid-date-$end").assertIsDisplayed()
                    // Return before the vertical-scroll check so the original event is still in view.
                    grid.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                    compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                    val returnedBounds = grid.fetchSemanticsNode().boundsInRoot
                    val returnedCard = compose.onNodeWithText("Gesture anchor").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    val naturalFrom = Offset(returnedCard.center.x - returnedBounds.left, returnedCard.center.y - returnedBounds.top)
                    grid.performTouchInput {
                        val targetX = width * (if (rtl) 0.95f else 0.05f)
                        val diagonal = minOf(kotlin.math.abs(targetX - naturalFrom.x) * 0.32f, height * 0.12f)
                        val targetY = naturalFrom.y + if (naturalFrom.y < height / 2f) diagonal else -diagonal
                        swipe(start = naturalFrom, end = Offset(targetX, targetY), durationMillis = 650L)
                    }
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    grid.performTouchInput { if (rtl) swipeRight() else swipeLeft() }
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    grid.performTouchInput { swipeUp() }
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    // A natural, mildly diagonal reverse across the body must page only once.
                    grid.performTouchInput {
                        val fromX = width * (if (rtl) 0.85f else 0.15f)
                        val toX = width * (if (rtl) 0.15f else 0.85f)
                        val y = height * 0.5f
                        val dy = minOf(kotlin.math.abs(toX - fromX) * 0.30f, height * 0.15f)
                        swipe(Offset(fromX, y), Offset(toX, y + dy), durationMillis = 650L)
                    }
                    compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                    val staysRail = compose.onNodeWithTag("calendar-grid-stays")
                    staysRail.performTouchInput { if (rtl) swipeRight() else swipeLeft() }
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    staysRail.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                    compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                    val navigation = compose.onNodeWithTag("calendar-week-navigation")
                    navigation.performTouchInput { if (rtl) swipeRight() else swipeLeft() }
                    compose.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                    navigation.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                    compose.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                    // The date chooser is lazy and initially scrolls to the actual selection.
                    // Scroll to the expected row without selecting it, then assert its real state.
                    fun assertSelectedDate(expected: LocalDate, phase: String) {
                        try {
                            compose.onNodeWithTag("calendar-date-jump").performClick()
                            val tag = "calendar-date-option-$expected"
                            compose.onNodeWithTag("calendar-date-options")
                                .performScrollToNode(hasTestTag(tag))
                            compose.onNodeWithTag(tag).assertIsSelected().performClick()
                        } catch (failure: AssertionError) {
                            throw AssertionError("$language $phase expected selected date $expected", failure)
                        }
                    }
                    compose.onNodeWithTag("calendar-grid-date-$start").performClick()
                    val dayBody = compose.onNodeWithTag("calendar-day-body")
                    dayBody.performTouchInput { if (rtl) swipeRight() else swipeLeft() }
                    val tomorrow = start.plusDays(1)
                    assertSelectedDate(tomorrow, "day forward")
                    dayBody.performTouchInput { swipeUp() }
                    assertSelectedDate(tomorrow, "day vertical")
                    dayBody.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                    assertSelectedDate(start, "day reverse")
                    dayBody.performTouchInput { if (rtl) swipeLeft() else swipeRight() }
                    assertSelectedDate(start, "day lower boundary")
                    // Whole-body paging must work in every calendar presentation, not only titles.
                    for ((mode, tag, nextDate) in listOf(
                        Triple("agenda", "calendar-week-agenda", second),
                        Triple("compact", "calendar-range-compact", second),
                        Triple("long", "calendar-range-long", second),
                        Triple("month", "calendar-month-overview", end),
                    )) {
                        compose.onNodeWithTag("calendar-view-mode").performClick()
                        compose.onNodeWithTag("calendar-view-$mode").performClick()
                        val body = compose.onNodeWithTag(tag).assertIsDisplayed()
                        assertSelectedDate(start, "$mode initial")
                        body.performTouchInput {
                            val y = height * 0.55f
                            swipe(Offset(width * (if (rtl) 0.15f else 0.85f), y),
                                Offset(width * (if (rtl) 0.85f else 0.15f), y), durationMillis = 220L)
                        }
                        assertSelectedDate(nextDate, "$mode forward")
                        body.performTouchInput { swipeUp() }
                        assertSelectedDate(nextDate, "$mode vertical")
                        body.performTouchInput {
                            val y = height * 0.55f
                            swipe(Offset(width * (if (rtl) 0.85f else 0.15f), y),
                                Offset(width * (if (rtl) 0.15f else 0.85f), y), durationMillis = 500L)
                        }
                        assertSelectedDate(start, "$mode reverse")
                    }
                    assertEquals(original, dao.trip(trip.id))
                    assertEquals(listOf(event), dao.events(trip.id))
                }
            } finally { db.close() }
        }
    }

    @Test
    fun sevenDayRangeKeepsDatesAndOnlyTripSlotsEditable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (length in listOf(4, 7)) {
            val start = LocalDate.of(2026, 12, 22)
            val end = start.plusDays(length.toLong() - 1)
            val trip = Trip("neutral-grid-$length", "Calendar fixture", "Kyoto, Japan", start, end)
            val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
            try {
                val dao = db.travelDao()
                val row = TripRow(trip.id, trip.title, trip.destinations, start.toString(), end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false)
                dao.create(row, emptyList(), emptyList())
                val repo = TripRepository(dao)
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en-US"))) {
                                MaterialTheme { TripCalendar(activity, repo, trip, onTrips = {}) }
                            }
                        }
                    }
                    compose.waitUntil(12_000) {
                        compose.onAllNodes(hasTestTag("calendar-grid-dates")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-date-range").performClick()
                    compose.onNodeWithTag("calendar-range-7").performClick()
                    for (offset in 0L..6L) {
                        val date = start.plusDays(offset)
                        val header = compose.onNodeWithTag("calendar-grid-date-$date").assertIsDisplayed()
                        val slot = compose.onNodeWithTag("calendar-grid-slot-$date-10:00")
                        if (date <= end) {
                            header.assertIsEnabled()
                            slot.assertExists().assertHasClickAction()
                        } else {
                            header.assertIsNotEnabled().assertContentDescriptionContains("Outside this trip", substring = true)
                            slot.assertDoesNotExist()
                        }
                    }
                    compose.onNodeWithTag("calendar-grid-date-${start.plusDays(7)}").assertDoesNotExist()
                    assertEquals(row, dao.trip(trip.id))
                    assertTrue(dao.events(trip.id).isEmpty())
                }
            } finally { db.close() }
        }
    }

}
