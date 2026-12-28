package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarAssistantGuideUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun unsupportedSendShowsUnavailableInsteadOfSilentIdleAndCalendarCommandsStillWork() =
        exercisePlainAsk("Kyoto, Japan")

    @Test fun emptyDestinationAsksForTripDestinationWithoutRawMidnightGapOrWrites() =
        exercisePlainAsk("")

    private fun exercisePlainAsk(destination: String) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Ask fixture", destinations = destination, start = date, end = date.plusDays(1))
        val calls = AtomicInteger()
        val guide = OnlineTravelGuide { calls.incrementAndGet(); error("Unexpected search") }
        val clock = NantesPreviewRuntime({ java.time.Instant.parse("2026-12-15T07:00:00Z") }) { _, _, _ ->
            error("Unexpected network")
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
                scenario.onActivity { activity -> activity.setContent { MaterialTheme {
                    CompositionLocalProvider(LocalOnlineTravelGuide provides guide, LocalNantesPreviewRuntime provides clock) {
                        TripCalendar(activity, repository, trip, onTrips = {})
                    }
                } } }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("calendar-assistant-open").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("calendar-assistant-open").performClick()
                compose.onAllNodesWithTag("calendar-assistant-input").assertCountEquals(1)
                compose.onAllNodesWithTag("calendar-assistant-send").assertCountEquals(1)
                compose.onAllNodesWithTag("assistant-plan-suggestion").assertCountEquals(1)
                compose.onNodeWithTag("local-travel-model-panel").assertDoesNotExist()
                compose.onNodeWithTag("independent-engine-state").assertDoesNotExist()
                compose.onNodeWithTag("independent-qwen-model").assertDoesNotExist()
                if (target.packageName == "com.vuelty.travel.preview" || BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) {
                    compose.onNodeWithTag("assistant-ai-settings").performScrollTo().performClick()
                    compose.onNodeWithTag("ai-offline-settings").assertIsDisplayed()
                    compose.onAllNodes(hasAnyAncestor(hasTestTag("ai-offline-settings")) and
                        hasTestTag("calendar-assistant-input")).assertCountEquals(0)
                    compose.onNodeWithTag("ai-offline-settings-done").performClick()
                    compose.onNodeWithTag("ai-offline-settings").assertDoesNotExist()
                }
                compose.onNodeWithTag("calendar-assistant-input").performScrollTo().performTextReplacement("hello how are you?")
                compose.onNodeWithTag("calendar-assistant-send").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("calendar-assistant-unavailable").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("calendar-assistant-unavailable").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("calendar-assistant-input").performScrollTo().performTextReplacement("Plan my day")
                compose.onNodeWithTag("assistant-plan-suggestion").assertDoesNotExist()
                compose.onAllNodesWithTag("calendar-assistant-send").assertCountEquals(1)
                compose.onNodeWithTag("calendar-assistant-send").performClick()
                val empty = target.getString(R.string.calendar_assistant_empty)
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(empty).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText(target.getString(R.string.calendar_assistant_windows)).assertDoesNotExist()
                compose.onNodeWithText(target.getString(R.string.calendar_assistant_no_changes)).assertDoesNotExist()
                compose.onNodeWithTag("assistant-plan-open-day").performScrollTo().assertIsDisplayed()
                if (destination.isBlank()) {
                    compose.onNodeWithText(target.getString(R.string.calendar_assistant_week_no_destination))
                        .performScrollTo().assertIsDisplayed()
                }
                assertEquals(0, calls.get())
                assertTrue(dao.events(trip.id).isEmpty())
            } finally { scenario.close() }
        } finally { db.close() }
    }

    @Test fun naturalRouteQuestionShowsSelectedDayGapAndOverlapWithoutNetworkOrWrites() =
        exerciseSavedRoute("What's my route?")

    @Test fun hebrewRouteQuestionShowsSelectedDayGapAndOverlapWithoutNetworkOrWrites() =
        exerciseSavedRoute("מה המסלול שלי?", gapEndKnown = false, expectHebrew = true)

    private fun exerciseSavedRoute(question: String, gapEndKnown: Boolean = true, expectHebrew: Boolean = false) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val arrivalDate = date.plusDays(1)
        val trip = Trip(title = "Route review", destinations = "Kyoto, Japan", start = date, end = arrivalDate)
        val calls = AtomicInteger()
        val guide = OnlineTravelGuide {
            calls.incrementAndGet()
            error("Asking about the saved route must not search")
        }
        val clock = NantesPreviewRuntime({ java.time.Instant.parse("2026-12-15T07:00:00Z") }) { _, _, _ ->
            error("Asking about the saved route must not check live directions")
        }
        val db = Room.inMemoryDatabaseBuilder(target, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val first = EventRow(trip.id, "first-stop", if (expectHebrew) "First visit (Museum) 2" else "First visit", date.toString(),
                "10:00", "10:30", Category.SIGHTSEEING.name, if (expectHebrew) "Kyoto, Japan (East)" else "First venue", "", false)
            val next = EventRow(trip.id, "protected-stop", "Reserved lunch", date.toString(),
                "10:55", "11:30", Category.FOOD.name, "Second venue", "", true)
            val overlap = EventRow(trip.id, "overlapping-stop", "Third visit", date.toString(),
                "11:05", "11:15", Category.SIGHTSEEING.name, "", "", false)
            val later = EventRow(trip.id, "later-stop", "Fourth visit", date.toString(),
                "11:20", "12:00", Category.SIGHTSEEING.name, "Fourth visit", "", false)
            val appointment = EventRow(trip.id, "appointment", "Local appointment", date.toString(),
                "10:15", "10:25", Category.OTHER.name, "", "", false)
            val duringGap = if (gapEndKnown) {
                EventRow(trip.id, "gap-appointment", "Check-in call", date.toString(),
                    "10:35", "10:45", Category.OTHER.name, "", "", false)
            } else {
                EventRow(trip.id, "earlier-visit", "Earlier visit", date.toString(),
                    "09:15", null, Category.SIGHTSEEING.name, "Earlier venue", "", false)
            }
            val travel = EventRow(trip.id, "travel-stop", "Evening train", date.toString(),
                "18:00", null, Category.TRANSIT.name, "Kyoto Station", "", true,
                travelTiming = "1|${date}T18:00|Asia/Tokyo|+09:00|${arrivalDate}T02:00|Asia/Tokyo|+09:00")
            val unverifiedTravel = travel.copy(id = "unverified-travel", title = "Unverified train",
                start = "21:00", travelTiming = "1|${date}T21:00|Asia/Tokyo|+08:00|${arrivalDate}T03:00|Asia/Tokyo|+09:00")
            val events = listOf(first, appointment, duringGap, next, overlap, later, travel, unverifiedTravel)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(),
                trip.end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                trip.pace, false), events, emptyList())
            val initialRows = dao.events(trip.id)
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalOnlineTravelGuide provides guide, LocalNantesPreviewRuntime provides clock) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                if (!expectHebrew) {
                    val markerTag = "calendar-grid-arrival-$arrivalDate"
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag(markerTag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag(markerTag, useUnmergedTree = true).assertIsDisplayed()
                    compose.onNodeWithTag("calendar-grid-date-$arrivalDate")
                        .assertContentDescriptionContains("Transit arrivals: 1", substring = true)
                }
                compose.onNodeWithTag("calendar-assistant-open").performClick()
                compose.onNodeWithTag("calendar-assistant-input").performTextReplacement(question)
                compose.onNodeWithTag("calendar-assistant-input").performImeAction()
                val gap = target.getString(
                    if (gapEndKnown) R.string.calendar_assistant_route_scheduled_gap_busy
                    else R.string.calendar_assistant_route_scheduled_gap_uncertain_hebrew, 25,
                )
                if (expectHebrew) {
                    assertEquals("המסלול מהיומן שלך", target.getString(R.string.calendar_assistant_route_saved_title_hebrew))
                }
                fun label(default: Int, hebrew: Int) = if (expectHebrew) hebrew else default
                val heading = target.getString(label(R.string.calendar_assistant_route_saved_title,
                    R.string.calendar_assistant_route_saved_title_hebrew))
                // RLM + LTR embedding + PDF + RLM keeps each Latin name, and the
                // entire range as one token, inside the Hebrew paragraph direction.
                fun latinInRoute(value: String) =
                    if (expectHebrew) "\u200F\u202A$value\u202C\u200F" else value
                val firstRange = if (expectHebrew) target.getString(
                    R.string.calendar_assistant_route_stop_hebrew, latinInRoute("10:00–10:30"), latinInRoute(first.title),
                ) else target.getString(R.string.calendar_assistant_route_stop_range, "10:00", "10:30", first.title)
                val locationLabel = label(R.string.calendar_assistant_route_saved_location, R.string.calendar_assistant_route_saved_location_hebrew)
                val firstLocation = target.getString(locationLabel, latinInRoute(first.location))
                val repeatedLocation = target.getString(locationLabel, latinInRoute(later.location))
                val overlapLabel = label(R.string.calendar_assistant_route_leg_overlap, R.string.calendar_assistant_route_leg_overlap_hebrew)
                val conflict = target.getString(overlapLabel, latinInRoute(next.title), latinInRoute(overlap.title))
                val nonAdjacentConflict = target.getString(overlapLabel, latinInRoute(next.title), latinInRoute(later.title))
                val appointmentConflict = target.getString(overlapLabel, latinInRoute(appointment.title), latinInRoute(first.title))
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(appointmentConflict).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(firstRange).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(firstLocation).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(gap).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(conflict).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText(nonAdjacentConflict).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(repeatedLocation).assertDoesNotExist()
                if (!expectHebrew) {
                    compose.onNodeWithTag("saved-route-travel-${unverifiedTravel.id}").performScrollTo().performClick()
                    val unverified = target.getString(R.string.calendar_travel_timing_unverified)
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(unverified).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText(unverified).assertIsDisplayed()
                    compose.onNodeWithTag("open-route-arrival-day").assertDoesNotExist()
                    compose.onNodeWithTag("open-route-departure-day").assertDoesNotExist()
                    compose.onNodeWithTag("return-to-saved-route").performClick()
                    compose.onNodeWithTag("saved-route-travel-${travel.id}").performScrollTo().performClick()
                    val start = target.getString(R.string.calendar_assistant_route_departure_timing,
                        "${date}T18:00", "Asia/Tokyo", "+09:00")
                    val end = target.getString(R.string.calendar_assistant_route_arrival_timing,
                        "${arrivalDate}T02:00", "Asia/Tokyo", "+09:00")
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(start).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText(end).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("Edit").assertDoesNotExist()
                    compose.onNodeWithText("Delete").assertDoesNotExist()
                    compose.onNodeWithTag("return-to-saved-route").performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithText(gap).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("calendar-assistant-input").assertTextContains(question)
                    compose.onNodeWithTag("saved-route-travel-${travel.id}").performScrollTo().performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("open-route-arrival-day").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("open-route-arrival-day").performClick()
                    compose.onNodeWithTag("calendar-assistant-sheet").assertDoesNotExist()
                    compose.onNodeWithTag("calendar-view-mode").assertTextContains("Day details", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Wed, Dec 16").assertIsDisplayed()
                    val calendarArrivalTag = "calendar-day-arrival-${travel.id}"
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag(calendarArrivalTag).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("No events").assertDoesNotExist()
                    compose.onNodeWithTag(calendarArrivalTag).performScrollTo().performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(end).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("Edit").assertDoesNotExist()
                    compose.onNodeWithTag("close-day-arrival").performClick()
                    compose.onNodeWithText("Wed, Dec 16").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-view-mode").performClick()
                    compose.onNodeWithTag("calendar-view-agenda").performClick()
                    val weekArrivalTag = "calendar-week-arrival-${travel.id}"
                    val agenda = compose.onNodeWithTag("calendar-week-agenda")
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("calendar-week-arrivals-loading").fetchSemanticsNodes().isEmpty()
                    }
                    agenda.performScrollToNode(hasTestTag(weekArrivalTag))
                    compose.onNodeWithTag(weekArrivalTag).assertIsDisplayed().performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(end).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("Edit").assertDoesNotExist()
                    compose.onNodeWithTag("close-day-arrival").performClick()
                    compose.onNodeWithTag("calendar-week-agenda").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-view-mode").performClick()
                    compose.onNodeWithTag("calendar-view-day").performClick()
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    compose.onNodeWithTag("calendar-assistant-input").performTextReplacement(question)
                    compose.onNodeWithTag("calendar-assistant-input").performImeAction()
                    val arrivalTag = "saved-route-arrival-${travel.id}"
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag(arrivalTag).fetchSemanticsNodes().isNotEmpty()
                    }
                    val arriving = compose.onNode(
                        hasText("Arriving today") and hasAnyAncestor(hasTestTag("calendar-assistant-sheet")),
                    )
                    observeCalendarInputFailure("calendar-route-arriving-label", geometry = {
                        val label = arriving.fetchSemanticsNode().boundsInRoot
                        val sheet = compose.onNodeWithTag("calendar-assistant-sheet").fetchSemanticsNode().boundsInRoot
                        "labelBounds=$label sheetBounds=$sheet"
                    }) {
                        arriving.performScrollTo().assertIsDisplayed()
                    }
                    compose.onNodeWithTag(arrivalTag).performScrollTo().performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(end).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodesWithTag("open-route-departure-day").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("open-route-arrival-day").assertDoesNotExist()
                    compose.onNodeWithTag("open-route-departure-day").performClick()
                    compose.onNodeWithTag("calendar-assistant-sheet").assertDoesNotExist()
                    compose.onNodeWithTag("calendar-view-mode").assertTextContains("Day details", substring = true).assertIsDisplayed()
                    compose.onNodeWithText("Tue, Dec 15").assertIsDisplayed()
                    compose.onNodeWithTag("calendar-assistant-open").performClick()
                    compose.onNodeWithTag("calendar-assistant-input")
                        .performTextReplacement("Show my saved route for $arrivalDate")
                    compose.onNodeWithTag("calendar-assistant-input").performImeAction()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag(arrivalTag).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag(arrivalTag).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText(target.getString(R.string.calendar_assistant_close))
                        .performScrollTo().performClick()
                    compose.onNodeWithText("Tue, Dec 15").assertIsDisplayed()
                }
                assertEquals(0, calls.get())
                assertEquals(initialRows, dao.events(trip.id))
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }

    @Test fun guideActivityRequiresExplicitSameDayTimesAndReviewBeforeLocalApply() =
        exerciseGuideActivity(findFreeSlot = false)

    @Test fun guideActivityFindsAFreeSlotWithoutMovingABookingOrWritingBeforeApply() =
        exerciseGuideActivity(findFreeSlot = true, diagnoseFreeSlot = true)

    @Test fun guidePairCancelsThenAppliesBothWithoutANewGuideReadDuringReview() =
        exerciseGuideActivity(findFreeSlot = true, pair = true)

    @Test fun guidePairCannotOverwriteANewerSavedCalendar() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, stale = true)

    @Test fun askLodgingUsesOnlyTheSavedCityAndSeparatesSearchFailureEmptyAndListingRetry() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Private holiday", destinations = "Kyoto, Japan", start = date, end = date.plusDays(1))
        val calls = AtomicInteger()
        val guide = OnlineTravelGuide { uri ->
            assertEquals("en.wikivoyage.org", uri.host)
            when (calls.getAndIncrement()) {
                0 -> {
                    assertEquals("q=Kyoto&limit=5", uri.query)
                    throw java.io.IOException("offline")
                }
                1 -> {
                    assertEquals("q=Kyoto&limit=5", uri.query)
                    """{"pages":[]}"""
                }
                2 -> {
                    assertEquals("q=Kyoto&limit=5", uri.query)
                    """{"pages":[{"title":"Kyoto","key":"Kyoto"}]}"""
                }
                3 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Kyoto", uri.query)
                    throw java.io.IOException("guide unavailable")
                }
                4 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Kyoto", uri.query)
                    """{"parse":{"title":"Kyoto","wikitext":"* {{sleep | name=Kyoto guide inn }}"}}"""
                }
                else -> error("Unexpected guide request")
            }
        }
        val db = Room.inMemoryDatabaseBuilder(target, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), emptyList(), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalOnlineTravelGuide provides guide) {
                                TripCalendar(activity, TripRepository(dao), trip, onTrips = {})
                            }
                        }
                    }
                }
                fun await(text: String) = compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                }
                fun click(text: String) {
                    await(text)
                    compose.onNodeWithText(text).performScrollTo().performClick()
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("calendar-assistant-open").performClick()
                await(target.getString(R.string.calendar_assistant_discover_lodging))
                val input = compose.onNodeWithTag("calendar-assistant-input")
                input.performTextReplacement("Where can I sleep?")
                input.performImeAction()
                val search = target.getString(R.string.travel_guide_find_lodging)
                await(search)
                assertEquals(0, calls.get())
                click(search)
                await(target.getString(R.string.travel_guide_unavailable))
                assertEquals(1, calls.get())
                click(search)
                await(target.getString(R.string.travel_guide_no_destination, trip.destinations))
                assertEquals(2, calls.get())
                click(search)
                click("Kyoto")
                await(target.getString(R.string.travel_guide_listings_unavailable, "Kyoto"))
                assertEquals(4, calls.get())
                click(target.getString(R.string.travel_guide_retry_listings))
                await(target.getString(R.string.travel_guide_lodging_verify))
                click("Kyoto guide inn")
                await(target.getString(R.string.travel_guide_listing_source, "Kyoto"))
                assertEquals(5, calls.get())
                assertTrue(dao.events(trip.id).isEmpty())
                assertTrue(dao.stays(trip.id).isEmpty())
                assertEquals(0L, dao.trip(trip.id)?.revision)
                compose.onNodeWithText(target.getString(R.string.calendar_assistant_apply)).assertDoesNotExist()
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
    }

    @Test fun planMyWeekFitsTwoKnownActivitiesAndSavesOnlyTheEditedSelectionOnApproval() =
        exerciseEditableGuideWeek(stale = false)

    @Test fun editingAStaleWeekProposalAndDiscardingDoesNotWriteAnything() =
        exerciseEditableGuideWeek(stale = true)

    @Test fun suggestTwoWeekDatesUsesLoadedListingsAndRetainsTheEditableApprovalFlow() =
        exerciseEditableGuideWeek(stale = false, suggest = true)

    @Test fun swappingWeekActivitiesRefitsBothDaysAndKeepsSelectionAttachedToTheVisit() =
        exerciseEditableGuideWeek(stale = false, swap = true)

    @Test fun swappingAStaleWeekProposalDoesNotWriteAnything() =
        exerciseEditableGuideWeek(stale = true, swap = true)

    @Test fun askForATimedWeekKeepsTheFloorAndUsesOnlyChosenTripDates() =
        exerciseEditableGuideWeek(stale = false, suggest = true, timed = true)

    @Test fun emptyDestinationTripStartsReviewedTwoDayItineraryWithoutImplicitRequestsOrWrites() =
        exerciseEditableGuideWeek(stale = false, suggest = true, starter = true)

    @Test fun threeDayReviewShowsNoFitAndAppliesOnlyChosenEditedDay() =
        exerciseEditableGuideWeek(stale = false, multi = true)

    @Test fun savedGuideReopensForMultiDayPlanningAndAppliesWithoutAProviderRead() =
        exerciseEditableGuideWeek(stale = false, multi = true, cachedGuide = true)

    @Test fun savedGuideReviewOpensTheUnresolvedDayWithoutSavingOrFetching() =
        exerciseEditableGuideWeek(stale = false, multi = true, cachedGuide = true, missingZone = true)

    @Test fun twoDayTripPlansWithSavedGuideWithoutAProviderRead() =
        exerciseEditableGuideWeek(stale = false, multi = true, cachedGuide = true, shortCached = true)

    @Test fun oneDayTripPlansWithSavedGuideAroundProtectedBooking() =
        exerciseEditableGuideWeek(stale = false, multi = true, cachedGuide = true, shortCached = true, singleDay = true)

    @Test fun tripStarterReachesLaterSavedGuideDatesWithoutImplicitSearch() =
        exerciseEditableGuideWeek(stale = false, starter = true, multi = true, cachedGuide = true, shortCached = true,
            laterWindow = true)

    private fun exerciseEditableGuideWeek(stale: Boolean, suggest: Boolean = false, swap: Boolean = false,
        timed: Boolean = false, starter: Boolean = false, multi: Boolean = false, cachedGuide: Boolean = false,
        shortCached: Boolean = false, singleDay: Boolean = false, laterWindow: Boolean = false, missingZone: Boolean = false,
    ) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val later = date.plusDays(1)
        val third = later.plusDays(1)
        val trip = Trip(title = "Private trip", destinations = "Kyoto, Japan", start = if (laterWindow) date.minusDays(7) else date, end = when { singleDay -> date; multi && !shortCached -> third; else -> later })
        val calls = AtomicInteger()
        val sourceLinks = java.util.concurrent.CopyOnWriteArrayList<String>()
        val linkRecorder = object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) { sourceLinks.add(uri) }
        }
        val guide = OnlineTravelGuide { uri ->
            when (calls.getAndIncrement()) {
                0 -> {
                    assertEquals("q=Kyoto&limit=5", uri.query)
                    """{"pages":[{"title":"Kyoto/Higashiyama","key":"Kyoto/Higashiyama"}]}"""
                }
                1 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Kyoto/Higashiyama", uri.query)
                    """{"parse":{"title":"Kyoto/Higashiyama","wikitext":"* {{see | name=Kiyomizu Temple }}\n* {{see | name=Kyoto National Museum }}\n* {{see | name=Third known listing }}"}}"""
                }
                else -> error("No hidden guide calls")
            }
        }
        val now = java.time.Instant.parse("2026-12-14T00:00:00Z")
        val clock = NantesPreviewRuntime({ now }) { _, _, _ -> error("No extra online providers") }
        val cacheDirectory = java.io.File(target.noBackupFilesDir, "offline-week-fixture-${java.util.UUID.randomUUID()}")
        if (cachedGuide) assertNotNull(SavedTravelGuideStore(cacheDirectory) { now.minusSeconds(86_400) }.save(
            trip.destinations, TravelGuideKind.Activities, TravelGuidePage("Kyoto/Higashiyama", null, "Kyoto/Higashiyama"),
            listOf("Kiyomizu Temple", "Kyoto National Museum", "Third known listing"),
        ))
        val file = "vuelty-guide-week-${java.util.UUID.randomUUID()}.db"
        val firstBooking = EventRow(trip.id, "train", "Train", date.toString(),
            "11:00", "12:00", Category.TRANSIT.name, "", "", true)
        val secondBooking = firstBooking.copy(id = "second-reservation", title = "Lunch reservation", date = later.toString(),
            start = "11:45", end = "13:00", category = Category.FOOD.name)
        val original = when {
            starter -> emptySet()
            singleDay -> setOf(firstBooking)
            multi && !shortCached -> setOf(firstBooking, secondBooking, firstBooking.copy(id = "protected-full-day", title = "Protected day",
                date = third.toString(), start = "00:00", end = "23:59"))
            else -> setOf(firstBooking, secondBooking)
        }
        val db = Room.databaseBuilder(target, TravelDatabase::class.java, file).build()
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(), trip.travelers,
                trip.budget, trip.currency, trip.interests, trip.pace, false), original.toList(), emptyList())
            if (starter || multi) listOf(date, later, third).filter { it <= trip.end && (!missingZone || it != third) }.forEach {
                dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, it), "Asia/Tokyo"))
            }
            val repository = TripRepository(dao)
            val newer = Event(title = "Other writer appointment", date = later, start = LocalTime.of(14, 30),
                end = LocalTime.of(15, 0), category = Category.OTHER)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalOnlineTravelGuide provides guide, LocalNantesPreviewRuntime provides clock,
                                LocalSavedTravelGuideStore provides SavedTravelGuideStore(cacheDirectory) { now },
                                androidx.compose.ui.platform.LocalUriHandler provides linkRecorder) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun await(value: String) = compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
                }
                fun click(value: String) {
                    await(value)
                    compose.onNodeWithText(value).performScrollTo().performClick()
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                if (starter) {
                    compose.onNodeWithTag("start-trip-itinerary").performClick()
                    await("Start an itinerary for Kyoto, Japan")
                    if (laterWindow) {
                        compose.onNodeWithTag("itinerary-window-previous").assertIsNotEnabled()
                        compose.onNodeWithTag("itinerary-window-next").performScrollTo().performClick()
                        compose.onNodeWithTag("itinerary-window-next").assertIsNotEnabled()
                        assertEquals(0, calls.get())
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                    }
                } else compose.onNodeWithTag("calendar-assistant-open").performClick()
                val input = compose.onNodeWithTag("calendar-assistant-input")
                if (timed) {
                    input.performTextReplacement("Plan my week after 25:00")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_week_window_invalid))
                    input.performTextReplacement("תכנני את השבוע אחרי 11:15 למשך 45 דקות לפעילות")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_week_window_floor, "11:15"))
                    assertEquals(0, calls.get())
                }
                if (!starter) {
                    input.performTextReplacement(if (timed) "Plan my week after 11:15 for 45 minutes per activity"
                        else "Plan my week")
                    input.performImeAction()
                }
                val search = target.getString(R.string.travel_guide_find_activities)
                await(search)
                assertEquals(0, calls.get())
                val auto = target.getString(R.string.travel_guide_week_suggest)
                val review = target.getString(R.string.travel_guide_week_review)
                if (cachedGuide) {
                    click(target.getString(R.string.travel_guide_saved_open))
                    await(target.getString(R.string.travel_guide_saved_date, "2026-12-13"))
                } else {
                    if (suggest) compose.onNodeWithText(auto).assertDoesNotExist()
                    click(search)
                    if (suggest) compose.onNodeWithText(auto).assertDoesNotExist()
                    click("Kyoto/Higashiyama")
                }
                if (multi) {
                    click(if (cachedGuide) "Plan with saved activities" else "Plan across several days")
                    await(target.getString(R.string.guide_multi_title))
                    val choices = listOf(date to "Kiyomizu Temple", later to "Kyoto National Museum", third to "Third known listing")
                        .filter { (candidateDate, _) -> candidateDate <= trip.end }
                    choices.forEach { (day, candidate) ->
                        compose.onNodeWithTag("guide-multi-date-$day").performScrollTo().performClick()
                        compose.onNodeWithTag("guide-multi-select").performScrollTo().performClick()
                        compose.onNodeWithTag("guide-multi-candidate-$candidate").performClick()
                        if (day == date && !singleDay) {
                            compose.onNodeWithText(target.getString(R.string.guide_multi_review)).assertIsNotEnabled()
                            compose.onNodeWithTag("guide-multi-date-$later").performScrollTo().performClick()
                            compose.onNodeWithTag("guide-multi-fix-incomplete").performScrollTo().performClick()
                        }
                        compose.onNodeWithTag("guide-multi-start").performScrollTo().performTextReplacement("11:15")
                        compose.onNodeWithTag("guide-multi-duration").performScrollTo().performTextReplacement("45")
                    }
                    compose.onNodeWithText(target.getString(R.string.guide_multi_review)).performClick()
                    await(target.getString(R.string.nantes_auto_day_option, "Kiyomizu Temple",
                        if (laterWindow) "11:15" else "12:00", if (laterWindow) "12:00" else "12:45"))
                    if (singleDay) {
                        assertEquals(original, dao.events(trip.id).toSet())
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        click(target.getString(R.string.travel_guide_week_apply))
                        compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                        val rows = dao.events(trip.id).toSet()
                        val addition = (rows - original).single()
                        assertEquals("Kiyomizu Temple", addition.title)
                        assertEquals("12:00", addition.start)
                        assertEquals(original, rows - addition)
                        assertTrue(addition.notes.contains("Saved guide listing from 2026-12-13T00:00:00Z"))
                        assertEquals(0, calls.get())
                        return
                    }
                    await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum",
                        if (laterWindow) "11:15" else "13:00", if (laterWindow) "12:00" else "13:45"))
                    if (missingZone) {
                        compose.onNodeWithTag("guide-multi-coverage").performScrollTo()
                            .assertTextContains("2 of 3", substring = true)
                        compose.onNodeWithTag("guide-multi-skipped-$third").performScrollTo()
                            .assertTextContains("Third known listing", substring = true)
                        compose.onNodeWithTag("guide-multi-open-zone-day-$third").performScrollTo().performClick()
                        compose.waitUntil(10_000) {
                            compose.onAllNodesWithTag("guide-multi-coverage").fetchSemanticsNodes().isEmpty()
                                && compose.onAllNodesWithTag("trip-day-clock-settings").fetchSemanticsNodes().isNotEmpty()
                        }
                        await("Protected day")
                        assertEquals(original, dao.events(trip.id).toSet())
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        assertNull(dao.meta(ConfirmedDayZone.key(trip.id, third)))
                        assertEquals(0, calls.get())
                        return
                    }
                    if (shortCached) compose.onNodeWithTag("guide-multi-skipped-$third").assertDoesNotExist()
                    else compose.onNodeWithTag("guide-multi-skipped-$third").performScrollTo().assertTextContains(
                        "No fitting slot for the selected activity and duration", substring = true)
                    assertEquals(original, dao.events(trip.id).toSet())
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    if (laterWindow) {
                        assertTrue(sourceLinks.isEmpty())
                        compose.onNodeWithTag("guide-review-cached-source").performScrollTo()
                            .assertTextContains("Kyoto/Higashiyama", substring = true)
                        compose.onNodeWithTag("guide-review-open-cached-source").performScrollTo().performClick()
                        assertEquals(listOf("https://en.wikivoyage.org/wiki/Kyoto/Higashiyama"), sourceLinks.toList())
                        assertEquals(0, calls.get())
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        click(target.getString(R.string.travel_guide_week_apply))
                        compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                        val additions = dao.events(trip.id).toSet() - original
                        assertEquals(2, additions.size)
                        assertEquals(setOf(date.toString(), later.toString()), additions.map { it.date }.toSet())
                        assertTrue(additions.all { it.notes.contains("Saved guide listing from 2026-12-13T00:00:00Z") })
                        assertTrue(dao.events(trip.id).toSet().containsAll(original))
                        compose.waitUntil(10_000) {
                            compose.onAllNodesWithText(target.getString(R.string.travel_guide_week_apply))
                                .fetchSemanticsNodes().isEmpty()
                        }
                        compose.onNodeWithContentDescription("Undo").performClick()
                        compose.onNodeWithText("Undo").performClick()
                        compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 2L }
                        assertEquals(original, dao.events(trip.id).toSet())
                        assertEquals(0, calls.get())
                        return
                    }
                    compose.onNodeWithTag("guide-week-visit-$date").performScrollTo().performClick().assertIsOff()
                    compose.onNodeWithTag("guide-week-edit-$later").performScrollTo().performClick()
                    val refitTime = compose.onNodeWithTag("guide-week-edit-time").performScrollTo()
                    refitTime.performTextReplacement("14:30")
                    refitTime.assertTextContains("14:30").performImeAction()
                    click(target.getString(R.string.travel_guide_week_refit))
                    await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum", "14:30", "15:15"))
                    assertEquals(original, dao.events(trip.id).toSet())
                    click(target.getString(R.string.travel_guide_week_apply))
                    compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                    val rows = dao.events(trip.id).toSet()
                    val addition = (rows - original).single()
                    assertEquals("Kyoto National Museum", addition.title)
                    assertEquals("14:30", addition.start)
                    assertEquals(later.toString(), addition.date)
                    assertEquals(original, rows - addition)
                    if (cachedGuide) {
                        assertTrue(addition.notes.contains("Saved guide listing from 2026-12-13T00:00:00Z"))
                        assertTrue(addition.notes.contains("https://en.wikivoyage.org/wiki/Kyoto/Higashiyama"))
                    }
                    assertEquals(if (cachedGuide) 0 else 2, calls.get())
                    return
                }
                if (suggest) {
                    await("Third known listing")
                    assertEquals(2, calls.get())
                    click(auto)
                    await(review)
                    compose.onNodeWithText(review).assertIsNotEnabled()
                    if (timed) {
                        compose.onNodeWithTag("guide-week-auto-start").assertTextContains("11:15")
                        compose.onNodeWithTag("guide-week-auto-first-minutes").assertTextContains("45")
                        compose.onNodeWithTag("guide-week-auto-second-minutes").assertTextContains("45")
                    }
                    compose.onNodeWithTag("guide-week-auto-start").performScrollTo().performTextReplacement("11:15")
                    compose.onNodeWithTag("guide-week-auto-first-$date").performScrollTo().performClick().assertIsSelected()
                    compose.onNodeWithTag("guide-week-auto-first-minutes").performScrollTo().performTextReplacement("45")
                    compose.onNodeWithTag("guide-week-auto-second-$date").assertIsNotEnabled()
                    compose.onNodeWithTag("guide-week-auto-second-$later").performScrollTo().performClick().assertIsSelected()
                    compose.onNodeWithTag("guide-week-auto-second-minutes").performScrollTo().performTextReplacement("60")
                    if (timed) {
                        compose.onNodeWithTag("guide-week-auto-first-${date.minusDays(1)}").assertDoesNotExist()
                        compose.onNodeWithTag("guide-week-auto-start").performScrollTo().performTextReplacement("11:14")
                        compose.onNodeWithText(review).assertIsNotEnabled()
                        compose.onNodeWithTag("guide-week-auto-start").performTextReplacement("11:15")
                    }
                } else {
                    click("Kiyomizu Temple")
                    click(target.getString(R.string.travel_guide_week_two))
                    await(review)
                    compose.onNodeWithText(review).assertIsNotEnabled()
                    compose.onNodeWithTag("guide-week-first-$date").performScrollTo().performClick().assertIsSelected()
                    compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("11:15")
                    compose.onNodeWithTag("guide-activity-start").assertTextContains("11:15")
                    compose.onNodeWithTag("guide-activity-duration").performScrollTo().performTextReplacement("45")
                    compose.onNodeWithTag("guide-activity-duration").assertTextContains("45")
                    compose.onNodeWithTag("guide-activity-second-Kyoto National Museum").performScrollTo().performClick()
                    compose.onNodeWithText("✓ Kyoto National Museum").assertExists()
                    compose.onNodeWithTag("guide-week-second-$date").assertIsNotEnabled()
                    compose.onNodeWithTag("guide-week-second-$later").performScrollTo().performClick().assertIsSelected()
                    compose.onNodeWithTag("guide-activity-second-duration").performScrollTo().performTextReplacement("60")
                    compose.onNodeWithTag("guide-activity-second-duration").assertTextContains("60")
                }
                if (starter) {
                    compose.onNodeWithText(review).assertIsEnabled().performClick()
                    await(target.getString(R.string.nantes_auto_day_option, "Kiyomizu Temple", "11:15", "12:00"))
                    await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum", "11:15", "12:15"))
                    assertTrue(dao.events(trip.id).isEmpty())
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(2, calls.get())
                    click(target.getString(R.string.travel_guide_week_apply))
                    compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 1L }
                    assertEquals(setOf("Kiyomizu Temple", "Kyoto National Museum"), dao.events(trip.id).map { it.title }.toSet())
                    assertEquals(setOf(date.toString(), later.toString()), dao.events(trip.id).map { it.date }.toSet())
                    assertEquals(2, calls.get())
                    return
                }
                try {
                    compose.onNodeWithText(review).assertIsEnabled().performClick()
                    await(target.getString(R.string.nantes_auto_day_option, "Kiyomizu Temple", "12:00", "12:45"))
                } catch (failure: Throwable) {
                    throw AssertionError("Week review did not show the first slot:\n" + compose.onRoot().printToString(), failure)
                }
                await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum", "13:00", "14:00"))
                assertEquals(original, dao.events(trip.id).toSet())
                assertEquals(0L, dao.trip(trip.id)?.revision)
                assertEquals(2, calls.get())
                compose.onNodeWithTag("guide-week-visit-$date").performScrollTo().performClick().assertIsOff()
                if (!swap) {
                    compose.onNodeWithTag("guide-week-edit-$later").performScrollTo().performClick()
                    val editor = compose.onNodeWithTag("guide-week-edit-time")
                    if (timed) {
                        editor.performScrollTo().performTextReplacement("11:14")
                        click(target.getString(R.string.travel_guide_week_refit))
                        await(target.getString(R.string.travel_guide_week_edit_no_room))
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                    }
                    editor.performScrollTo().performTextReplacement("14:30")
                }
                if (stale) {
                    val before = repository.workspace(trip.id).calendar
                    assertTrue(repository.persist(trip.id, CalendarSnapshot(1L, before.events + newer), emptySet()))
                }
                click(target.getString(if (swap) R.string.travel_guide_week_swap_dates else R.string.travel_guide_week_refit))
                if (stale) {
                    await(target.getString(R.string.calendar_assistant_week_expired))
                    compose.onNodeWithText(target.getString(R.string.travel_guide_week_apply)).assertIsNotEnabled()
                    click(target.getString(R.string.calendar_assistant_discard))
                    val current = dao.events(trip.id)
                    assertEquals(original, current.filter { it.id != newer.id }.toSet())
                    assertEquals(newer.title, current.single { it.id == newer.id }.title)
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                } else {
                    if (swap) {
                        await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum", "12:00", "13:00"))
                        await(target.getString(R.string.nantes_auto_day_option, "Kiyomizu Temple", "13:00", "13:45"))
                        compose.onNodeWithTag("guide-week-visit-$later").assertIsOff()
                    } else {
                        await(target.getString(R.string.nantes_auto_day_option, "Kyoto National Museum", "14:30", "15:30"))
                        await(target.getString(R.string.nantes_auto_day_option, "Kiyomizu Temple", "12:00", "12:45"))
                        compose.onNodeWithTag("guide-week-visit-$date").assertIsOff()
                    }
                    assertEquals(original, dao.events(trip.id).toSet())
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    click(target.getString(R.string.travel_guide_week_apply))
                    compose.waitUntil(12_000) { dao.trip(trip.id)?.revision == 1L }
                }
                assertEquals(2, calls.get())
            } finally {
                scenario.close()
            }
        } finally {
            db.close()
        }
        try {
            val reopened = Room.databaseBuilder(target, TravelDatabase::class.java, file).build()
            try {
                val saved = reopened.travelDao().events(trip.id)
                assertEquals(original, saved.filter { it.locked }.toSet())
                val activity = saved.single { !it.locked }
                if (stale) {
                    assertEquals("Other writer appointment", activity.title)
                    assertEquals("15:00", activity.end)
                } else {
                    assertEquals("Kyoto National Museum", activity.title)
                    assertEquals(if (swap) "13:00" else "15:30", activity.end)
                    assertTrue(activity.notes.contains("unverified"))
                }
                assertEquals((if (swap && !stale) date else later).toString(), activity.date)
                assertEquals(if (swap && !stale) "12:00" else "14:30", activity.start)
                assertEquals(2, calls.get())
            } finally {
                reopened.close()
            }
        } finally {
            target.deleteDatabase(file)
            cacheDirectory.deleteRecursively()
        }
    }

    @Test fun reversingTheSameDayPlanKeepsChoiceAndSavesOnlyTheChosenVisit() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, reverseSelect = true)

    @Test fun askDayWindowCarriesExplicitTimeAndDurationThroughCancelAndApprovedGuidePlan() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true)

    @Test fun suggestTwoUsesOnlyAlreadyLoadedGuideListingsAndStillRequiresApproval() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true)

    @Test fun suggestedTravelBufferFitsAfterProtectedBookingAndDoesNotCreateAnEvent() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true, travelBuffer = true)

    @Test fun datedDayAskKeepsTheExplicitTimeFloorWithoutSearchingUntilRequested() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true, dated = true)

    @Test fun datedDayAskCannotApplyAfterTheCalendarChanges() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, stale = true, askWindow = true, dated = true)

    @Test fun sameDayProposalBreakFitsAfterTheFinalActivityAndProtectedBooking() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true, stagedBreak = true)

    @Test fun askStagesOneRequestedBreakAfterBothActivitiesWithoutImplicitSearchOrWrites() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true,
            stagedBreak = true, combined = true)

    @Test fun refitDelayedDayKeepsBothVisitsAndBreakAroundProtectedBookings() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true,
            stagedBreak = true, combined = true, delayed = true)

    @Test fun dayHandoffOpensOnlyTheSelectedGuideAndShowsUncheckedTravelAroundABooking() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true,
            travelBuffer = true, handoff = true)

    @Test fun comparePaceStagesOnlyChosenRestWithoutMovingBookingsOrFetchingAgain() =
        exerciseGuideActivity(findFreeSlot = true, pair = true, askWindow = true, suggest = true,
            travelBuffer = true, comparePace = true)

    private fun exerciseGuideActivity(
        findFreeSlot: Boolean, pair: Boolean = false, stale: Boolean = false, reverseSelect: Boolean = false,
        askWindow: Boolean = false, suggest: Boolean = false, travelBuffer: Boolean = false, dated: Boolean = false,
        stagedBreak: Boolean = false, combined: Boolean = false, delayed: Boolean = false, handoff: Boolean = false,
        comparePace: Boolean = false, diagnoseFreeSlot: Boolean = false,
    ) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Private trip title", destinations = "Tel Aviv, Israel",
            start = date, end = date.plusDays(1))
        val calls = AtomicInteger()
        val handoffLinks = java.util.concurrent.CopyOnWriteArrayList<String>()
        val linkRecorder = object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) { handoffLinks.add(uri) }
        }
        val guide = OnlineTravelGuide { uri ->
            val call = calls.getAndIncrement()
            check(call < if (pair && !stale) 4 else 2) { "Unexpected travel guide request" }
            when (call % 2) {
                0 -> {
                    assertEquals("q=Tel Aviv&limit=5", uri.query)
                    """{"pages":[{"title":"Tel Aviv/Jaffa","key":"Tel_Aviv/Jaffa"}]}"""
                }
                1 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Tel_Aviv/Jaffa",
                        uri.query)
                    """{"parse":{"title":"Tel Aviv/Jaffa","wikitext":"* {{see | name=Jaffa Clock Tower }}\n* {{see | name=Jaffa Port }}\n* {{see | name=Third place }}"}}"""
                }
                else -> error("Unexpected travel guide request")
            }
        }
        val clock = NantesPreviewRuntime({ java.time.Instant.parse(
            if (dated) "2026-12-14T08:00:00Z" else "2026-12-14T00:00:00Z",
        ) }) { _, _, _ ->
            error("No extra sources during guide review")
        }
        val dbName = "guide-pair-${java.util.UUID.randomUUID()}.db"
        val db = if (pair) Room.databaseBuilder(target, TravelDatabase::class.java, dbName).build()
            else Room.inMemoryDatabaseBuilder(target, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val booking = EventRow(trip.id, "protected-train", "Train reservation", date.toString(),
                "10:00", "11:00", Category.TRANSIT.name, "", "", true)
            val originalEvents = when {
                stagedBreak -> listOf(booking, booking.copy(id = "protected-lunch", title = "Lunch booking",
                    start = "12:45", end = "13:30"))
                travelBuffer -> listOf(booking, booking.copy(id = "protected-lunch", title = "Lunch booking",
                    start = "12:00", end = "12:30"))
                findFreeSlot -> listOf(booking)
                else -> emptyList()
            }
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(),
                trip.end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests,
                trip.pace, false), originalEvents, emptyList())
            if (comparePace) dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, date), "Asia/Jerusalem"))
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalOnlineTravelGuide provides guide,
                                LocalNantesPreviewRuntime provides clock, androidx.compose.ui.platform.LocalUriHandler provides linkRecorder) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun waitFor(stage: String, condition: () -> Boolean) {
                    try {
                        compose.waitUntil(10_000) { condition() }
                    } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                        if (diagnoseFreeSlot) {
                            android.util.Log.i("GuideActivityQA", "stage=$stage providerCalls=${calls.get()}")
                        }
                        throw failure
                    }
                }
                fun await(value: String, stage: String = "other-ui") {
                    waitFor(stage) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
                }
                waitFor("assistant-open") {
                    compose.onAllNodes(androidx.compose.ui.test.hasTestTag("calendar-assistant-open"))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("calendar-assistant-open").performClick()
                val input = compose.onNodeWithTag("calendar-assistant-input")
                if (dated) {
                    input.performTextReplacement("Plan 2026-12-29 after 14:00")
                    input.performImeAction()
                    await(target.getString(R.string.calendar_assistant_outside_trip))
                    assertEquals(0, calls.get())
                    assertEquals(originalEvents, dao.events(trip.id))
                    input.performTextReplacement("Plan my day tomorrow")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_day_target, date.format(
                        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL))))
                    assertEquals(0, calls.get())
                    input.performTextReplacement("Plan ${date.plusDays(1)} after 14:00")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_day_target, date.plusDays(1).format(
                        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL))))
                    await(target.getString(R.string.travel_guide_day_window_floor, "14:00"))
                    assertEquals(0, calls.get())
                    assertEquals(originalEvents, dao.events(trip.id))
                }
                if (combined) {
                    input.performTextReplacement("Plan my day tomorrow with a 30-minute break")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_day_break_ask_clarify))
                    input.performTextReplacement("תכנני את היום אחרי 10:15 למשך 45 דקות לפעילות עם הפסקה של 30 דקות אחרי הפעילויות")
                    input.performImeAction()
                    await(target.getString(R.string.travel_guide_day_break_ask_intent, 30L))
                    assertEquals(0, calls.get())
                    assertEquals(originalEvents, dao.events(trip.id))
                }
                input.performTextReplacement(when {
                    combined -> "Plan my day after 10:15 for 45 minutes per activity with a 30-minute break"
                    dated -> "Plan $date after 10:15 for 45 minutes per activity"
                    askWindow -> "Plan my day after 10:15 for 45 minutes per activity"
                    else -> "Find things to do"
                })
                input.performImeAction()
                val search = target.getString(R.string.travel_guide_find_activities)
                fun review(expectedReads: Int) {
                    await(search, "find-activities")
                    if (askWindow) {
                        await(target.getString(R.string.travel_guide_day_window_floor, "10:15"))
                        await(target.getString(R.string.travel_guide_day_window_duration, 45L))
                    }
                    assertEquals(expectedReads - 2, calls.get())
                    val suggestLabel = target.getString(R.string.travel_guide_day_suggest)
                    if (suggest) compose.onNodeWithText(suggestLabel).assertDoesNotExist()
                    compose.onNodeWithText(search).performScrollTo().performClick()
                    await("Tel Aviv/Jaffa", "destination-results")
                    assertEquals(expectedReads - 1, calls.get())
                    if (suggest) compose.onNodeWithText(suggestLabel).assertDoesNotExist()
                    compose.onNodeWithText("Tel Aviv/Jaffa").performScrollTo().performClick()
                    await("Jaffa Clock Tower", "activity-listed")
                    await(target.getString(R.string.travel_guide_verify), "verify-label")
                    assertEquals(expectedReads, calls.get())
                    if (suggest) {
                        await("Third place")
                        await(suggestLabel)
                        if (travelBuffer) {
                            val buffer = compose.onNodeWithTag("guide-activity-travel-buffer")
                            buffer.performScrollTo().performTextReplacement("181")
                            compose.onNodeWithText(suggestLabel).assertIsNotEnabled()
                            buffer.performTextReplacement("20")
                        }
                        compose.onNodeWithText(suggestLabel).performScrollTo().performClick()
                        await(target.getString(R.string.travel_guide_plan_unverified))
                        if (travelBuffer) await(target.getString(R.string.travel_guide_travel_buffer_review, 20L))
                        await("11:00–11:45 · Jaffa Clock Tower")
                        await(if (travelBuffer) "12:50–13:35 · Jaffa Port" else "11:45–12:30 · Jaffa Port")
                        if (stagedBreak && !combined) {
                            compose.onNodeWithText(target.getString(R.string.travel_guide_day_add_break, "Jaffa Port"))
                                .performScrollTo().performClick()
                            val evaluate = compose.onNodeWithText(target.getString(R.string.travel_guide_day_review_break))
                            val length = compose.onNodeWithTag("guide-day-break-minutes")
                            length.performScrollTo().performTextReplacement("181")
                            evaluate.assertIsNotEnabled()
                            length.performTextReplacement("30")
                            evaluate.performScrollTo().performClick()
                        }
                        if (stagedBreak) await(target.getString(R.string.travel_guide_day_break_slot, "13:30", "14:00"))
                        if (handoff) {
                            val show = target.getString(R.string.travel_guide_day_show_checks)
                            val leg = target.getString(R.string.travel_guide_day_handoff_leg, "Jaffa Clock Tower", "Jaffa Port")
                            val guideSource = target.getString(R.string.travel_guide_open, "Tel Aviv/Jaffa")
                            compose.onNodeWithText(leg).assertDoesNotExist()
                            compose.onNodeWithText(show).performScrollTo().performClick()
                            await(target.getString(R.string.travel_guide_day_handoff_place, "Jaffa Port"))
                            await(leg)
                            await(target.getString(R.string.travel_guide_day_handoff_gap, 65L))
                            await(target.getString(R.string.travel_guide_day_handoff_booking, "12:00", "12:30", "Lunch booking"))
                            compose.onNodeWithText(target.getString(R.string.travel_guide_day_handoff_place, "Third place"))
                                .assertDoesNotExist()
                            val finalVisit = compose.onNodeWithTag("guide-day-choice-Jaffa Port")
                            finalVisit.performScrollTo().performClick().assertIsOff()
                            compose.onNodeWithText(leg).assertDoesNotExist()
                            finalVisit.performScrollTo().performClick()
                            await(leg)
                            assertEquals(if (expectedReads == 2) 0 else 1, handoffLinks.size)
                            compose.onNodeWithText(guideSource).performScrollTo().performClick()
                            compose.waitUntil(5_000) { handoffLinks.size == if (expectedReads == 2) 1 else 2 }
                            assertEquals("https://en.wikivoyage.org/wiki/Tel_Aviv/Jaffa", handoffLinks.last())
                            assertEquals(if (expectedReads == 2) 1 else 2, handoffLinks.size)
                        }
                        compose.onNodeWithTag("guide-day-choice-Third place").assertDoesNotExist()
                        assertEquals(originalEvents, dao.events(trip.id))
                        assertEquals(0L, dao.trip(trip.id)?.revision)
                        assertEquals(expectedReads, calls.get())
                        return
                    }
                    compose.onNodeWithText("Jaffa Clock Tower").performScrollTo().performClick()
                    if (pair) {
                        val mode = target.getString(R.string.travel_guide_plan_two)
                        await(mode)
                        compose.onNodeWithText(mode).performScrollTo().performClick()
                    }
                    val review = target.getString(if (pair) R.string.travel_guide_plan_review_two
                        else R.string.travel_guide_plan_review)
                    await(review, "review-control")
                    compose.onNodeWithText(review).assertIsNotEnabled()
                    if (findFreeSlot) {
                        if (!pair) compose.onNodeWithText(target.getString(R.string.travel_guide_plan_find_slot))
                            .performScrollTo().performClick()
                        if (askWindow) {
                            compose.onNodeWithTag("guide-activity-start").assertTextContains("10:15")
                            compose.onNodeWithTag("guide-activity-duration").assertTextContains("45")
                            compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:14")
                        } else {
                            compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:15")
                            compose.onNodeWithTag("guide-activity-duration").performScrollTo().performTextReplacement("45")
                        }
                    } else {
                        compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:15")
                        compose.onNodeWithTag("guide-activity-end").performScrollTo().performTextReplacement("11:00")
                    }
                    if (pair) {
                        compose.onNodeWithTag("guide-activity-second-Jaffa Port").performScrollTo().performClick()
                        if (askWindow) {
                            compose.onNodeWithTag("guide-activity-second-duration").assertTextContains("45")
                            compose.onNodeWithText(review).assertIsNotEnabled()
                            compose.onNodeWithTag("guide-activity-start").performScrollTo().performTextReplacement("10:15")
                        } else {
                            compose.onNodeWithTag("guide-activity-second-duration").performScrollTo().performTextReplacement("30")
                        }
                    }
                    compose.onNodeWithText(review).performClick()
                    await(target.getString(R.string.travel_guide_plan_unverified), "unverified-review")
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(expectedReads, calls.get())
                }
                review(2)
                if (pair && !stale) {
                    await("11:00–11:45 · Jaffa Clock Tower")
                    await(when {
                        travelBuffer -> "12:50–13:35 · Jaffa Port"
                        askWindow -> "11:45–12:30 · Jaffa Port"
                        else -> "11:45–12:15 · Jaffa Port"
                    })
                    compose.onNodeWithText(target.getString(R.string.calendar_assistant_discard)).performScrollTo().performClick()
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    review(4)
                }
                if (delayed) {
                    compose.onNodeWithText(target.getString(R.string.travel_guide_day_delay_action)).performScrollTo().performClick()
                    val editor = compose.onNodeWithTag("guide-day-refit-time")
                    val refit = compose.onNodeWithText(target.getString(R.string.travel_guide_day_delay_refit))
                    editor.performScrollTo().performTextReplacement("10:30")
                    refit.assertIsNotEnabled()
                    editor.performTextReplacement("23:45")
                    refit.performScrollTo().performClick()
                    await(target.getString(R.string.travel_guide_day_delay_no_room))
                    await("11:00–11:45 · Jaffa Clock Tower")
                    await(target.getString(R.string.travel_guide_day_break_slot, "13:30", "14:00"))
                    assertEquals(originalEvents, dao.events(trip.id))
                    editor.performScrollTo().performTextReplacement("12:10")
                    refit.performScrollTo().performClick()
                    await("13:30–14:15 · Jaffa Clock Tower")
                    await("14:15–15:00 · Jaffa Port")
                    await(target.getString(R.string.travel_guide_day_delay_previous, "11:00", "11:45"))
                    await(target.getString(R.string.travel_guide_day_break_slot, "15:00", "15:30"))
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(4, calls.get())
                }
                if (comparePace) {
                    compose.onNodeWithText("Compare pace").performScrollTo().performClick()
                    await("Relaxed: minimum rest in minutes")
                    await("Balanced: minimum rest in minutes")
                    await("Intensive: minimum rest in minutes")
                    compose.onNodeWithText("Balanced: minimum rest in minutes").performScrollTo().performTextReplacement("30")
                    compose.onNodeWithText("Compare", substring = false).performClick()
                    await("11:00–11:45 · 13:35–14:20. Elapsed gap: 110 min; not all of it is free time.")
                    await("11:00–11:45 · 13:20–14:05. Elapsed gap: 95 min; not all of it is free time.")
                    await("11:00–11:45 · 13:00–13:45. Elapsed gap: 75 min; not all of it is free time.")
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    compose.onNodeWithText("Review balanced").performScrollTo().performClick()
                    await("11:00–11:45 · Jaffa Clock Tower")
                    await("13:20–14:05 · Jaffa Port")
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(4, calls.get())
                }
                if (reverseSelect) {
                    compose.onNodeWithTag("guide-day-choice-Jaffa Clock Tower").performScrollTo().performClick().assertIsOff()
                    val reverse = target.getString(R.string.travel_guide_day_reverse)
                    compose.onNodeWithText(reverse).performScrollTo().performClick()
                    await("11:00–11:30 · Jaffa Port")
                    await("11:30–12:15 · Jaffa Clock Tower")
                    compose.onNodeWithTag("guide-day-choice-Jaffa Clock Tower").assertIsOff()
                    assertEquals(originalEvents, dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    assertEquals(4, calls.get())
                }
                val newer = if (!stale) null else Event(
                    title = "Newer appointment", date = date, start = LocalTime.of(11, 45),
                    end = LocalTime.of(12, 15), category = Category.OTHER)
                if (newer != null) {
                    val before = repository.workspace(trip.id).calendar
                    assertTrue(repository.persist(trip.id,
                        CalendarSnapshot(before.revision + 1, before.events + newer), emptySet()))
                }
                val apply = target.getString(R.string.calendar_assistant_apply)
                compose.onNodeWithText(apply).performScrollTo().performClick()
                waitFor("apply-revision") { dao.trip(trip.id)?.revision == 1L }
                val persisted = dao.events(trip.id)
                if (newer != null) {
                    await("Newer appointment")
                    assertEquals(originalEvents, dao.events(trip.id).filter { it.id != newer.id })
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    return
                }
                if (reverseSelect) {
                    val port = persisted.single { it.title == "Jaffa Port" }
                    assertEquals(originalEvents, persisted.filter { it.id != port.id })
                    assertEquals(date.toString(), port.date)
                    assertEquals("11:00", port.start)
                    assertEquals("11:30", port.end)
                    assertTrue(port.notes.contains("unverified"))
                } else {
                    val draft = persisted.single { it.title == "Jaffa Clock Tower" }
                    val breakTitle = target.getString(R.string.calendar_assistant_break)
                    assertEquals(originalEvents,
                        persisted.filter { it.id != draft.id && (!pair || it.title != "Jaffa Port") &&
                            (!stagedBreak || it.title != breakTitle) })
                    if (stagedBreak) {
                        val pause = persisted.single { it.title == breakTitle }
                        assertEquals(if (delayed) "15:00" else "13:30", pause.start)
                        assertEquals(if (delayed) "15:30" else "14:00", pause.end)
                        assertEquals(date.toString(), pause.date)
                    }
                    assertEquals(date.toString(), draft.date)
                    assertEquals(if (delayed) "13:30" else if (findFreeSlot) "11:00" else "10:15", draft.start)
                    assertEquals(if (delayed) "14:15" else if (findFreeSlot) "11:45" else "11:00", draft.end)
                    assertTrue(draft.notes.contains("https://en.wikivoyage.org/wiki/Tel_Aviv/Jaffa"))
                    if (pair) {
                        val second = persisted.single { it.title == "Jaffa Port" }
                        assertEquals(if (comparePace) "13:20" else if (delayed) "14:15" else if (travelBuffer) "12:50" else "11:45", second.start)
                        assertEquals(if (comparePace) "14:05" else if (delayed) "15:00" else if (travelBuffer) "13:35" else if (askWindow) "12:30" else "12:15", second.end)
                        assertTrue(second.notes.contains("unverified"))
                    }
                }
                assertEquals(if (pair) 4 else 2, calls.get())
            } finally {
                scenario.close()
            }
            if (pair && !stale) {
                db.close()
                val reopened = Room.databaseBuilder(target, TravelDatabase::class.java, dbName).build()
                try {
                    val saved = reopened.travelDao().events(trip.id)
                    assertEquals(originalEvents, saved.filter { row -> originalEvents.any { it.id == row.id } })
                    val expected = when {
                        reverseSelect -> setOf("Jaffa Port")
                        stagedBreak -> setOf("Jaffa Clock Tower", "Jaffa Port", target.getString(R.string.calendar_assistant_break))
                        else -> setOf("Jaffa Clock Tower", "Jaffa Port")
                    }
                    assertEquals(expected,
                        saved.filterNot { row -> originalEvents.any { it.id == row.id } }.map { it.title }.toSet())
                    assertEquals(1L, reopened.travelDao().trip(trip.id)?.revision)
                    assertEquals(4, calls.get())
                } finally {
                    reopened.close()
                }
            }
        } finally {
            db.close()
            if (pair) target.deleteDatabase(dbName)
        }
    }
}
