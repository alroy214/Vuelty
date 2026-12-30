package com.vuelty.travel

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.util.Locale
import org.junit.Rule
import org.junit.Test

/**
 * Regression: swipe must page in the untouched default mode (no range switch first), starting
 * on an event card, with the diagonal drift of a real finger. Vertical scrolling must not page.
 * Fixture copied from CalendarLocaleUiTest.fastSwipeFromEventCardPagesEverySurface.
 */
class CalendarSwipeDefaultModeTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun defaultModeDiagonalSwipeFromEventCardPagesBothWays() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("he-IL"))
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(application, TravelDatabase::class.java)
            .allowMainThreadQueries().build()
        val dao = database.travelDao()
        val repository = TripRepository(dao)
        val start = LocalDate.of(2026, 12, 22)
        val original = TripRow(
            "swipe-default", "Swipe fixture", "Kyoto, Japan",
            start.toString(), start.plusDays(13).toString(), false,
        )
        val trip = original.toTrip()
        val event = EventRow(
            trip.id, "gesture-card", "Gesture anchor", start.plusDays(3).toString(),
            "10:00", "11:30", Category.SIGHTSEEING.name, false,
        )
        dao.create(original, listOf(event), emptyList())
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                lateinit var activity: ComponentActivity
                scenario.onActivity { activity = it }
                var density = 1f
                rule.setContent {
                    density = LocalDensity.current.density
                    DeviceConfigurationOverride(
                        DeviceConfigurationOverride.FontScale(1f),
                    ) {
                        TripCalendar(activity, repository, trip, onTrips = {})
                    }
                }
                val second = start.plusDays(4)
                rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                rule.onNodeWithTag("calendar-grid-body")
                    .performTouchInput { swipeUp(durationMillis = 500) }
                rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                val grid = rule.onNodeWithTag("calendar-grid-body")
                    .fetchSemanticsNode().boundsInRoot
                val card = rule.onNodeWithTag("calendar-event-gesture-card")
                    .fetchSemanticsNode().boundsInRoot
                rule.onNodeWithTag("calendar-grid-body").performTouchInput {
                    swipe(
                        start = Offset(card.left - grid.left, card.center.y - grid.top),
                        end = Offset(
                            grid.width - 8f,
                            card.center.y - grid.top + height * 0.25f,
                        ),
                        durationMillis = 500,
                    )
                }
                rule.onNodeWithTag("calendar-grid-date-$second").assertIsSelected()
                rule.onNodeWithTag("calendar-grid-body").performTouchInput {
                    swipe(
                        start = Offset(width - 8f, height * 0.35f),
                        end = Offset(8f, height * 0.6f),
                        durationMillis = 500,
                    )
                }
                rule.onNodeWithTag("calendar-grid-date-$start").assertIsSelected()
                check(density > 0f)
            }
        } finally {
            database.close()
            Locale.setDefault(previous)
        }
    }
}
