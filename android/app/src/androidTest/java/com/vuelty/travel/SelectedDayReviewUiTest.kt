package com.vuelty.travel

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectedDayReviewUiTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val day = LocalDate.of(2026, 12, 11)
    private val now = Instant.parse("2026-12-11T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val trip = Trip("review-ui-test", "Disposable Paris UI trip", "Paris, France", day, day.plusDays(1))
    private val bookingDate = day.plusDays(1)
    private val start = "11:00"
    private val end = "11:30"
    private val booking = EventRow(
        tripId = trip.id, id = "protected-fixture", title = "Confirmed fixture booking",
        date = bookingDate.toString(), start = start, end = end, category = Category.TRANSIT.name,
        location = "Fixture station", notes = "Unchanged", locked = true,
        travelTiming = "1|${bookingDate}T$start|Europe/Paris|+01:00|${bookingDate}T$end|Europe/Paris|+01:00",
    )

    @Test
    fun gridAllowsMidnightAndLateSlotsAndRemembersPositionAfterDayView() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "full-day-grid-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                    trip.pace, false), emptyList(), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Scrolling must not contact any provider")
                }) {
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    val jump = compose.onNodeWithTag("calendar-hour-jump")
                    jump.performClick()
                    awaitText("Jump to hour").assertIsDisplayed()
                    awaitText("Cancel").performClick()
                    for ((hour, time) in listOf(0 to "00:00", 23 to "23:30")) {
                        jump.performClick()
                        val target = "calendar-hour-option-$hour"
                        compose.onNodeWithTag("calendar-hour-options").performScrollToNode(hasTestTag(target))
                        compose.onNodeWithTag(target).performClick()
                        compose.onNodeWithTag("calendar-grid-slot-$day-$time").assertIsDisplayed()
                        compose.onNodeWithTag("calendar-grid-slot-$day-$time")
                            .performScrollTo().assertIsDisplayed()
                        selectView("day")
                        awaitText("No events").assertIsDisplayed()
                        selectView("grid")
                        compose.onNodeWithTag("calendar-grid-slot-$day-$time")
                            .assertIsDisplayed()
                    }
                    assertEquals(emptyList<EventRow>(), dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun eventPickersKeepDraftLocalUntilExplicitSaveAndCancelLeavesRoomUntouched() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-event-pickers-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                    trip.pace, false), listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Local event pickers must not call external providers")
                }) {
                    var phase = "initial calendar date range"
                    try {
                        awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                        fun openEditor() {
                            compose.onNodeWithTag("calendar-grid-slot-$day-23:30")
                                .performScrollTo().assertIsDisplayed().performClick()
                            awaitText("Event editor").assertIsDisplayed()
                            compose.onNodeWithText("Live preview").assertDoesNotExist()
                            compose.onNodeWithTag("event-edit-date").assertExists()
                            compose.onNodeWithTag("event-edit-start").assertExists()
                            compose.onNodeWithTag("event-edit-end").assertExists()
                            compose.onNodeWithText("Location").assertExists()
                            compose.onNodeWithText("Notes").assertExists()
                            compose.onNodeWithText("Save event").assertExists()
                        }
                        fun open(field: String) {
                            compose.onNodeWithTag("event-picker-open-$field").performScrollTo().performClick()
                        }
                        fun dateCell(value: LocalDate) = compose.onNode(
                            hasAnyAncestor(hasTestTag("event-picker-date")) and hasClickAction() and
                                (hasText("December ${value.dayOfMonth}", substring = true) or
                                    hasContentDescription("December ${value.dayOfMonth}", substring = true)),
                        )
                        fun chooseMinute(field: String, old: String, next: String) {
                            open(field)
                            compose.onNodeWithTag("event-picker-time-mode").performClick()
                            compose.onNode(
                                hasAnyAncestor(hasTestTag("event-picker-time")) and hasSetTextAction() and hasText(old),
                                useUnmergedTree = true,
                            ).performTextReplacement(next)
                        }

                        phase = "first editor opening"
                        openEditor()
                        phase = "first date picker"
                        open("date")
                        awaitText("Choose event date").assertIsDisplayed()
                        dateCell(bookingDate.plusDays(1)).assertIsNotEnabled()
                        dateCell(bookingDate).assertIsEnabled().performClick()
                        compose.onNodeWithTag("event-picker-cancel").performClick()
                        compose.onNodeWithTag("event-edit-date").assertTextContains(day.toString())
                        chooseMinute("start", "30", "45")
                        compose.onNodeWithTag("event-picker-accept").performClick()
                        compose.onNodeWithTag("event-edit-start").assertTextContains("23:45")
                        assertUnchanged(dao)
                        phase = "cancel first draft"
                        awaitText("Cancel").performScrollTo().performClick()
                        assertUnchanged(dao)

                        phase = "second editor opening after cancel"
                        openEditor()
                        phase = "second date picker"
                        open("date")
                        awaitText("Choose event date").assertIsDisplayed()
                        dateCell(bookingDate.plusDays(1)).assertIsNotEnabled()
                        dateCell(bookingDate).assertIsEnabled().performClick()
                        compose.onNodeWithTag("event-picker-accept").performClick()
                        compose.onNodeWithTag("event-edit-date").assertTextContains(bookingDate.toString())
                        chooseMinute("start", "30", "45")
                        compose.onNodeWithTag("event-picker-accept").performClick()
                        chooseMinute("end", "45", "55")
                        compose.onNodeWithTag("event-picker-accept").performClick()
                        compose.onNodeWithTag("event-edit-end").assertTextContains("23:55")
                        val titleField = compose.onNodeWithTag("event-edit-title").performScrollTo()
                        titleField.performTextReplacement("Picker fixture event")
                        titleField.assertTextContains("Picker fixture event").performImeAction()
                        compose.onNode(hasText("Picker fixture event") and hasClickAction() and !hasSetTextAction())
                            .assertDoesNotExist()
                        assertUnchanged(dao)
                        phase = "save event control"
                        awaitText("Save event").performScrollTo().assertIsDisplayed().performClick()
                        phase = "saved Room revision becomes one"
                        compose.waitUntil(timeoutMillis = 12_000) { dao.trip(trip.id)?.revision == 1L }
                        val saved = dao.events(trip.id).single { it.title == "Picker fixture event" }
                        assertEquals(bookingDate.toString(), saved.date)
                        assertEquals("23:45", saved.start)
                        assertEquals("23:55", saved.end)
                        assertEquals(booking, dao.event(trip.id, booking.id))
                    } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                        throw AssertionError("Event picker regression timed out at $phase", timeout)
                    }
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun clearingAnOptionalEndIsDraftOnlyUntilEventSave() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-clear-end-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                    trip.pace, false), listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Clearing an end time must not contact a provider")
                }) {
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    fun openAndClear() {
                        compose.onNodeWithContentDescription("Add event").performClick()
                        awaitText("Event editor").assertIsDisplayed()
                        compose.onNodeWithTag("event-edit-end").assertTextContains("13:00")
                        val clear = compose.onNodeWithTag("event-edit-clear-end")
                        clear.performScrollTo().assertIsDisplayed().performClick()
                        clear.assertDoesNotExist()
                        assertUnchanged(dao)
                    }
                    openAndClear()
                    awaitText("Cancel").performScrollTo().performClick()
                    assertUnchanged(dao)
                    openAndClear()
                    compose.onNodeWithTag("event-edit-title").performScrollTo()
                        .performTextReplacement("No fixed ending")
                    awaitText("Save event").performScrollTo().performClick()
                    compose.waitUntil(timeoutMillis = 12_000) { dao.trip(trip.id)?.revision == 1L }
                    val saved = dao.events(trip.id).single { it.title == "No fixed ending" }
                    assertEquals(day.toString(), saved.date)
                    assertEquals("12:00", saved.start)
                    assertNull(saved.end)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun lateSlotOpensAndSavesOnlyAfterConfirmation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "late-local-slot-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                        trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(booking), emptyList(),
                )
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Local editing must not read external sources")
                }) {
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    fun openLateSlot() {
                        compose.onNodeWithTag("calendar-grid-slot-$day-23:30")
                            .performScrollTo().assertIsDisplayed().performClick()
                        awaitText("Event editor").assertIsDisplayed()
                        compose.onNodeWithTag("event-edit-start").performScrollTo()
                            .assertTextContains("23:30")
                    }
                    openLateSlot()
                    compose.onNodeWithTag("event-edit-title").performScrollTo().performTextReplacement("Discard me")
                    awaitText("Cancel").performScrollTo().assertIsDisplayed().performClick()
                    assertUnchanged(dao)
                    openLateSlot()
                    val titleField = compose.onNodeWithTag("event-edit-title").performScrollTo()
                    titleField.performTextReplacement("Late local plan")
                    titleField.assertTextContains("Late local plan").performImeAction()
                    awaitText("Save event").performScrollTo().assertIsDisplayed().performClick()
                    compose.waitUntil(12_000) { compose.onAllNodesWithText("Event editor").fetchSemanticsNodes().isEmpty() }
                    val event = dao.events(trip.id).single { it.title == "Late local plan" }
                    assertEquals(day.toString(), event.date)
                    assertEquals("23:30", event.start)
                    assertNull(event.end)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun reviewedFixtureVisitRequiresConfirmationAndTimeEditKeepsHistoricalSourceOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "selected-day-ui-${UUID.randomUUID()}.db"
        val requests = AtomicInteger(0)
        val evidence = OfficialParisGardenHours(clock) {
            requests.incrementAndGet()
            officialPageFixture()
        }
        try {
            withDatabase(context, databaseName) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(
                        trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                        trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false,
                    ), listOf(booking), emptyList(),
                )
                withCalendar(database, ParisGardenReviewRuntime(clock::instant, evidence::read)) {
                    awaitText("4 days").assertIsDisplayed()
                    awaitText("Fri, Dec 11").assertIsDisplayed()
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_preview_title).assertIsDisplayed()
                    await(R.string.itinerary_preview_back_to_schedule).performClick()
                    awaitText("4 days").assertIsDisplayed()
                    awaitText("Fri, Dec 11").assertIsDisplayed()
                    assertEquals(0, requests.get())
                    assertUnchanged(dao)
                    openDay()
                    compose.onNodeWithContentDescription("Next dates").performClick()
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_paris_unsupported_day).assertIsDisplayed()
                    assertTrue(compose.onAllNodesWithText(
                        context.getString(R.string.itinerary_garden_check)).fetchSemanticsNodes().isEmpty())
                    await(R.string.itinerary_preview_back_to_schedule).performClick()
                    compose.onNodeWithContentDescription("Previous dates").performClick()
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_preview_title).assertIsDisplayed()
                    assertEquals(0, requests.get())
                    awaitText(context.getString(R.string.itinerary_garden_visit_length_minutes, 45L))
                        .performScrollTo().performClick()
                    assertEquals(0, requests.get())
                    assertUnchanged(dao)
                    await(R.string.itinerary_garden_check).performScrollTo().performClick()
                    await(R.string.itinerary_garden_source).assertIsDisplayed()
                    await(R.string.itinerary_garden_published_hours)
                    compose.onNodeWithTag("selected-day-review-list").performScrollToNode(
                        hasText(context.getString(R.string.itinerary_preview_walk_in))
                    )
                    await(R.string.itinerary_preview_walk_in).assertIsDisplayed()
                    assertEquals(1, requests.get())
                    assertUnchanged(dao)

                    chooseReview(context)
                    assertUnchanged(dao)
                    await(R.string.itinerary_approve_cancel).performClick()
                    assertUnchanged(dao)

                    chooseReview(context)
                    await(R.string.itinerary_approve_confirm).performClick()
                    await(R.string.itinerary_preview_open).assertIsDisplayed()
                    await(R.string.itinerary_garden_title).assertIsDisplayed()

                    val saved = dao.event(trip.id, reviewedGardenEventId(day))
                    assertNotNull(saved)
                    assertEquals("10:05", saved!!.start)
                    assertEquals("10:50", saved.end)
                    assertTrue(saved.notes.contains(parisGardenSource.toString()))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(2, dao.events(trip.id).size)
                }
            }

            val offlineAttempts = AtomicInteger(0)
            val offline = ParisGardenReviewRuntime(clock::instant) {
                offlineAttempts.incrementAndGet()
                error("The offline reopen must not use the provider")
            }
            withDatabase(context, databaseName) { database ->
                withCalendar(database, offline) {
                    openDay()
                    await(R.string.itinerary_garden_title).performClick()
                    await(R.string.itinerary_saved_visit_source_heading).assertIsDisplayed()
                    compose.onNodeWithText(parisGardenSource.toString(), substring = true).assertIsDisplayed()
                    compose.onNodeWithText(now.toString(), substring = true).assertIsDisplayed()
                    val dao = database.travelDao()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(2, dao.events(trip.id).size)
                    awaitText("Edit").performClick()
                    await(R.string.itinerary_edit_saved_visit).assertIsDisplayed()
                    compose.onNodeWithTag("reviewed-visit-start").performTextReplacement("10:50")
                    compose.onNodeWithTag("reviewed-visit-end").performTextReplacement("11:20")
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    await(R.string.itinerary_edit_saved_visit_save).performScrollTo().performClick()
                    awaitText("10:50–11:20").assertIsDisplayed()
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                }
            }
            withDatabase(context, databaseName) { database ->
                withCalendar(database, offline) {
                    openDay()
                    awaitText("10:50–11:20").assertIsDisplayed()
                    await(R.string.itinerary_garden_title).performClick()
                    await(R.string.itinerary_saved_visit_source_heading).assertIsDisplayed()
                    compose.onNodeWithText(parisGardenSource.toString(), substring = true).assertIsDisplayed()
                    compose.onNodeWithText("The original source does not verify the edited time.", substring = true)
                        .assertExists()
                    assertEquals(0, offlineAttempts.get())
                    val dao = database.travelDao()
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(2, dao.events(trip.id).size)
                }
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun unrelatedAndAmbiguousDestinationsNeverShowParisProviderControls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (destination in listOf("Madrid, Spain", "Paris, Texas", "Paris")) {
            val databaseName = "selected-day-scope-${UUID.randomUUID()}.db"
            try {
                withDatabase(context, databaseName) { database ->
                    val out = trip.copy(destinations = destination)
                    database.travelDao().create(
                        TripRow(out.id, out.title, out.destinations, day.toString(), bookingDate.toString(),
                            out.travelers, out.budget, out.currency, out.interests, out.pace, false),
                        listOf(booking), emptyList(),
                    )
                    val requests = AtomicInteger(0)
                    withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                        requests.incrementAndGet()
                        error("No provider call is permitted for this destination")
                    }, out) {
                        await(R.string.itinerary_preview_open).performClick()
                        await(R.string.itinerary_paris_unsupported_destination).assertIsDisplayed()
                        assertTrue(compose.onAllNodesWithText(context.getString(R.string.itinerary_garden_check)).fetchSemanticsNodes().isEmpty())
                        assertTrue(compose.onAllNodesWithText(context.getString(R.string.itinerary_walk_check)).fetchSemanticsNodes().isEmpty())
                        assertEquals(0, requests.get())
                        assertUnchanged(database.travelDao())
                    }
                }
            } finally {
                context.deleteDatabase(databaseName)
            }
        }
    }

    @Test
    fun zoomControlsWorkWithKeyboardAndTouchAndKeepEachDisplayModeIntact() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-scale-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                    trip.pace, false), listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Changing the calendar scale must not call any provider")
                }) {
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    val increase = compose.onNodeWithTag("calendar-zoom-in")
                    val decrease = compose.onNodeWithTag("calendar-zoom-out")
                    val reset = compose.onNodeWithTag("calendar-zoom-reset")
                    fun checkPercent(n: Int) = reset.assertTextContains(
                        java.text.NumberFormat.getPercentInstance(context.resources.configuration.locales[0])
                            .format(n / 100.0),
                    )
                    checkPercent(100).assertIsNotEnabled()
                    compose.onNodeWithTag("calendar-hour-jump").performClick()
                    compose.onNodeWithTag("calendar-hour-options").performScrollToNode(hasTestTag("calendar-hour-option-8"))
                    compose.onNodeWithTag("calendar-hour-option-8").performClick()
                    val instrumentation = InstrumentationRegistry.getInstrumentation()
                    // A physical Tab exits Android touch mode before requesting keyboard focus.
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
                    increase.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                    compose.waitForIdle()
                    observeCalendarInputFailure("calendar-zoom-enter") {
                        checkPercent(120).assertIsEnabled()
                    }
                    compose.onNodeWithTag("calendar-hour-jump").performClick()
                    compose.onNodeWithTag("calendar-hour-option-8").assertIsSelected().performClick()
                    selectView("day")
                    reset.assertDoesNotExist()
                    selectView("grid")
                    checkPercent(120)
                    selectView("agenda")
                    reset.assertDoesNotExist()
                    selectView("grid")
                    checkPercent(120)

                    repeat(3) { increase.performTouchInput { click() } }
                    checkPercent(200)
                    increase.assertIsNotEnabled()
                    repeat(6) { decrease.performTouchInput { click() } }
                    checkPercent(75)
                    decrease.assertIsNotEnabled()
                    reset.performClick()
                    checkPercent(100).assertIsNotEnabled()
                    compose.onNodeWithTag("calendar-hour-jump").performClick()
                    compose.onNodeWithTag("calendar-hour-options")
                        .performScrollToNode(hasTestTag("calendar-hour-option-8"))
                    compose.onNodeWithTag("calendar-hour-option-8").performClick()
                    val grid = compose.onNodeWithTag("calendar-grid-body")
                    val time = compose.onNode(hasText("10:00") and hasAnyAncestor(hasTestTag("calendar-grid-body")))
                    fun clockOffset(): Float = time.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top -
                        grid.fetchSemanticsNode().boundsInRoot.top
                    val focalY = clockOffset()
                    grid.performTouchInput {
                        val step = width * 0.08f
                        pinch(
                            Offset(center.x - step, focalY), Offset(center.x + step, focalY),
                            Offset(center.x - step * 3.5f, focalY), Offset(center.x + step * 3.5f, focalY),
                        )
                    }
                    checkPercent(200).assertIsEnabled()
                    val after = clockOffset()
                    val tolerance = 6 * context.resources.displayMetrics.density
                    assertTrue("10:00 moved from $focalY to $after px", kotlin.math.abs(after - focalY) <= tolerance)
                    compose.onNodeWithTag("calendar-grid-date-$day").assertIsSelected()
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun weekAgendaClipsTripPagesAndOpensSelectedDayWithoutSaving() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-week-${UUID.randomUUID()}.db"
        val last = day.plusDays(5)
        val selectedTrip = trip.copy(end = last)
        val stay = StayRow(trip.id, "week-stay", "Saved week hotel", day.toString(), last.toString(), "", "")
        val requests = AtomicInteger(0)
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(selectedTrip.id, selectedTrip.title, selectedTrip.destinations, day.toString(), last.toString(),
                        selectedTrip.travelers, selectedTrip.budget, selectedTrip.currency, selectedTrip.interests,
                        selectedTrip.pace, false), listOf(booking), listOf(stay),
                )
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    requests.incrementAndGet()
                    error("Viewing Week must not call providers")
                }, selectedTrip) {
                    selectView("agenda")
                    val week = compose.onNodeWithTag("calendar-week-agenda").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-week-day-$day").assertIsSelected()
                    val firstStay = "calendar-week-stay-$day-${stay.id}"
                    week.performScrollToNode(hasTestTag(firstStay))
                    compose.onNodeWithTag(firstStay).assertTextContains("Overnight stay: ${stay.name}")
                    compose.onNodeWithContentDescription("Previous dates").assertIsNotEnabled()
                    compose.onNodeWithContentDescription("Next dates").assertIsEnabled()
                    week.performTouchInput { swipeLeft() }
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    compose.onNodeWithTag("calendar-week-day-$day").assertDoesNotExist()
                    val lastNight = "calendar-week-stay-${last.minusDays(1)}-${stay.id}"
                    week.performScrollToNode(hasTestTag(lastNight))
                    compose.onNodeWithTag(lastNight).assertIsDisplayed()
                    val target = "calendar-week-day-$last"
                    week.performScrollToNode(hasTestTag(target))
                    compose.onNodeWithTag("calendar-week-day-${last.minusDays(1)}").assertIsSelected()
                    compose.onNodeWithTag(target).performClick()
                    compose.onNodeWithTag("calendar-week-agenda").assertDoesNotExist()
                    compose.onNodeWithTag("calendar-day-stay-${stay.id}").assertDoesNotExist()
                    awaitText("Wed, Dec 16").assertIsDisplayed()
                    selectView("grid")
                    compose.onNodeWithTag("calendar-grid-date-$last").assertIsSelected()
                    selectView("agenda")
                    compose.onNodeWithTag("calendar-week-agenda").assertIsDisplayed()
                    assertEquals(0, requests.get())
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun monthViewPagesAtTripBoundsAndOpensDayWithoutSaving() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-month-${UUID.randomUUID()}.db"
        val last = day.plusMonths(1).withDayOfMonth(4)
        val selectedTrip = trip.copy(end = last)
        val checkIn = last.minusDays(5)
        val stay = StayRow(trip.id, "month-stay", "Overnight fixture", checkIn.toString(), last.toString(), "", "")
        val overnight = hasContentDescription("overnight stay", substring = true)
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(selectedTrip.id, selectedTrip.title, selectedTrip.destinations, day.toString(), last.toString(),
                        selectedTrip.travelers, selectedTrip.budget, selectedTrip.currency, selectedTrip.interests,
                        selectedTrip.pace, false), listOf(booking), listOf(stay),
                )
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Viewing Month must not call providers")
                }, selectedTrip) { recreate ->
                    selectView("month")
                    val month = compose.onNodeWithTag("calendar-month-overview").assertIsDisplayed()
                    month.performScrollToNode(hasTestTag("calendar-month-day-$day"))
                    compose.onNodeWithTag("calendar-month-day-$day").assertIsSelected()
                    compose.onNodeWithContentDescription("Previous dates").assertIsNotEnabled()
                    val checkInTag = "calendar-month-day-$checkIn"
                    month.performScrollToNode(hasTestTag(checkInTag))
                    compose.onNode(hasTestTag(checkInTag) and overnight).assertIsDisplayed()
                    compose.onNodeWithContentDescription("Next dates").assertIsEnabled()
                    month.performTouchInput { swipeLeft() }
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    month.performTouchInput { swipeLeft() }
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    recreate()
                    compose.onNodeWithTag("calendar-month-overview").assertIsDisplayed()
                    val lastNight = "calendar-month-day-${last.minusDays(1)}"
                    month.performScrollToNode(hasTestTag(lastNight))
                    compose.onNode(hasTestTag(lastNight) and overnight).assertIsDisplayed()
                    compose.onNodeWithTag(lastNight).performClick()
                    compose.onNodeWithTag("calendar-day-stay-${stay.id}").assertIsDisplayed()
                    awaitText(stay.name).assertIsDisplayed()
                    selectView("month")
                    val target = "calendar-month-day-$last"
                    month.performScrollToNode(hasTestTag(target))
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    compose.onNodeWithTag("calendar-month-day-${last.plusDays(1)}").assertDoesNotExist()
                    compose.onNode(hasTestTag(target) and overnight).assertDoesNotExist()
                    compose.onNodeWithTag(target).performClick()
                    compose.onNodeWithTag("calendar-day-stay-${stay.id}").assertDoesNotExist()
                    compose.onNodeWithTag("calendar-month-overview").assertDoesNotExist()
                    awaitText("Mon, Jan 4").assertIsDisplayed()
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun partialLastPageKeepsSelectedDayAndSwipesBackToOriginalBlock() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-grid-pages-${UUID.randomUUID()}.db"
        val sixDays = trip.copy(end = day.plusDays(5))
        val requests = AtomicInteger(0)
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(sixDays.id, sixDays.title, sixDays.destinations, day.toString(), sixDays.end.toString(),
                        sixDays.travelers, sixDays.budget, sixDays.currency, sixDays.interests, sixDays.pace, false),
                    listOf(booking), emptyList(),
                )
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    requests.incrementAndGet()
                    error("Paging must not contact any provider")
                }, sixDays) {
                    awaitText("Dec 11 – Dec 14").assertIsDisplayed()
                    compose.onNodeWithContentDescription("Previous dates").assertIsNotEnabled()
                    compose.onNodeWithContentDescription("Next dates").assertIsEnabled()
                    val grid = compose.onNodeWithTag("calendar-grid-body")
                    grid.performTouchInput { swipeUp() }
                    awaitText("Dec 11 – Dec 14").assertIsDisplayed()
                    grid.performTouchInput { swipeLeft() }
                    awaitText("Dec 15 – Dec 16").assertIsDisplayed()
                    awaitText("Tue, Dec 15").assertIsDisplayed()
                    val header = compose.onNodeWithTag("calendar-grid-dates").fetchSemanticsNode().boundsInRoot
                    val firstDate = compose.onNodeWithTag("calendar-grid-date-${day.plusDays(4)}").assertIsSelected()
                    val lastDate = compose.onNodeWithTag("calendar-grid-date-${sixDays.end}")
                    val firstBounds = firstDate.fetchSemanticsNode().boundsInRoot
                    val lastBounds = lastDate.fetchSemanticsNode().boundsInRoot
                    assertTrue(firstBounds.width > header.width * 0.35f)
                    assertTrue(lastBounds.width > header.width * 0.35f)
                    assertTrue(lastBounds.right > header.left + header.width * 0.95f)
                    compose.onNodeWithTag("calendar-grid-date-${sixDays.end}").performClick()
                    awaitText("Wed, Dec 16").assertIsDisplayed()
                    selectView("grid")
                    awaitText("Dec 15 – Dec 16").assertIsDisplayed()
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    compose.onNodeWithContentDescription("Previous dates").assertIsEnabled()
                    compose.onNodeWithTag("calendar-grid-date-${sixDays.end}").assertIsSelected()
                    awaitText("Wed, Dec 16").assertIsDisplayed()
                    selectView("day")
                    compose.onNodeWithContentDescription("Next dates").assertIsNotEnabled()
                    compose.onNodeWithContentDescription("Previous dates").assertIsEnabled().performClick()
                    awaitText("Tue, Dec 15").assertIsDisplayed()
                    compose.onNodeWithContentDescription("Next dates").assertIsEnabled().performClick()
                    awaitText("Wed, Dec 16").assertIsDisplayed()
                    selectView("grid")
                    assertTrue(compose.onAllNodesWithText("17").fetchSemanticsNodes().isEmpty())
                    compose.onNodeWithTag("calendar-grid-dates").performTouchInput { swipeRight() }
                    awaitText("Dec 11 – Dec 14").assertIsDisplayed()
                    awaitText("Fri, Dec 11").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-date-jump").performClick()
                    awaitText("Jump to date").assertIsDisplayed()
                    compose.onNodeWithText("Cancel").performClick()
                    awaitText("Fri, Dec 11").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-date-jump").performClick()
                    val lastDateTag = "calendar-date-option-${sixDays.end}"
                    compose.onNodeWithTag("calendar-date-options").performScrollToNode(hasTestTag(lastDateTag))
                    compose.onNodeWithTag(lastDateTag).performClick()
                    awaitText("Dec 15 – Dec 16").assertIsDisplayed()
                    awaitText("Wed, Dec 16").assertIsDisplayed()
                    assertEquals(0, requests.get())
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun actualDragCancelsThenMovesOrdinaryEventAndNeverMovesConfirmedBooking() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-drag-${UUID.randomUUID()}.db"
        val ordinary = booking.copy(
            id = "ordinary-fixture", title = "Ordinary fixture event", date = day.toString(),
            start = "12:30", end = "13:30", category = Category.SIGHTSEEING.name,
            location = "", notes = "", locked = false, travelTiming = null,
        )
        val requests = AtomicInteger(0)
        val runtime = ParisGardenReviewRuntime(clock::instant) {
            requests.incrementAndGet()
            error("Dragging a calendar entry must not contact a provider")
        }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                        trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(ordinary, booking), emptyList(),
                )
                withCalendar(database, runtime) {
                    awaitText("4 days").assertIsDisplayed()
                    fun holdAndDrag(title: String, direction: Int) {
                        val card = awaitText(title)
                        var column = 0f
                        compose.onNodeWithTag("calendar-grid-dates").performTouchInput { column = width / 4f }
                        card.performTouchInput { down(center) }
                        compose.mainClock.advanceTimeBy(700)
                        card.performTouchInput {
                            advanceEventTime(700)
                            for (step in 1..6) moveBy(Offset(direction * column / 6f, 0f), 16)
                        }
                        compose.waitForIdle()
                    }
                    fun unchanged() {
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        assertEquals(ordinary, dao.event(trip.id, ordinary.id))
                        assertEquals(booking, dao.event(trip.id, booking.id))
                    }
                    holdAndDrag(booking.title, -1)
                    compose.onNodeWithTag("calendar-drag-preview").assertDoesNotExist()
                    awaitText(booking.title).performTouchInput { up() }
                    assertTrue(compose.onAllNodesWithText("Move event?").fetchSemanticsNodes().isEmpty())
                    unchanged()

                    val preview = context.getString(R.string.calendar_drag_preview_range,
                        bookingDate.toString(), ordinary.start, ordinary.end)
                    holdAndDrag(ordinary.title, 1)
                    awaitText(preview).assertIsDisplayed()
                    unchanged()
                    awaitText(ordinary.title).performTouchInput { cancel() }
                    compose.onNodeWithTag("calendar-drag-preview").assertDoesNotExist()
                    assertTrue(compose.onAllNodesWithText("Move event?").fetchSemanticsNodes().isEmpty())
                    unchanged()

                    holdAndDrag(ordinary.title, 1)
                    awaitText(preview).assertIsDisplayed()
                    awaitText(ordinary.title).performTouchInput { up() }
                    awaitText("Move event?").assertIsDisplayed()
                    awaitText("${ordinary.title}\n$bookingDate · ${ordinary.start}").assertIsDisplayed()
                    unchanged()
                    awaitText("Cancel").performClick()
                    unchanged()
                    holdAndDrag(ordinary.title, 1)
                    awaitText(preview).assertIsDisplayed()
                    awaitText(ordinary.title).performTouchInput { up() }
                    awaitText("Move").performClick()
                    compose.waitUntil(timeoutMillis = 12_000) { dao.trip(trip.id)?.revision == 1L }
                    assertEquals(ordinary.copy(date = bookingDate.toString()), dao.event(trip.id, ordinary.id))
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(0, requests.get())
                }
            }
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                withCalendar(database, runtime) {
                    awaitText("4 days").assertIsDisplayed()
                    awaitText(ordinary.title).assertIsDisplayed()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(ordinary.copy(date = bookingDate.toString()), dao.event(trip.id, ordinary.id))
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(0, requests.get())
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun selectedDayShowsOrderedIgnSchematicAndProvisionalStopsOnlyAfterExplicitChecks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "selected-day-ign-${UUID.randomUUID()}.db"
        val routeRequests = AtomicInteger(0)
        val hoursRequests = AtomicInteger(0)
        val parisDate = day.atStartOfDay(parisReviewZone)
        val sources = ParisWalkReviewSources(
            route = { start, end ->
                assertEquals(IgnRoutePoint(2.342577, 48.862258), start)
                assertEquals(IgnRoutePoint(2.330183, 48.864231), end)
                routeRequests.incrementAndGet()
                // Synthetic points between the recorded verified endpoint segments, not live IGN.
                IgnWalkingRouteResult.Available(1081.1, 1075.3, listOf(
                    IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342488, 48.862269),
                    IgnRoutePoint(2.339812, 48.86194), IgnRoutePoint(2.334812, 48.86325),
                    IgnRoutePoint(2.330249, 48.864192), IgnRoutePoint(2.330172, 48.864217),
                ), java.net.URI("https://cartes.gouv.fr"), "IGN BD TOPO", day.minusDays(1).toString(), now)
            },
            hours = { selected, time ->
                assertEquals(day, selected)
                hoursRequests.incrementAndGet()
                TuileriesSeasonalHours(day, time(), ItineraryTimeWindow(
                    parisDate.plusHours(7).plusMinutes(30).toInstant(), parisDate.plusHours(19).toInstant(),
                ))
            },
        )
        try {
            withDatabase(context, databaseName) { database ->
                val dao = database.travelDao()
                dao.create(
                    TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                        trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(booking), emptyList(),
                )
                val officialHours = OfficialParisGardenHours(clock) { officialPageFixture() }
                withCalendar(database, ParisGardenReviewRuntime(clock::instant, officialHours::read),
                    walkSources = sources) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_preview_title).assertIsDisplayed()
                    assertEquals(0, routeRequests.get())
                    assertEquals(0, hoursRequests.get())
                    await(R.string.itinerary_garden_check).performScrollTo().performClick()
                    await(R.string.itinerary_approve_review)
                    assertEquals(0, routeRequests.get())
                    await(R.string.itinerary_walk_check).performScrollTo().performClick()
                    await(R.string.itinerary_walk_schematic_title)
                    compose.onNodeWithContentDescription(
                        context.getString(R.string.itinerary_walk_schematic_description),
                    ).performScrollTo().assertIsDisplayed()
                    val first = context.getString(R.string.itinerary_walk_sequence_first, "10:05", "10:35")
                    awaitText(first)
                    awaitText(context.getString(R.string.itinerary_walk_sequence_leg, 18))
                    awaitText(context.getString(R.string.itinerary_walk_sequence_last, "10:53", "11:23"))
                    assertEquals(1, routeRequests.get())
                    assertEquals(1, hoursRequests.get())
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun calendarResizeGestureConfirmsLocalEndAndLeavesProtectedAndZonedRowsUntouched() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-resize-${UUID.randomUUID()}.db"
        val ordinary = booking.copy(
            id = "resize-local", title = "Local resize fixture", date = day.toString(),
            start = "12:30", end = "13:30", category = Category.SIGHTSEEING.name,
            location = "", notes = "", locked = false, travelTiming = null,
        )
        val zoned = booking.copy(id = "resize-zoned", title = "Zoned fixture", locked = false,
            start = "14:00", end = "15:00",
            travelTiming = "1|${bookingDate}T14:00|Europe/Paris|+01:00|${bookingDate}T15:00|Europe/Paris|+01:00")
        val reviewed = ordinary.copy(id = reviewedGardenEventId(day), title = "Reviewed fixture",
            start = "10:00", end = "10:30")
        val noProvider = ParisGardenReviewRuntime(clock::instant) { error("Resize must not contact a provider") }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(ordinary, booking, zoned, reviewed), emptyList())
                withCalendar(database, noProvider) {
                    awaitText("4 days").assertIsDisplayed()
                    val handle = compose.onNodeWithTag("calendar-resize-${ordinary.id}", useUnmergedTree = true)
                    handle.assertIsDisplayed()
                    for (excluded in listOf(booking, zoned, reviewed)) {
                        compose.onNodeWithTag("calendar-resize-${excluded.id}", useUnmergedTree = true).assertDoesNotExist()
                    }
                    fun dragEnd() {
                        var halfHourHeight = 0f
                        compose.onNodeWithTag("calendar-grid-slot-$day-13:00", useUnmergedTree = true)
                            .performTouchInput { halfHourHeight = height.toFloat() }
                        handle.performTouchInput {
                            down(center)
                            for (i in 1..6) moveBy(Offset(0f, halfHourHeight * 1.35f / 6), 16)
                            up()
                        }
                        await(R.string.calendar_resize_title).assertIsDisplayed()
                        awaitText(context.getString(R.string.calendar_resize_details,
                            ordinary.title, day.toString(), "12:30", "14:00")).assertIsDisplayed()
                    }
                    dragEnd()
                    assertEquals(ordinary, dao.event(trip.id, ordinary.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    awaitText("Cancel").performClick()
                    assertEquals(ordinary, dao.event(trip.id, ordinary.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    dragEnd()
                    await(R.string.calendar_resize_confirm).performClick()
                    compose.waitUntil(timeoutMillis = 12_000) { dao.trip(trip.id)?.revision == 1L }
                    assertEquals(ordinary.copy(end = "14:00"), dao.event(trip.id, ordinary.id))
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(zoned, dao.event(trip.id, zoned.id))
                    assertEquals(reviewed, dao.event(trip.id, reviewed.id))
                }
            }
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                withCalendar(database, noProvider) {
                    awaitText("4 days").assertIsDisplayed()
                    awaitText("12:30–14:00").assertIsDisplayed()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(ordinary.copy(end = "14:00"), dao.event(trip.id, ordinary.id))
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    assertEquals(zoned, dao.event(trip.id, zoned.id))
                    assertEquals(reviewed, dao.event(trip.id, reviewed.id))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun parcMonceauSavesAndTimeEditPreservesItsOriginalSourceOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-monceau-${UUID.randomUUID()}.db"
        val requests = AtomicInteger(0)
        val reader = OfficialParcMonceauHours(clock) {
            requests.incrementAndGet()
            monceauPage()
        }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("The Nelson Mandela read is independent")
                }, monceauReader = reader::read) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_monceau_title)
                    assertEquals(0, requests.get())
                    await(R.string.itinerary_monceau_check).performScrollTo().performClick()
                    awaitText(context.getString(R.string.itinerary_monceau_times, "10:05", "10:35"))
                    awaitText(context.getString(R.string.itinerary_monceau_hours, "07:00", "20:00"))
                    assertEquals(1, requests.get())
                    assertTrue(compose.onAllNodesWithText(
                        context.getString(R.string.itinerary_approve_review)).fetchSemanticsNodes().isEmpty())
                    assertUnchanged(dao)
                    await(R.string.itinerary_monceau_review).performScrollTo().performClick()
                    await(R.string.itinerary_approve_title).assertIsDisplayed()
                    awaitText(context.getString(R.string.itinerary_approve_details,
                        "Parc Monceau", trip.title, day.toString(), "10:05", "10:35")).assertIsDisplayed()
                    assertUnchanged(dao)
                    await(R.string.itinerary_approve_cancel).performClick()
                    assertUnchanged(dao)
                    await(R.string.itinerary_monceau_review).performScrollTo().performClick()
                    await(R.string.itinerary_approve_confirm).performClick()
                    await(R.string.itinerary_preview_open).assertIsDisplayed()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    val saved = checkNotNull(dao.event(trip.id, ReviewedParisVenue.MONCEAU.eventId(day)))
                    assertEquals("10:35", saved.end)
                    assertTrue(saved.notes.contains(parisMonceauSource.toString()))
                    assertTrue(saved.travelTiming != null)
                    assertNull(dao.event(trip.id, reviewedGardenEventId(day)))
                    assertEquals(booking, dao.event(trip.id, booking.id))
                }
            }
            withDatabase(context, name) { database ->
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Offline reopening must not fetch")
                }, monceauReader = { error("Offline reopening must not fetch Monceau") }) {
                    openDay()
                    awaitText("Parc Monceau").performClick()
                    await(R.string.itinerary_saved_visit_source_heading).assertIsDisplayed()
                    compose.onNodeWithText(parisMonceauSource.toString(), substring = true).assertIsDisplayed()
                    val dao = database.travelDao()
                    assertEquals(1, requests.get())
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                    awaitText("Edit").performClick()
                    await(R.string.itinerary_edit_saved_visit).assertIsDisplayed()
                    compose.onNodeWithTag("reviewed-visit-start").performTextReplacement("10:50")
                    compose.onNodeWithTag("reviewed-visit-end").performTextReplacement("11:20")
                    await(R.string.itinerary_approve_cancel).performScrollTo().performClick()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals("10:35", dao.event(trip.id, ReviewedParisVenue.MONCEAU.eventId(day))?.end)
                    awaitText("Parc Monceau").performClick()
                    awaitText("Edit").performClick()
                    compose.onNodeWithTag("reviewed-visit-start").performTextReplacement("10:50")
                    compose.onNodeWithTag("reviewed-visit-end").performTextReplacement("11:20")
                    await(R.string.itinerary_edit_saved_visit_save).performScrollTo().performClick()
                    awaitText("10:50–11:20").assertIsDisplayed()
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                }
            }
            withDatabase(context, name) { database ->
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Edited offline visit must not fetch")
                }, monceauReader = { error("Edited offline visit must not fetch Monceau") }) {
                    openDay()
                    awaitText("10:50–11:20").assertIsDisplayed()
                    awaitText("Parc Monceau").performClick()
                    await(R.string.itinerary_saved_visit_source_heading).assertIsDisplayed()
                    compose.onNodeWithText(parisMonceauSource.toString(), substring = true).assertIsDisplayed()
                    compose.onNodeWithText("10:05–10:35", substring = true).assertExists()
                    compose.onNodeWithText("The original source does not verify the edited time.", substring = true)
                        .assertExists()
                    assertEquals(1, requests.get())
                    val dao = database.travelDao()
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                    assertEquals(booking, dao.event(trip.id, booking.id))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun monceauPage(exception: String = "", winterFriday: String = "07&nbsp;h&nbsp;00 – 20&nbsp;h&nbsp;00"): String {
        val dates = listOf("Du 25/10/2026 au 28/02/2027", "Du 01/03/2027 au 27/03/2027")
        val dayNames = "Lundi Mardi Mercredi Jeudi Vendredi Samedi Dimanche".split(" ")
        val rows = dayNames.joinToString("") {
            val hours = if (it == "Vendredi") winterFriday else "07&nbsp;h&nbsp;00 – 20&nbsp;h&nbsp;00"
            """<div class="places--schedules-regular-content-row highlight">
                <div class="places--schedules-regular-content-weekday">$it</div>
                <div class="places--schedules-regular-content-timerange"><ul><li>
                <div class="places--schedules-regular-content-exceptional-sub">$hours<br /></div>
                </li></ul></div></div>"""
        }
        val options = dates.mapIndexed { i, range ->
            """<li role="option" aria-selected="${i == 0}" data-index="$i" data-regular-schedules-target="option" data-action="click->regular-schedules#selectPeriod keydown.enter->regular-schedules#selectPeriod">$range</li>"""
        }.joinToString("")
        return """<link rel="canonical" href="https://www.paris.fr/lieux/parc-monceau-1804">
            <h1 class="title" id="parc-monceau">Parc Monceau</h1>$exception
            <div class="disclosure" id="horaires">
            <div data-regular-schedules-target="mainTitle">${dates.first()}</div><ul>$options</ul>
            <div data-regular-schedules-target="tab" data-index="0">$rows</div>
            <div data-regular-schedules-target="tab" data-index="1">$rows</div>
            <a href="/lieux/parcs-jardins-et-bois/tous-les-horaires">Tableau des horaires</a></div>
            <div class="disclosure" id="sur-place">Partial paths may close.</div>"""
    }

    @Test
    fun palaisRoyalOptInShowsOnlyTheDatedReadOnlyOption() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-palais-${UUID.randomUUID()}.db"
        val requests = AtomicInteger(0)
        val palace = OfficialPalaisRoyalHours(clock) {
            requests.incrementAndGet()
            """<link rel="canonical" href="https://www.domaine-palais-royal.fr/">
<div class="js-opening-hours-widget" data-type="homepage" data-json="[{&quot;id&quot;:12770,&quot;startDate&quot;:&quot;2026-10-01T08:00:00&quot;,&quot;endDate&quot;:&quot;2026-10-01T20:30:00&quot;,&quot;allDay&quot;:false,&quot;rRule&quot;:&quot;RRULE:INTERVAL=1;FREQ=DAILY;UNTIL=20270331T203000Z&quot;,&quot;notes&quot;:[],&quot;highlightingExceptionalClosure&quot;:[],&quot;type&quot;:&quot;open&quot;,&quot;monumentId&quot;:103851}]"></div>"""
        }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) { error("Garden is independent") },
                    monceauReader = { error("Monceau is independent") }, palaisReader = palace::read) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_palais_title)
                    assertEquals(0, requests.get())
                    await(R.string.itinerary_palais_check).performScrollTo().performClick()
                    awaitText(context.getString(R.string.itinerary_palais_times, "10:05", "10:35"))
                    awaitText(context.getString(R.string.itinerary_palais_hours, "08:00", "20:30"))
                    assertEquals(1, requests.get())
                    for (cta in listOf(R.string.itinerary_approve_review, R.string.itinerary_monceau_review,
                        R.string.itinerary_approve_confirm)) {
                        assertTrue(compose.onAllNodesWithText(context.getString(cta)).fetchSemanticsNodes().isEmpty())
                    }
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun monceauWalkFindsLaterFreeSlotOrRejectsFullyBookedDay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (times in listOf(null, "10:15" to "11:30", "11:00" to "11:30", "10:15" to "19:00")) {
            val name = "calendar-monceau-walk-${UUID.randomUUID()}.db"
            val cityRequests = AtomicInteger(0)
            val ignRequests = AtomicInteger(0)
            val existing = if (times == null) booking else booking.copy(date = day.toString(),
                start = times.first, end = times.second,
                travelTiming = "1|${day}T${times.first}|Europe/Paris|+01:00|${day}T${times.second}|Europe/Paris|+01:00")
            val cityReader = OfficialParcMonceauHours(clock) { cityRequests.incrementAndGet(); monceauPage() }
            val garden = OfficialParisGardenHours(clock) { officialPageFixture() }
            val tuileriesRequests = AtomicInteger(0)
            val tuileriesHours = AtomicInteger(0)
            val directions = ParisWalkReviewSources(route = { from, to ->
                assertEquals(IgnRoutePoint(2.342577, 48.862258), from)
                if (to == IgnRoutePoint(2.330183, 48.864231)) {
                    tuileriesRequests.incrementAndGet()
                    IgnWalkingRouteResult.Available(1081.1, 1075.3, listOf(
                        IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342488, 48.862269),
                        IgnRoutePoint(2.339812, 48.86194), IgnRoutePoint(2.334812, 48.86325),
                        IgnRoutePoint(2.330249, 48.864192), IgnRoutePoint(2.330172, 48.864217),
                    ), java.net.URI("https://cartes.gouv.fr"), "IGN BD TOPO", day.minusDays(1).toString(), now)
                } else {
                    assertEquals(IgnRoutePoint(2.309907, 48.878181), to)
                    ignRequests.incrementAndGet()
                    // Fixtures preserve independently checked endpoints; these are not installed live calls.
                    IgnWalkingRouteResult.Available(3286.1, 3276.6, listOf(
                        IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342607, 48.862486),
                        IgnRoutePoint(2.334, 48.867), IgnRoutePoint(2.320, 48.874),
                        IgnRoutePoint(2.310037, 48.87793), IgnRoutePoint(2.30991, 48.878182),
                    ), java.net.URI("https://cartes.gouv.fr"), "IGN BD TOPO", day.minusDays(1).toString(), now)
                }
            }, hours = { selected, time ->
                assertEquals(day, selected)
                tuileriesHours.incrementAndGet()
                TuileriesSeasonalHours(day, time(), ItineraryTimeWindow(
                    day.atTime(7, 30).atZone(parisReviewZone).toInstant(),
                    day.atTime(19, 0).atZone(parisReviewZone).toInstant(),
                ))
            })
            try {
                withDatabase(context, name) { database ->
                    val dao = database.travelDao()
                    dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                        trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                        listOf(existing), emptyList())
                    withCalendar(database, ParisGardenReviewRuntime(clock::instant, garden::read),
                        walkSources = directions, monceauReader = cityReader::read) {
                        await(R.string.itinerary_preview_open).performClick()
                        await(R.string.itinerary_monceau_walk_first_needed)
                        assertEquals(0, cityRequests.get())
                        assertEquals(0, ignRequests.get())
                        await(R.string.itinerary_garden_check).performScrollTo().performClick()
                        if (times?.first == "10:15") {
                            await(R.string.itinerary_garden_length_does_not_fit_ui)
                        } else {
                            await(R.string.itinerary_approve_review)
                        }
                        assertEquals(0, cityRequests.get())
                        assertEquals(0, ignRequests.get())
                        val monceauCheck = hasText(context.getString(R.string.itinerary_monceau_walk_check)) and
                            hasClickAction()
                        val monceauList = compose.onNodeWithTag("selected-day-review-list")
                        val monceauButton = compose.onNode(monceauCheck)
                        compose.waitUntil(timeoutMillis = 12_000) { monceauList.isDisplayed() }
                        // As in chooseReview, use touch instead of the lazy descendant scan,
                        // which can observe stale semantics off the UI thread during remeasure.
                        if (!monceauButton.isDisplayed()) monceauList.performScrollToIndex(0)
                        var swipes = 0
                        while (!monceauButton.isDisplayed() && swipes < 12) {
                            monceauList.performTouchInput {
                                swipeUp(startY = height * 0.80f, endY = height * 0.32f, durationMillis = 500)
                            }
                            compose.waitForIdle()
                            swipes++
                        }
                        monceauButton.assertIsDisplayed()
                        compose.onNode(monceauCheck).performScrollTo().assertIsDisplayed()
                        // The semantics action raced lazy remeasurement on the instrumented runner.
                        // Use a real touch at the unique, visible localized button inside the list.
                        compose.waitForIdle()
                        compose.waitUntil(timeoutMillis = 12_000) {
                            compose.onAllNodes(monceauCheck).fetchSemanticsNodes().size == 1
                        }
                        val buttonBounds = monceauButton.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        val listBounds = monceauList.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        val point = buttonBounds.center
                        assertTrue(buttonBounds.width > 0 && buttonBounds.height > 0 && listBounds.contains(point))
                        monceauList.performTouchInput {
                            click(Offset(point.x - listBounds.left, point.y - listBounds.top))
                        }
                        val map = compose.onNodeWithContentDescription(
                            context.getString(R.string.itinerary_monceau_walk_schematic_description))
                        if (times?.second == "19:00") {
                            await(R.string.itinerary_monceau_walk_unavailable).assertExists()
                            map.assertDoesNotExist()
                        } else {
                            if (times != null) awaitText(context.getString(
                                R.string.itinerary_walk_sequence_first, "11:30", "12:00"))
                            val (arrival, departure) = if (times == null) "11:30" to "12:00" else "12:55" to "13:25"
                            awaitText(context.getString(R.string.itinerary_monceau_walk_sequence_last, arrival, departure))
                            awaitText(context.getString(R.string.itinerary_monceau_walk_hours, "07:00", "20:00", "19:45"))
                            map.performScrollTo().assertIsDisplayed()
                        }
                        assertEquals(1, cityRequests.get())
                        assertEquals(1, ignRequests.get())
                        assertEquals(listOf(existing), dao.events(trip.id))
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        if (times?.first == "11:00") {
                            awaitText(context.getString(R.string.itinerary_walk_budget_minutes, 45))
                                .performScrollTo().performClick()
                            await(R.string.itinerary_compare_tuileries_check).performScrollTo().performClick()
                            await(R.string.itinerary_walk_two_stop_unavailable).assertExists()
                            compose.onNodeWithText(context.getString(
                                R.string.itinerary_compare_tuileries_preview_only)).assertDoesNotExist()
                            assertEquals(1, tuileriesRequests.get())
                            assertEquals(1, tuileriesHours.get())
                            assertEquals(listOf(existing), dao.events(trip.id))
                            assertEquals(0L, dao.trip(trip.id)?.revision)
                        }
                        if (times == null) {
                            awaitText(context.getString(R.string.itinerary_walk_budget_minutes, 45))
                                .performScrollTo().performClick()
                            awaitText(context.getString(R.string.itinerary_walk_budget_exceeded, 55, 45)).assertExists()
                            compose.onNodeWithText(context.getString(R.string.itinerary_walk_review_add)).assertDoesNotExist()
                            map.assertDoesNotExist()
                            assertEquals(0, tuileriesRequests.get())
                            assertEquals(0, tuileriesHours.get())
                            await(R.string.itinerary_compare_tuileries_check).performScrollTo().performClick()
                            awaitText(context.getString(R.string.itinerary_walk_sequence_leg, 18))
                            awaitText(context.getString(R.string.itinerary_walk_sequence_last, "10:53", "11:23"))
                            await(R.string.itinerary_compare_tuileries_preview_only)
                            assertEquals(1, tuileriesRequests.get())
                            assertEquals(1, tuileriesHours.get())
                            assertEquals(listOf(existing), dao.events(trip.id))
                            assertEquals(0L, dao.trip(trip.id)?.revision)
                            compose.onNodeWithText(context.getString(R.string.itinerary_walk_review_add)).assertDoesNotExist()
                            // Reopening a fresh comparison does not re-query either provider.
                            await(R.string.itinerary_compare_tuileries_check).performScrollTo().performClick()
                            await(R.string.itinerary_compare_tuileries_preview_only)
                            assertEquals(1, tuileriesRequests.get())
                            assertEquals(1, tuileriesHours.get())
                            awaitText(context.getString(R.string.itinerary_walk_budget_minutes, 60))
                                .performScrollTo().performClick()
                            await(R.string.itinerary_walk_review_add).performScrollTo().performClick()
                            await(R.string.itinerary_walk_add_title).assertIsDisplayed()
                            awaitText(context.getString(R.string.itinerary_walk_budget_summary,
                                context.getString(R.string.itinerary_walk_budget_minutes, 60))).assertExists()
                            val details = context.getString(R.string.itinerary_walk_add_details, trip.title,
                                day.toString(), "10:05", "10:35", "10:35", "11:30", "11:30", "12:00")
                            awaitText(details).assertIsDisplayed()
                            await(R.string.itinerary_approve_cancel).performClick()
                            assertEquals(listOf(existing), dao.events(trip.id))
                            assertEquals(0L, dao.trip(trip.id)?.revision)
                            awaitText(context.getString(R.string.itinerary_walk_budget_minutes, 30))
                                .performScrollTo().performClick()
                            awaitText(context.getString(R.string.itinerary_walk_budget_exceeded, 55, 30)).assertExists()
                            compose.onNodeWithText(context.getString(R.string.itinerary_walk_add_title)).assertDoesNotExist()
                            assertEquals(1, cityRequests.get())
                            assertEquals(1, ignRequests.get())
                            awaitText(context.getString(R.string.itinerary_walk_budget_minutes, 60))
                                .performScrollTo().performClick()
                            await(R.string.itinerary_walk_review_add).performScrollTo().performClick()
                            await(R.string.itinerary_walk_add_confirm).performClick()
                            await(R.string.itinerary_preview_open).assertIsDisplayed()
                            val after = dao.events(trip.id)
                            assertEquals(reviewedParisWalkPairIds(day), after.filter { it.id != existing.id }.map { it.id }.toSet())
                            assertEquals(existing, dao.event(trip.id, existing.id))
                            assertEquals(1L, dao.trip(trip.id)?.revision)
                        }
                    }
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun offlineQuestionReadsSelectedRoomDayWithoutConflatingTodayOrTouchingBookings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "question-calendar-${UUID.randomUUID()}.db"
        val localClock = { Instant.parse("2026-12-12T00:10:00Z") }
        val protected = booking.copy(id = "kept-booking", title = "Booked ferry",
            date = day.toString(), travelTiming = "1|${day}T11:00|Europe/Paris|+01:00|${day}T11:30|Europe/Paris|+01:00")
        val planned = booking.copy(id = "saved-plan", title = "Museum sketch", date = day.toString(),
            start = "09:30", end = null, locked = false, travelTiming = null)
        val others = booking.copy(title = "Other day only")
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(protected, planned, others), emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
                val before = dao.events(trip.id)
                withCalendar(database, ParisGardenReviewRuntime(localClock) { error("Offline question cannot use providers") }) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_ask_open).performScrollTo().performClick()
                    fun question(text: String) {
                        val field = compose.onNodeWithTag("saved-day-question-input")
                        field.performScrollTo().performTextReplacement(text)
                        field.performImeAction()
                    }
                    // awaitText already requires one exact match; avoid a second lookup on the live semantics tree.
                    question("What is planned today?")
                    awaitText(context.getString(R.string.itinerary_ask_today_elsewhere,
                        bookingDate.toString(), "Europe/Paris"))
                    question("Move everything to tomorrow")
                    await(R.string.itinerary_ask_unsupported)
                    question("What is planned on this selected day?")
                    awaitText(context.getString(R.string.itinerary_ask_entry, "Booked ferry",
                        context.getString(R.string.itinerary_ask_protected)))
                    awaitText(context.getString(R.string.itinerary_ask_entry, "Museum sketch",
                        context.getString(R.string.itinerary_ask_planned)))
                    awaitText(context.getString(R.string.itinerary_ask_start_only, "09:30"))
                    compose.onAllNodesWithText("Other day only", substring = true).fetchSemanticsNodes().let {
                        assertTrue(it.isEmpty())
                    }
                    question("What is planned on $bookingDate?")
                    await(R.string.itinerary_ask_outside_selected)
                    assertEquals(before, dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun offlineQuestionFindsGapAroundSavedBookingWithoutWritesOrNetwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "question-free-${UUID.randomUUID()}.db"
        val localClock = { Instant.parse("2026-12-11T07:00:00Z") }
        val protected = booking.copy(id = "kept-booking", title = "Booked ferry",
            date = day.toString(), start = "09:00", end = "11:30",
            travelTiming = "1|${day}T09:00|Europe/Paris|+01:00|${day}T11:30|Europe/Paris|+01:00")
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(protected), emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
                val before = dao.events(trip.id)
                withCalendar(database, ParisGardenReviewRuntime(localClock) { error("Offline gap cannot use providers") }) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_ask_open).performScrollTo().performClick()
                    val field = compose.onNodeWithTag("saved-day-question-input")
                    field.performScrollTo().performTextReplacement("Do I have 30 minutes free after 09:00?")
                    field.performImeAction()
                    awaitText(context.getString(R.string.itinerary_ask_free_slot, 30,
                        "$day 11:30 +01:00", "$day 12:00 +01:00", "Europe/Paris")).assertExists()
                    assertEquals(before, dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun explicitGardenGapReviewCancelsOrSavesOnlyTheFrozenVisit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "question-garden-gap-${UUID.randomUUID()}.db"
        val reads = AtomicInteger()
        val garden = OfficialParisGardenHours(clock) { officialPageFixture() }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(booking), emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
                val before = dao.events(trip.id)
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    reads.incrementAndGet()
                    garden.read(it)
                }) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_ask_open).performScrollTo().performClick()
                    fun ask(start: String) {
                        val field = compose.onNodeWithTag("saved-day-question-input")
                        field.performScrollTo().performTextReplacement("Do I have 30 minutes free after $start?")
                        field.performImeAction()
                    }
                    ask("10:15")
                    await(R.string.itinerary_ask_gap_garden).performScrollTo()
                    assertEquals(0, reads.get())
                    await(R.string.itinerary_ask_gap_garden).performClick()
                    awaitText(context.getString(R.string.itinerary_ask_gap_garden_fit,
                        "10:15 +01:00", "10:45 +01:00")).assertExists()
                    assertEquals(1, reads.get())
                    await(R.string.itinerary_ask_gap_garden_review).performScrollTo().performClick()
                    val details = context.getString(R.string.itinerary_approve_details,
                        "Jardin Nelson Mandela: public paths", trip.title, day.toString(), "10:15", "10:45")
                    awaitText(details).assertExists()
                    assertEquals(before, dao.events(trip.id))
                    await(R.string.itinerary_approve_cancel).performClick()
                    assertEquals(before, dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    ask("10:00")
                    await(R.string.itinerary_ask_gap_garden).performScrollTo()
                    assertEquals(1, reads.get())
                    await(R.string.itinerary_ask_gap_garden).performClick()
                    await(R.string.itinerary_ask_gap_garden_unavailable).assertExists()
                    assertEquals(2, reads.get())
                    assertEquals(before, dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    ask("10:15")
                    await(R.string.itinerary_ask_gap_garden).performScrollTo().performClick()
                    await(R.string.itinerary_ask_gap_garden_review).performScrollTo().performClick()
                    awaitText(details).assertExists()
                    await(R.string.itinerary_approve_confirm).performClick()
                    await(R.string.itinerary_preview_open).assertExists()
                    assertEquals(3, reads.get())
                    val saved = checkNotNull(dao.event(trip.id, reviewedGardenEventId(day)))
                    assertEquals("10:15", saved.start)
                    assertEquals("10:45", saved.end)
                    assertEquals(before, dao.events(trip.id).filterNot { it.id == saved.id })
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                }
            }
            withDatabase(context, name) { database ->
                val repository = TripRepository(database.travelDao())
                val saved = repository.calendar(trip.id).events.single { it.id == reviewedGardenEventId(day) }
                assertTrue(saved.notes.contains(parisGardenSource.toString()))
                assertTrue(repository.timing(trip.id, saved.id) is TravelIntervalStorage.Read.Resolved)
                assertEquals(booking, database.travelDao().event(trip.id, booking.id))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun offlineQuestionDistinguishesMissingZoneAndAnEmptySelectedDate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "question-empty-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    emptyList(), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) { error("No provider request") }) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_ask_open).performScrollTo().performClick()
                    val field = compose.onNodeWithTag("saved-day-question-input")
                    field.performScrollTo().performTextReplacement("What's planned today?")
                    field.performImeAction()
                    await(R.string.itinerary_ask_needs_zone).assertExists()
                    field.performScrollTo().performTextReplacement("What is planned on $day?")
                    field.performImeAction()
                    await(R.string.itinerary_ask_empty).assertExists()
                    await(R.string.itinerary_ask_date_only).assertExists()
                    assertEquals(emptyList<EventRow>(), dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun nantesGardenUsesOneOptInReadAndDoesNotWriteTheCalendar() = checkNantesGarden(retry = false)

    @Test
    fun nantesGardenOffersExplicitRetryWithoutWritingTheCalendar() = checkNantesGarden(retry = true)

    @Test
    fun nantesGardenAddsOnlyAfterExplicitConfirmationAndReopensOffline() =
        checkNantesGarden(retry = false, save = true)

    @Test
    fun nantesGardenExpiredAtConfirmationExplainsAndDoesNotWrite() =
        checkNantesGarden(retry = false, expireAtConfirm = true)

    private fun checkNantesGarden(retry: Boolean, save: Boolean = false, expireAtConfirm: Boolean = false) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "nantes-garden-${UUID.randomUUID()}.db"
        val gardenDay = LocalDate.of(2026, 12, 13)
        val trip = this.trip.copy(destinations = "Nantes, France", start = gardenDay, end = gardenDay)
        val fixedNow = Instant.parse("2026-12-13T08:00:00Z")
        val protected = booking.copy(date = gardenDay.toString(), start = "11:00", end = "11:30",
            travelTiming = "1|${gardenDay}T11:00|Europe/Paris|+01:00|${gardenDay}T11:30|Europe/Paris|+01:00")
        val before = if (save) listOf(protected) else emptyList()
        val reads = AtomicInteger()
        val now = AtomicReference(fixedNow)
        val runtime = NantesPreviewRuntime(now = now::get) { uri, _, _ ->
            assertEquals(nantesGardenDataset, uri)
            val attempt = reads.incrementAndGet()
            if (retry && attempt == 1) null else nantesGardenHoursFixture()
        }
        try {
            withDatabase(context, dbName) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, gardenDay.toString(), gardenDay.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), before, emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, gardenDay, 0, "Europe/Paris"))
                withCalendar(database, ParisGardenReviewRuntime({ fixedNow }) {
                    error("Nantes must not consult Paris sources")
                }, selectedTrip = trip, nantesRuntime = runtime) {
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_ask_open).performScrollTo().performClick()
                    val input = compose.onNodeWithTag("saved-day-question-input")
                    input.performScrollTo().performTextReplacement("Do I have 30 minutes free after 10:00?")
                    input.performImeAction()
                    val check = await(R.string.nantes_garden_check_gap).performScrollTo().assertIsDisplayed()
                    assertEquals(0, reads.get())
                    check.performClick()
                    if (retry) {
                        await(R.string.nantes_garden_gap_unverified).assertExists()
                        assertEquals(1, reads.get())
                        await(R.string.nantes_garden_recheck_gap).performScrollTo().performClick()
                    }
                    awaitText(context.getString(R.string.nantes_garden_gap_fit,
                        "10:00 +01:00", "10:30 +01:00")).assertExists()
                    await(R.string.nantes_garden_gap_limits).assertExists()
                    await(R.string.nantes_garden_open_source).assertExists()
                    assertEquals(if (retry) 2 else 1, reads.get())
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(before, dao.events(trip.id))
                    if (expireAtConfirm) {
                        await(R.string.nantes_garden_review_save).performScrollTo().performClick()
                        await(R.string.nantes_garden_confirm_title).assertIsDisplayed()
                        now.set(fixedNow.plusSeconds(601))
                        await(R.string.nantes_garden_confirm_save).performClick()
                        await(R.string.nantes_garden_gap_expired).assertExists()
                        await(R.string.nantes_garden_recheck_gap).assertExists()
                        assertEquals(1, reads.get())
                        assertEquals(1L, dao.trip(trip.id)?.revision)
                        assertEquals(before, dao.events(trip.id))
                    }
                    if (save) {
                        await(R.string.nantes_garden_review_save).performScrollTo().performClick()
                        await(R.string.nantes_garden_confirm_title).assertIsDisplayed()
                        awaitText(context.getString(android.R.string.cancel)).performClick()
                        assertEquals(1L, dao.trip(trip.id)?.revision)
                        assertEquals(before, dao.events(trip.id))
                        await(R.string.nantes_garden_review_save).performScrollTo().performClick()
                        await(R.string.nantes_garden_confirm_save).performClick()
                        compose.waitUntil(8_000) { dao.events(trip.id).size == 2 }
                    }
                }
            }
            if (save) withDatabase(context, dbName) { reopened ->
                val dao = reopened.travelDao()
                val rows = dao.events(trip.id)
                assertEquals(protected, rows.single { it.id == protected.id })
                val visit = rows.single { it.id != protected.id }
                assertEquals(2L, dao.trip(trip.id)?.revision)
                assertEquals(nantesReviewedEventId(gardenDay), visit.id)
                assertEquals("10:00", visit.start)
                assertEquals("10:30", visit.end)
                assertTrue(visit.notes.contains(nantesGardenPublishedSource.toString()))
                assertFalse(visit.locked)
                assertEquals(1, reads.get())
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun plannerUsesExplicitNantesTimeAndSuggestsActivitiesWithoutEditingBookings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "nantes-day-planner-${UUID.randomUUID()}.db"
        val gardenDay = LocalDate.of(2026, 12, 13)
        val trip = this.trip.copy(destinations = "Nantes, France", start = gardenDay, end = gardenDay)
        val now = Instant.parse("2026-12-13T08:00:00Z")
        val protected = booking.copy(date = gardenDay.toString(), start = "08:45", end = "10:00",
            travelTiming = "1|${gardenDay}T08:45|Europe/Paris|+01:00|${gardenDay}T10:00|Europe/Paris|+01:00")
        val requests = AtomicInteger()
        val runtime = NantesPreviewRuntime({ now }) { uri, _, _ ->
            requests.incrementAndGet()
            when (uri) {
                nantesGardenDataset -> nantesGardenHoursFixture()
                nantesMoatDataset -> null
                else -> error("Unexpected source")
            }
        }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, gardenDay.toString(), gardenDay.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(protected), emptyList())
                assertNull(dao.readConfirmedDayZone(trip.id, gardenDay, 0))
                withCalendar(database, ParisGardenReviewRuntime({ now }) {
                    error("Nantes must not consult Paris sources")
                }, selectedTrip = trip, nantesRuntime = runtime) {
                    await(R.string.itinerary_preview_open).performClick()
                    val confirmTime = await(R.string.nantes_auto_day_confirm_zone)
                    compose.onNodeWithText(context.getString(R.string.nantes_auto_day_action)).assertDoesNotExist()
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(0, requests.get())
                    confirmTime.performScrollTo().performClick()
                    val suggest = await(R.string.nantes_auto_day_action)
                    assertEquals(nantesGardenZone, dao.readConfirmedDayZone(trip.id, gardenDay, 1))
                    assertEquals(listOf(protected), dao.events(trip.id))
                    assertEquals(0, requests.get())
                    suggest.performScrollTo().performClick()
                    awaitText(context.getString(R.string.nantes_auto_day_option,
                        "Jardin des Plantes", "10:00", "10:30")).assertExists()
                    assertEquals(2, requests.get())
                    assertEquals(listOf(protected), dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun nantesLodgingChecksOnlyTheUncoveredNightAndNeverChangesTheTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "nantes-lodging-${UUID.randomUUID()}.db"
        val first = LocalDate.of(2026, 12, 13)
        val covered = first.plusDays(1)
        val end = covered.plusDays(1)
        val trip = this.trip.copy(destinations = "Nantes, France", start = first, end = end)
        val stay = StayRow(trip.id, "saved-stay", "Existing stay", covered.toString(), end.toString(), "", "")
        val preserved = booking.copy(date = covered.toString(), travelTiming =
            "1|${covered}T11:00|Europe/Paris|+01:00|${covered}T11:30|Europe/Paris|+01:00")
        val calls = AtomicInteger()
        val now = Instant.parse("2026-12-13T08:00:00Z")
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, first.toString(), end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(preserved), listOf(stay))
                withCalendar(database, ParisGardenReviewRuntime({ now }) { error("No Paris provider") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ ->
                        error("Finding a stay must not check activity providers")
                    }, hotelReader = { today ->
                        assertEquals(first, today)
                        calls.incrementAndGet()
                        listOf(NantesHotelListing("Fixture hotel", "1 place des Tests", 3, first.minusDays(1)))
                    },
                ) {
                    await(R.string.itinerary_preview_open).performClick()
                    val find = await(R.string.nantes_night_check)
                    assertEquals(0, calls.get())
                    find.performScrollTo().performClick()
                    awaitText(context.getString(R.string.nantes_night_hotel, "Fixture hotel", 3)).assertExists()
                    await(R.string.nantes_night_note).assertExists()
                    assertEquals(1, calls.get())
                    await(R.string.itinerary_preview_back_to_schedule).performClick()
                    selectView("day")
                    compose.onNodeWithContentDescription("Next dates").performClick()
                    await(R.string.itinerary_preview_open).performClick()
                    await(R.string.itinerary_preview_zone_missing).assertExists()
                    compose.onNodeWithText(context.getString(R.string.nantes_night_check)).assertDoesNotExist()
                    assertEquals(1, calls.get())
                    assertEquals(listOf(stay), dao.stays(trip.id))
                    assertEquals(listOf(preserved), dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun calendarAssistantFindsLodgingForAnUncoveredNightOnlyOnRequest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ask-lodging-${UUID.randomUUID()}.db"
        val first = LocalDate.of(2026, 12, 13)
        val covered = first.plusDays(1)
        val end = covered.plusDays(1)
        val trip = this.trip.copy(destinations = "Nantes, France", start = first, end = end)
        val stay = StayRow(trip.id, "saved-stay", "Existing stay", covered.toString(), end.toString(), "", "")
        val preserved = booking.copy(date = covered.toString(), travelTiming =
            "1|${covered}T11:00|Europe/Paris|+01:00|${covered}T11:30|Europe/Paris|+01:00")
        val calls = AtomicInteger()
        val now = Instant.parse("2026-12-13T08:00:00Z")
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, first.toString(), end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(preserved), listOf(stay))
                withCalendar(database, ParisGardenReviewRuntime({ now }) { error("No Paris provider") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ ->
                        error("Finding a stay must not check activity providers")
                    }, hotelReader = { today ->
                        assertEquals(first, today)
                        calls.incrementAndGet()
                        listOf(NantesHotelListing("Fixture hotel", "1 place des Tests", 3, first.minusDays(1)))
                    },
                ) {
                    compose.waitUntil(timeoutMillis = 12_000) {
                        compose.onAllNodes(hasTestTag("calendar-assistant-open")).fetchSemanticsNodes().size == 1
                    }
                    compose.onNodeWithTag("calendar-assistant-open").assertIsDisplayed().performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    fun ask(prompt: String) {
                        input.performTextReplacement(prompt)
                        input.performImeAction()
                    }
                    ask("איפה לישון הלילה?")
                    val find = await(R.string.nantes_night_check)
                    assertEquals(0, calls.get())
                    find.performScrollTo().performClick()
                    awaitText(context.getString(R.string.nantes_night_hotel, "Fixture hotel", 3)).assertExists()
                    await(R.string.nantes_night_note).assertExists()
                    assertEquals(1, calls.get())
                    ask("Find a hotel on ${covered}")
                    await(R.string.calendar_assistant_stay_covered).assertExists()
                    compose.onNodeWithText(context.getString(R.string.nantes_night_check)).assertDoesNotExist()
                    assertEquals(1, calls.get())
                    assertEquals(listOf(stay), dao.stays(trip.id))
                    assertEquals(listOf(preserved), dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun calendarAssistantHandlesADayPlanAndEditableDraftsAboveTheCalendar() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ask-vuelty-${UUID.randomUUID()}.db"
        val trip = this.trip.copy(destinations = "Example City")
        val fixed = booking.copy(date = day.toString(), title = "Train")
        try {
            withDatabase(context, name) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency,
                    trip.interests, trip.pace, false), listOf(fixed), emptyList())
                withCalendar(db, ParisGardenReviewRuntime(clock::instant) { error("No provider request") },
                    selectedTrip = trip) {
                    val open = compose.onNodeWithTag("calendar-assistant-open")
                    open.performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    fun ask(prompt: String) {
                        input.performTextReplacement(prompt)
                        input.performImeAction()
                    }
                    ask("plan my day")
                    await(R.string.calendar_assistant_no_changes).assertExists()
                    assertEquals(listOf(fixed), dao.events(trip.id))
                    ask("Move Train to 15:00")
                    await(R.string.calendar_assistant_protected).assertExists()
                    ask("Add Coffee at 14:00")
                    await(R.string.calendar_assistant_review).assertExists()
                    assertEquals(listOf(fixed), dao.events(trip.id))
                    await(R.string.calendar_assistant_discard).performScrollTo().performClick()
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    ask("Add Coffee at 14:00")
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    compose.waitUntil(timeoutMillis = 12_000) {
                        dao.events(trip.id).any { it.title == "Coffee" && it.start == "14:00" && it.end == "14:30" }
                    }
                    assertEquals(fixed, dao.event(trip.id, fixed.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun calendarAssistantFillsWeekWithDatedActivitiesOnlyAfterApproval() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ask-activities-week-${UUID.randomUUID()}.db"
        val first = LocalDate.of(2026, 12, 13)
        val second = first.plusDays(1)
        val trip = this.trip.copy(destinations = "Nantes, France", start = first.minusDays(4), end = first.plusDays(6))
        val preserve = booking.copy(date = first.toString(), start = "08:00", end = "10:00",
            travelTiming = "1|${first}T08:00|Europe/Paris|+01:00|${first}T10:00|Europe/Paris|+01:00")
        val now = Instant.parse("2026-12-13T07:15:00Z")
        val reads = AtomicInteger()
        val runtime = NantesPreviewRuntime({ now }) { uri, _, _ ->
            reads.incrementAndGet()
            when (uri) {
                nantesGardenDataset -> nantesGardenHoursFixture()
                nantesMoatDataset -> nantesGardenHoursFixture().replace("E1016", "E4576")
                    .replace("1016", "4576").replace("Jardin des Plantes", "Jardin des douves du Château")
                    .replace("08:30", "08:00").replace("18:00", "19:00")
                    .replace("2026-11-01", "2026-09-01").replace("2027-03-14", "2027-06-30")
                    .replace("Fermeture exceptionnelle  les 24 et 31 décembre à 17h",
                        "Ouverture tous les jours de 8h à 19h. Du 1er juillet au 31 août : tous les jours de 8h à 20h")
                else -> error("Unexpected source")
            }
        }
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(preserve), emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, first, 0, nantesGardenZone.id))
                assertTrue(dao.writeConfirmedDayZone(trip.id, second, 1, nantesGardenZone.id))
                withCalendar(database, ParisGardenReviewRuntime({ now }) { error("No Paris source") },
                    selectedTrip = trip, nantesRuntime = runtime) {
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    assertEquals(0, reads.get())
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    fun ask() {
                        input.performTextReplacement("fill my week with activities")
                        input.performImeAction()
                    }
                    ask()
                    awaitText(context.getString(R.string.nantes_auto_day_option, "Jardin des Plantes", "10:00", "10:30"))
                        .assertExists()
                    awaitText(context.getString(R.string.nantes_auto_day_option, "Jardin des douves du Château", "08:00", "08:30"))
                        .assertExists()
                    await(R.string.calendar_assistant_discard).performScrollTo().performClick()
                    assertEquals(listOf(preserve), dao.events(trip.id))
                    assertEquals(2, reads.get())
                    input.performScrollTo()
                    ask()
                    await(R.string.calendar_assistant_week_add).performScrollTo().performClick()
                    compose.waitUntil(timeoutMillis = 12_000) { dao.events(trip.id).size == 3 }
                    val saved = dao.events(trip.id).filterNot { it.id == preserve.id }
                    assertEquals(setOf(first.toString(), second.toString()), saved.map { it.date }.toSet())
                    assertTrue(saved.all { it.notes.contains("https://metropole.nantes.fr/lieu/") })
                    assertEquals(preserve, dao.event(trip.id, preserve.id))
                    assertEquals(3L, dao.trip(trip.id)?.revision)
                    assertEquals(4, reads.get())
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun calendarAssistantRetriesParisEventsAndKeepsNoMatchesDistinctFromFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ask-paris-week-${UUID.randomUUID()}.db"
        val date = LocalDate.of(2026, 12, 13)
        val now = Instant.parse("2026-12-13T07:15:00Z")
        val trip = this.trip.copy(start = date, end = date.plusDays(6))
        val calls = AtomicInteger()
        val detailCalls = AtomicInteger()
        val feed = ParisEventFeed(now = { now }, get = { uri ->
            val call = calls.incrementAndGet()
            val expected = if (call == 4) ParisEventFeed.earlyWeekRequest(date, date.plusDays(3))
            else ParisEventFeed.weekRequest(date, date.plusDays(6))
            assertEquals(expected, uri)
            when (call) {
                1 -> throw java.net.SocketTimeoutException("Fixture timeout")
                2 -> """{"total_count":0,"results":[]}"""
                3 -> """{"total_count":40,"results":[
                 {"id":"off","title":"Wrong offset fixture","url":"https://www.paris.fr/evenements/offset",
                  "address_city":"Paris","lat_lon":{"lat":48.85,"lon":2.35},
                  "occurrences":"2026-12-19T10:00:00+02:00_2026-12-19T11:00:00+02:00"}]}"""
                4 -> """{"total_count":1,"results":[
                 {"id":"1234","title":"Paris listing fixture","url":"https://www.paris.fr/evenements/show-1234",
                  "address_city":"Paris","lat_lon":{"lat":48.85,"lon":2.35},
                  "occurrences":"2026-12-14T12:00:00+02:00_2026-12-14T13:00:00+02:00"}]}"""
                else -> error("Unexpected Paris week feed request")
            }
        }, getDetails = { uri ->
            assertEquals("/evenements/show-1234", uri.path)
            detailCalls.incrementAndGet()
            """<script type="application/ld+json">[{
                "@context":"https://schema.org","@type":"Event","url":"$uri",
                "eventStatus":"https://schema.org/EventScheduled",
                "location":{"address":{"addressLocality":"Paris"}},
                "startDate":"2026-12-14T12:00:00+01:00","endDate":"2026-12-14T13:00:00+01:00"
            }]</script>"""
        })
        try {
            withDatabase(context, name) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), emptyList(), emptyList())
                withCalendar(db, ParisGardenReviewRuntime({ now }) { error("No park source") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ ->
                        error("No Nantes source")
                    }, parisWeek = feed) {
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    assertEquals(0, calls.get())
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    input.performTextReplacement("plan my week")
                    input.performImeAction()
                    await(R.string.calendar_assistant_paris_unavailable).assertExists()
                    compose.onNodeWithText(context.getString(R.string.calendar_assistant_week_no_activity))
                        .assertDoesNotExist()
                    assertTrue(dao.events(trip.id).isEmpty())
                    val failedRevision = dao.trip(trip.id)?.revision
                    await(R.string.calendar_assistant_paris_retry).performScrollTo().performClick()
                    await(R.string.calendar_assistant_week_no_activity).assertExists()
                    compose.onNodeWithText(context.getString(R.string.calendar_assistant_paris_retry))
                        .assertDoesNotExist()
                    assertEquals(2, calls.get())
                    assertEquals(failedRevision, dao.trip(trip.id)?.revision)
                    assertTrue(dao.events(trip.id).isEmpty())
                    input.performScrollTo().performClick().performImeAction()
                    awaitText(context.getString(R.string.nantes_auto_day_option, "Paris listing fixture", "12:00", "13:00"))
                        .assertExists()
                    compose.onNodeWithTag("week-option-paris-off").assertDoesNotExist()
                    assertEquals(4, calls.get())
                    assertEquals(1, detailCalls.get())
                    assertTrue(dao.events(trip.id).isEmpty())
                    await(R.string.calendar_assistant_week_add).performScrollTo().performClick()
                    compose.waitUntil(timeoutMillis = 12_000) { dao.events(trip.id).size == 1 }
                    val saved = dao.events(trip.id).single()
                    assertEquals("2026-12-14", saved.date)
                    assertEquals("12:00", saved.start)
                    assertEquals("13:00", saved.end)
                    assertFalse(saved.locked)
                    assertTrue(saved.notes.contains("https://www.paris.fr/evenements/show-1234"))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun calendarAssistantPlansWeekAndSavesFutureBreakOnlyAfterApproval() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-assistant-range-${UUID.randomUUID()}.db"
        val now = Instant.parse("2026-12-11T12:00:00Z")
        val date = now.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val future = date.plusMonths(1)
        val trip = this.trip.copy(destinations = "Example City", start = date, end = future.plusDays(2))
        val protected = booking.copy(date = future.toString(), title = "Train",
            travelTiming = "1|${future}T11:00|Europe/Paris|+01:00|${future}T11:30|Europe/Paris|+01:00")
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(protected), emptyList())
                withCalendar(db, ParisGardenReviewRuntime({ now }) { error("No online sources for Example City") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ -> error("No provider") }) {
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    fun ask(prompt: String) {
                        input.performTextReplacement(prompt)
                        input.performImeAction()
                    }
                    ask("plan my week")
                    awaitText(context.getString(R.string.calendar_assistant_week_no_source, trip.destinations)).assertExists()
                    compose.onNodeWithText(context.getString(R.string.calendar_assistant_week_add)).assertDoesNotExist()
                    ask("Show my week")
                    await(R.string.calendar_assistant_no_changes).assertExists()
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    ask("add a break today or in a month")
                    await(R.string.calendar_assistant_one_date).assertExists()
                    ask("add a 20-minute break in a month after 11:15")
                    await(R.string.calendar_assistant_review).assertExists()
                    assertEquals(listOf(protected), dao.events(trip.id))
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    compose.waitUntil(timeoutMillis = 12_000) {
                        dao.events(trip.id).any { it.date == future.toString() && it.start == "11:30" && it.end == "11:50" }
                    }
                    assertEquals(protected, dao.event(trip.id, protected.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test
    fun askBreakUsesConfirmedCalendarDateAcrossMidnightAndReviewsExplicitFutureDateOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-break-trip-clock-${UUID.randomUUID()}.db"
        val now = Instant.parse("2026-12-11T08:00:00Z")
        val day = LocalDate.parse("2026-12-10")
        val future = day.plusMonths(1)
        val trip = this.trip.copy(destinations = "Example City", start = day, end = future.plusDays(1))
        val locked = booking.copy(date = day.toString(), title = "Protected train", start = "22:00",
            end = "22:45", travelTiming = null, locked = true)
        val zone = "Pacific/Honolulu"
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(locked), emptyList())
                assertTrue(TripRepository(dao).setConfirmedDayZone(trip.id, day, 0L, zone))
                withCalendar(db, ParisGardenReviewRuntime({ now }) { error("No online sources") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ ->
                        error("No online sources")
                    }) {
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    fun ask(prompt: String) {
                        val input = compose.onNodeWithTag("calendar-assistant-input")
                        input.performScrollTo().performTextReplacement(prompt)
                        input.performImeAction()
                    }
                    val title = context.getString(R.string.calendar_assistant_break)
                    fun after(start: String, end: String) = context.getString(R.string.calendar_assistant_after,
                        title, start, end)
                    ask("Add a 30-minute break today")
                    awaitText(context.getString(R.string.calendar_assistant_break_trip_clock, zone)).assertExists()
                    awaitText(after("22:45", "23:15")).assertExists()
                    assertEquals(listOf(locked), dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    await(R.string.calendar_assistant_discard).performScrollTo().performClick()
                    assertEquals(listOf(locked), dao.events(trip.id))
                    assertEquals(1L, dao.trip(trip.id)?.revision)

                    ask("Add a 30-minute break on $future after 09:45")
                    awaitText(after("09:45", "10:15")).assertExists()
                    assertEquals(listOf(locked), dao.events(trip.id))
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    compose.waitUntil(12_000) { dao.trip(trip.id)?.revision == 2L }
                    assertEquals(locked, dao.event(trip.id, locked.id))
                    val added = dao.events(trip.id).single { it.id != locked.id }
                    assertEquals(future.toString(), added.date)
                    assertEquals("09:45", added.start)
                    assertEquals("10:15", added.end)
                }
            }
            withDatabase(context, file) { db ->
                val saved = db.travelDao().events(trip.id)
                assertEquals(locked, saved.single { it.id == locked.id })
                assertEquals(future.toString(), saved.single { it.id != locked.id }.date)
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test
    fun askWeekFreeShowsOnlyMatchingLocalWindowsAndOpensTheChosenDayWithoutWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-week-free-${UUID.randomUUID()}.db"
        val now = Instant.parse("2026-12-11T08:00:00Z")
        val start = LocalDate.parse("2026-12-11")
        val monday = start.plusDays(3)
        val tuesday = monday.plusDays(1)
        val trip = this.trip.copy(destinations = "Example City", start = start, end = tuesday)
        val train = booking.copy(date = monday.toString(), title = "Monday protected train",
            start = "14:00", end = "14:45", travelTiming = null)
        val hotel = booking.copy(id = "tuesday-protected", date = tuesday.toString(),
            title = "Tuesday protected conference", start = "14:00", end = "23:59", travelTiming = null)
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, start.toString(), tuesday.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(train, hotel), emptyList())
                assertTrue(TripRepository(dao).setConfirmedDayZone(trip.id, start, 0L, "Pacific/Honolulu"))
                withCalendar(db, ParisGardenReviewRuntime({ now }) { error("No online sources") },
                    selectedTrip = trip, nantesRuntime = NantesPreviewRuntime({ now }) { _, _, _ ->
                        error("No online sources")
                    }) {
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("calendar-assistant-open")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    input.performTextReplacement("Find 45 minutes free next week after 14:00")
                    input.performImeAction()
                    val exact = context.getString(R.string.calendar_assistant_week_free_slot,
                        "14:45", "15:30", "Pacific/Honolulu")
                    awaitText(exact).assertExists()
                    await(R.string.calendar_assistant_week_free_no_slot).assertExists()
                    compose.onNodeWithTag("assistant-week-open-${tuesday.plusDays(1)}").assertDoesNotExist()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(setOf(train, hotel), dao.events(trip.id).toSet())
                    compose.onNodeWithTag("assistant-week-open-$tuesday").performScrollTo().performClick()
                    awaitText("Tuesday protected conference").assertExists()
                    compose.onNodeWithTag("calendar-assistant-sheet").assertDoesNotExist()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(setOf(train, hotel), dao.events(trip.id).toSet())
                }
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test
    fun askDatedMoveRefusesProtectedAndAmbiguousEventsAndChecksRevisionBeforeSaving() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-ask-move-${UUID.randomUUID()}.db"
        val now = Instant.parse("2026-12-11T08:00:00Z")
        val today = LocalDate.parse("2026-12-10")
        val future = today.plusMonths(1)
        val trip = this.trip.copy(destinations = "Example City", start = today, end = future.plusDays(1))
        val train = booking.copy(date = today.toString(), title = "Protected train", start = "09:00",
            end = "10:00", travelTiming = null, locked = true)
        val coffee = train.copy(id = "coffee", title = "Coffee break with Alex", start = "10:00", end = "10:30",
            category = Category.FOOD.name, locked = false, notes = "Keep the window table")
        val walk = coffee.copy(id = "walk1", title = "Morning walk", start = "11:00", end = "11:30")
        val walk2 = walk.copy(id = "walk2", start = "12:00", end = "12:30")
        val originals = listOf(train, coffee, walk, walk2)
        val futureMove = "Move Coffee break with Alex to 15:30 on $future"
        val after = context.getString(R.string.calendar_assistant_after, coffee.title, "15:30", "16:00")
        val nantes = NantesPreviewRuntime({ now }) { _, _, _ -> error("No online sources") }
        val paris = ParisGardenReviewRuntime({ now }) { error("No online sources") }
        fun openAssistant() {
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("calendar-assistant-open")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("calendar-assistant-open").performClick()
        }
        fun ask(prompt: String) {
            val input = compose.onNodeWithTag("calendar-assistant-input")
            input.performScrollTo().performTextReplacement(prompt)
            input.performImeAction()
        }
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, today.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), originals, emptyList())
                val repository = TripRepository(dao)
                assertTrue(repository.setConfirmedDayZone(trip.id, today, 0L, "Pacific/Honolulu"))
                val newer = Event(title = "Newer appointment", date = today, start = java.time.LocalTime.of(13, 0),
                    end = java.time.LocalTime.of(13, 30), category = Category.OTHER)
                withCalendar(db, paris, selectedTrip = trip, nantesRuntime = nantes) {
                    openAssistant()
                    ask("Move Protected train to 15:30 on $future")
                    await(R.string.calendar_assistant_protected).assertExists()
                    ask("Move Morning walk to 15:30 on $future")
                    await(R.string.calendar_assistant_ambiguous).assertExists()
                    ask("Move Coffee break with Alex to 22:30 today")
                    awaitText(context.getString(R.string.calendar_assistant_after, coffee.title, "22:30", "23:00"))
                        .assertExists()
                    await(R.string.calendar_assistant_discard).performScrollTo().performClick()
                    ask(futureMove)
                    awaitText(after).assertExists()
                    assertEquals(originals.toSet(), dao.events(trip.id).toSet())
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    val seen = repository.workspace(trip.id).calendar
                    assertTrue(repository.persist(trip.id, CalendarSnapshot(2L, seen.events + newer), emptySet()))
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    awaitText(newer.title).assertExists()
                    assertEquals(coffee, dao.event(trip.id, coffee.id))
                    assertEquals(train, dao.event(trip.id, train.id))
                    assertEquals(2L, dao.trip(trip.id)?.revision)
                }
                withCalendar(db, paris, selectedTrip = trip, nantesRuntime = nantes) {
                    openAssistant()
                    ask(futureMove)
                    awaitText(after).assertExists()
                    assertEquals(coffee, dao.event(trip.id, coffee.id))
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    compose.waitUntil(12_000) { dao.trip(trip.id)?.revision == 3L }
                    assertEquals(coffee.copy(date = future.toString(), start = "15:30", end = "16:00"),
                        dao.event(trip.id, coffee.id))
                    assertEquals(train, dao.event(trip.id, train.id))
                    assertNotNull(dao.event(trip.id, newer.id))
                }
            }
            withDatabase(context, file) { db ->
                assertEquals(future.toString(), db.travelDao().event(trip.id, coffee.id)?.date)
                assertEquals(train, db.travelDao().event(trip.id, train.id))
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test
    fun askShowsSavedRouteGapsForAnUnsupportedCityWithoutReadingProvidersOrMovingStops() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-saved-route-${UUID.randomUUID()}.db"
        val trip = this.trip.copy(destinations = "Wellington, New Zealand")
        val first = booking.copy(id = "museum", date = day.toString(), title = "Te Papa",
            start = "10:00", end = "11:00", category = Category.SIGHTSEEING.name,
            location = "Cable Street, Wellington", travelTiming = null, locked = true)
        val second = first.copy(id = "gardens", title = "Botanic Garden", start = "11:45", end = "12:45",
            location = "Glenmore Street, Wellington", locked = false)
        val third = second.copy(id = "gallery", title = "Gallery stop", start = "13:15", end = "14:00", location = "")
        val stops = setOf(first, second, third)
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), stops.toList(), emptyList())
                withCalendar(db, ParisGardenReviewRuntime(clock::instant) { error("No garden hours requested") },
                    selectedTrip = trip, walkSources = ParisWalkReviewSources(route = { _, _ -> error("No route requested") }),
                    nantesRuntime = NantesPreviewRuntime(clock::instant) { _, _, _ -> error("No source requested") }) {
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasTestTag("calendar-assistant-open")).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    fun ask(text: String) {
                        input.performScrollTo().performTextReplacement(text)
                        input.performImeAction()
                    }
                    ask("Show my route")
                    await(R.string.calendar_assistant_route_saved_title).assertExists()
                    await(R.string.calendar_assistant_route_protected).assertExists()
                    awaitText(context.getString(R.string.calendar_assistant_route_leg_directions, first.title, second.title))
                        .assertExists()
                    awaitText(context.getString(R.string.calendar_assistant_route_leg_location, second.title, third.title))
                        .assertExists()
                    ask("Replan my route")
                    await(R.string.calendar_assistant_route_not_verified).assertExists()
                    await(R.string.calendar_assistant_route_saved_title).assertExists()
                    compose.onNodeWithText(context.getString(R.string.calendar_assistant_apply)).assertDoesNotExist()
                    assertEquals(stops, dao.events(trip.id).toSet())
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                }
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test
    fun askVueltyChecksPinnedParisRouteAndStagesOnlyTheSecondStop() =
        verifyPinnedParisRoute(conflictingVisit = false)

    @Test
    fun askVueltyDoesNotCallTheRouteFeasibleWhenAVisitConflicts() =
        verifyPinnedParisRoute(conflictingVisit = true)

    private fun verifyPinnedParisRoute(conflictingVisit: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "vuelty-route-ask-${UUID.randomUUID()}.db"
        val first = booking.copy(id = "first", date = day.toString(), title = "Jardin Nelson Mandela",
            start = "10:00", end = "10:30", category = Category.SIGHTSEEING.name,
            location = "Jardin Nelson Mandela", travelTiming = null)
        val second = booking.copy(id = "second", date = day.toString(), title = "Jardin des Tuileries",
            start = "10:40", end = "11:10", category = Category.SIGHTSEEING.name,
            location = "Jardin des Tuileries", locked = false, travelTiming = null)
        val scheduledSecond = if (conflictingVisit) second.copy(start = "11:00", end = "11:30") else second
        val protectedVisit = booking.copy(id = "protected-appointment", date = day.toString(),
            start = "11:10", end = "11:25", category = Category.OTHER.name, travelTiming = null)
        val savedEvents = if (conflictingVisit) listOf(first, scheduledSecond, protectedVisit) else listOf(first, second)
        val calls = AtomicInteger()
        val routeClock = AtomicReference(now)
        val walks = ParisWalkReviewSources(route = { from, to ->
            assertEquals(IgnRoutePoint(2.342577, 48.862258), from)
            assertEquals(IgnRoutePoint(2.330183, 48.864231), to)
            calls.incrementAndGet()
            IgnWalkingRouteResult.Available(1081.1, 1075.3, listOf(
                IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342488, 48.862269),
                IgnRoutePoint(2.330249, 48.864192), IgnRoutePoint(2.330172, 48.864217),
            ), java.net.URI("https://cartes.gouv.fr"), "IGN BD TOPO", day.minusDays(1).toString(), routeClock.get())
        })
        try {
            withDatabase(context, file) { db ->
                val dao = db.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), bookingDate.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    savedEvents, emptyList())
                assertTrue(dao.writeConfirmedDayZone(trip.id, day, 0, "Europe/Paris"))
                withCalendar(db, ParisGardenReviewRuntime(routeClock::get) { error("No garden hours requested") },
                    walkSources = walks, nantesRuntime = NantesPreviewRuntime(routeClock::get)) {
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    assertEquals(0, calls.get())
                    val input = compose.onNodeWithTag("calendar-assistant-input")
                    input.performTextReplacement("Replan my route")
                    input.performImeAction()
                    awaitText(context.getString(R.string.calendar_assistant_route_minutes, first.title, second.title, 18))
                        .assertExists()
                    awaitText(context.getString(R.string.calendar_assistant_route_graph_date, day.minusDays(1).toString()))
                        .assertExists()
                    await(R.string.calendar_assistant_route_source).assertExists()
                    if (conflictingVisit) {
                        await(R.string.calendar_assistant_route_conflict).assertExists()
                        compose.onNodeWithText(context.getString(R.string.calendar_assistant_apply)).assertDoesNotExist()
                        assertEquals(1, calls.get())
                        assertEquals(1L, dao.trip(trip.id)?.revision)
                        assertEquals(first, dao.event(trip.id, first.id))
                        assertEquals(scheduledSecond, dao.event(trip.id, second.id))
                        assertEquals(protectedVisit, dao.event(trip.id, protectedVisit.id))
                        return@withCalendar
                    }
                    awaitText(context.getString(R.string.calendar_assistant_after, second.title, "10:48", "11:18"))
                        .assertExists()
                    assertEquals(1, calls.get())
                    assertEquals(first, dao.event(trip.id, first.id))
                    assertEquals(second, dao.event(trip.id, second.id))
                    routeClock.set(now.plusSeconds(601))
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    await(R.string.calendar_assistant_route_expired).assertExists()
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(second, dao.event(trip.id, second.id))
                    input.performScrollTo().performClick().performImeAction()
                    awaitText(context.getString(R.string.calendar_assistant_after, second.title, "10:48", "11:18"))
                        .assertExists()
                    assertEquals(2, calls.get())
                    await(R.string.calendar_assistant_apply).performScrollTo().performClick()
                    compose.waitUntil(12_000) { dao.trip(trip.id)?.revision == 2L }
                    assertEquals(first, dao.event(trip.id, first.id))
                    assertEquals(second.copy(start = "10:48", end = "11:18"), dao.event(trip.id, second.id))
                }
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    private fun nantesGardenHoursFixture(): String {
        val rows = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
            .joinToString(",") { day ->
                """{"id_lieu":"E1016","id_obj":"1016","nom_complet":"Jardin des Plantes","categorie":"Parc",
                "periode":"Basse saison","type_horaire":"Ouverture normale","h24":"Non","rdv":"Non",
                "jour_exception":null,"info_complementaire_periode":null,
                "info_complementaire":"Fermeture exceptionnelle  les 24 et 31 décembre à 17h",
                "datedebut":"2026-11-01","datefin":"2027-03-14","jour":"$day","heuredebut":"08:30","heurefin":"18:00"}"""
            }
        return """{"total_count":7,"results":[$rows]}"""
    }

    private fun chooseReview(context: Context) {
        val review = compose.onNodeWithText(context.getString(R.string.itinerary_approve_review))
        val list = compose.onNodeWithTag("selected-day-review-list")
        compose.waitUntil(timeoutMillis = 12_000) { list.isDisplayed() }
        // Drive the lazy list with touch. The framework's descendant scan can
        // read a stale semantics node on the instrumentation thread during remeasure.
        // Prior assertions may leave the list below the approval control.
        if (!review.isDisplayed()) list.performScrollToIndex(0)
        var swipes = 0
        while (!review.isDisplayed() && swipes < 12) {
            list.performTouchInput {
                swipeUp(startY = height * 0.80f, endY = height * 0.32f, durationMillis = 500)
            }
            compose.waitForIdle()
            swipes++
        }
        review.assertIsDisplayed().performClick()
        await(R.string.itinerary_approve_title).assertIsDisplayed()
        val frozen = context.getString(
            R.string.itinerary_approve_details, context.getString(R.string.itinerary_garden_title), trip.title,
            day.toString(), "10:05", "10:50",
        )
        compose.onNodeWithText(frozen).assertIsDisplayed()
    }

    private fun selectView(view: String) {
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasTestTag("calendar-view-mode")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("calendar-view-mode").performClick()
        compose.onNodeWithTag("calendar-view-$view").performClick()
    }

    private fun openDay() {
        selectView("day")
        await(R.string.itinerary_preview_open).assertIsDisplayed()
    }

    private fun assertUnchanged(dao: TravelDao) {
        assertEquals(0L, dao.trip(trip.id)?.revision)
        assertEquals(listOf(booking), dao.events(trip.id))
        assertNull(dao.event(trip.id, reviewedGardenEventId(day)))
    }

    private fun await(resource: Int) =
        awaitText(InstrumentationRegistry.getInstrumentation().targetContext.getString(resource))

    private fun awaitText(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
        return compose.onNodeWithText(text)
    }

    @Test
    fun calendarKeepsDayZoomAndVisibleHourWhenActivityIsRecreated() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "calendar-recreate-${UUID.randomUUID()}.db"
        try {
            withDatabase(context, name) { database ->
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(),
                    bookingDate.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                    trip.pace, false), listOf(booking), emptyList())
                withCalendar(database, ParisGardenReviewRuntime(clock::instant) {
                    error("Restoring the calendar must not call a provider")
                }) { recreate ->
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-grid-date-$bookingDate").performClick()
                    awaitText("Sat, Dec 12").assertIsDisplayed()
                    selectView("grid")
                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-grid-date-$bookingDate").assertIsSelected()
                    val reset = compose.onNodeWithTag("calendar-zoom-reset")
                    val percent = java.text.NumberFormat.getPercentInstance(context.resources.configuration.locales[0])
                        .format(1.2)
                    compose.onNodeWithTag("calendar-zoom-in").performClick()
                    reset.assertTextContains(percent)
                    val jump = compose.onNodeWithTag("calendar-hour-jump")
                    jump.performClick()
                    compose.onNodeWithTag("calendar-hour-options")
                        .performScrollToNode(hasTestTag("calendar-hour-option-16"))
                    compose.onNodeWithTag("calendar-hour-option-16").performClick()
                    val afternoon = compose.onNodeWithTag("calendar-grid-slot-$bookingDate-16:30")
                    val body = compose.onNodeWithTag("calendar-grid-body")
                    fun afternoonOffset(): Float = afternoon.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top -
                        body.fetchSemanticsNode().boundsInRoot.top
                    val originalOffset = afternoonOffset()

                    recreate()

                    awaitText("Dec 11 – Dec 12").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-grid-date-$bookingDate").assertIsSelected()
                    reset.assertTextContains(percent)
                    val restoredOffset = afternoonOffset()
                    val tolerance = 2 * context.resources.displayMetrics.density
                    assertTrue("16:30 moved from $originalOffset to $restoredOffset px",
                        kotlin.math.abs(restoredOffset - originalOffset) <= tolerance)
                    assertUnchanged(dao)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun withCalendar(
        database: TravelDatabase,
        runtime: ParisGardenReviewRuntime,
        selectedTrip: Trip = trip,
        walkSources: ParisWalkReviewSources = ParisWalkReviewSources(),
        monceauReader: (LocalDate) -> PublishedMonceauHours? = { null },
        palaisReader: (LocalDate) -> PublishedPalaisRoyalHours? = { null },
        nantesRuntime: NantesPreviewRuntime = NantesPreviewRuntime(),
        hotelReader: (LocalDate) -> List<NantesHotelListing>? = { error("Unexpected hotel registry read") },
        parisWeek: ParisEventFeed = ParisEventFeed(get = { error("Unexpected Paris week call") }),
        block: (() -> Unit) -> Unit,
    ) {
        val repository = TripRepository(database.travelDao())
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        fun mountCalendar() {
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        CompositionLocalProvider(
                            LocalParisGardenReviewRuntime provides runtime,
                            LocalParisWalkReviewSources provides walkSources,
                            LocalMonceauHoursReader provides monceauReader,
                            LocalPalaisRoyalHoursReader provides palaisReader,
                            LocalNantesPreviewRuntime provides nantesRuntime,
                            LocalNantesHotelReader provides hotelReader,
                            LocalParisWeekEventFeed provides parisWeek,
                        ) {
                            TripCalendar(activity, repository, selectedTrip, onTrips = {})
                        }
                    }
                }
            }
        }
        try {
            mountCalendar()
            block {
                scenario.recreate()
                mountCalendar()
            }
        } finally {
            scenario.close()
        }
    }

    private fun withDatabase(context: Context, name: String, block: (TravelDatabase) -> Unit) {
        val database = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        try {
            block(database)
        } finally {
            database.close()
        }
    }

    /** Isolated fixture, shaped like the official source. Not live provider or availability evidence. */
    private fun officialPageFixture(): String {
        val rows = "Lundi Mardi Mercredi Jeudi Vendredi Samedi Dimanche".split(" ")
            .joinToString("") { "<dt>$it</dt><dd>24/24&nbsp;h</dd>" }
        return "<h1>Jardin Nelson Mandela</h1><h2>Horaires</h2>" +
            "<div>Du 01/12/2026 au 31/12/2026</div><dl>$rows</dl>" +
            "<a>Tableau des horaires des parcs et jardins</a>"
    }
}
