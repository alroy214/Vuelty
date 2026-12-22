package com.vuelty.travel

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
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
class CalendarTabsAccessibilityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun touchAndKeyboardMarkExactlyOneActiveTabEvenWhenReselected() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("tabs-trip", "Calendar tabs fixture", "Nantes, France", day, day.plusDays(1))
        val database = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            dao.create(
                TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                emptyList(), emptyList(),
            )
            val repository = TripRepository(dao)
            ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
                activity.onActivity { screen ->
                    screen.setContent { MaterialTheme { TripCalendar(screen, repository, trip, onTrips = {}) } }
                }
                fun tab(index: Int) = compose.onNodeWithTag("trip-tab-$index")
                fun awaitInputFocus() = observeCalendarInputFailure("calendar-tabs-focus") {
                    compose.waitUntil(timeoutMillis = 12_000) {
                        var focused = false
                        activity.onActivity { focused = it.window.decorView.hasWindowFocus() }
                        focused
                    }
                }
                fun assertActive(index: Int) {
                    compose.waitUntil(timeoutMillis = 12_000) {
                        (0..3).all { i ->
                            compose.onAllNodesWithTag("trip-tab-$i").fetchSemanticsNodes().singleOrNull()
                                ?.config?.let { config ->
                                    SemanticsProperties.Selected in config &&
                                        config[SemanticsProperties.Selected] == (i == index)
                                } == true
                        }
                    }
                    for (i in 0..3) {
                        val current = tab(i).assertIsDisplayed()
                            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                        if (i == index) current.assertIsSelected() else current.assertIsNotSelected()
                    }
                    val bounds = tab(index).fetchSemanticsNode().boundsInRoot
                    val indicator = compose.onNodeWithTag("trip-tab-indicator", useUnmergedTree = true)
                        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue(indicator.width > indicator.height)
                    assertTrue(bounds.contains(indicator.center))
                }
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("trip-tab-0")).fetchSemanticsNodes().isNotEmpty()
                }
                awaitInputFocus()
                assertActive(0)
                tab(1).performTouchInput { click() }
                assertActive(1)
                compose.onNodeWithText("Accommodation").assertIsDisplayed()
                tab(1).performTouchInput { click() }
                assertActive(1)
                compose.onNodeWithText("Accommodation").assertIsDisplayed()

                awaitInputFocus()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
                tab(2).performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                compose.waitForIdle()
                assertActive(2)
                compose.onNodeWithText("Trip places").assertIsDisplayed()
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertTrue(dao.events(trip.id).isEmpty())
            }
        } finally {
            database.close()
        }
    }
}
