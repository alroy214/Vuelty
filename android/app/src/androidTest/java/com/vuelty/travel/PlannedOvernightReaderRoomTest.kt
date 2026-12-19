package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannedOvernightReaderRoomTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun explicitMarkerIsReadAtExactRevisionAndNeverInferredForLegacyOrProtectedRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val date = LocalDate.parse("2026-12-15")
            val next = date.plusDays(1)
            val trip = Trip(title = "Synthetic trip", destinations = "Madrid", start = date, end = next)
            val row = EventRow(trip.id, "ordinary", "Fictional plan", date.toString(), "23:00",
                "01:00", Category.OTHER.name, "", "", false)
            val protected = row.copy(id = "protected", locked = true)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), next.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(row, protected), emptyList())
            fun mark(id: String, value: String) = dao.putMeta(MetaRow(plannedOvernightKey(trip.id, id), value))
            assertEquals(PlannedOvernightRead.Legacy, dao.readPlannedOvernight(trip.id, row.id, 0))
            assertNull(dao.readPlannedOvernight(trip.id, row.id, 1))
            assertNotNull(dao.readIcsExportRows(trip.id))
            val repository = TripRepository(dao)
            fun export() = checkNotNull(repository.tripIcsExport(trip.id, Instant.parse("2026-12-15T12:00:00Z")))
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, date), "Europe/Madrid"))
            mark(row.id, "2|2026-12-16")
            assertEquals(0, export().included)
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, row.id, 0))
            mark(row.id, "1|2026-12-16")
            assertEquals(0, export().included) // The end date has no confirmed zone yet.
            val ordinary = checkNotNull(dao.readWorkspace(trip.id).calendar.events.find { it.id == row.id })
            val partial = checkNotNull(repository.overnightReview(trip.id, ordinary, 0))
            assertEquals(setOf(date), partial.zones.keys)
            assertNull(partial.interval)
            assertNull(repository.overnightReview(trip.id, ordinary, 1))
            assertNull(repository.overnightReview(trip.id, ordinary.copy(title = "Changed"), 0))
            mark(protected.id, "1|2026-12-16")
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, next), "Europe/Lisbon"))
            val review = checkNotNull(repository.overnightReview(trip.id, ordinary, 0))
            val fields = OvernightTimingFields("23:00", next.toString(), "01:15")
            val checked = checkNotNull(repository.overnightTimingDraft(trip.id, ordinary, 0, review, fields))
            assertEquals(Instant.parse("2026-12-16T01:15:00Z"), checked.timing.end.instant)
            assertEquals(OvernightDraftConflict.Unresolved, checked.conflict)
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 0, partial, fields))
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 0, review, fields.copy(endDate = date.toString())))
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 1, review, fields))
            assertNull(repository.tripBackup(trip.id))
            val draft = export()
            assertEquals(1, draft.included)
            assertEquals(1, draft.skipped)
            assertTrue(draft.bytes.toString(Charsets.UTF_8).contains(
                "DTSTART:20261215T220000Z\r\nDTEND:20261216T010000Z"
            ))
            assertEquals(PlannedOvernightRead.Explicit(date.atTime(LocalTime.of(23, 0)), next.atTime(LocalTime.of(1, 0))),
                dao.readPlannedOvernight(trip.id, row.id, 0))
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, protected.id, 0))
            val workspace = dao.readWorkspace(trip.id)
            val occupancy = checkNotNull(workspace.plannedOvernight)
            assertEquals(0L, occupancy.revision)
            assertEquals(setOf(row.id, protected.id), workspace.calendar.events.map { it.id }.toSet())
            assertEquals(2, workspace.calendar.events.size)
            assertEquals(PlannedOvernightRead.Explicit(next.atStartOfDay(), next.atTime(1, 0)),
                occupancy.continuationOn(row.id, next, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, date, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, next, expectedRevision = 1))
            assertNull(occupancy.continuationOn(protected.id, next, expectedRevision = 0))
            assertEquals(PlannedOvernightRead.Unsupported, occupancy.markedEvents[protected.id])
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) }
                    }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("4 days").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("4 days").performClick()
                val tag = "overnight-continuation-${row.id}"
                compose.onNodeWithTag(tag).assertDoesNotExist()
                compose.onNodeWithContentDescription("Next dates").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag(tag).assertIsDisplayed()
                compose.onNodeWithText("Continues from previous day: Fictional plan · 00:00–01:00")
                    .assertIsDisplayed()
                compose.onNodeWithTag("overnight-continuation-${protected.id}").assertDoesNotExist()
                compose.onNodeWithTag(tag).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-end").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("planned-overnight-start").assertTextContains("Europe/Madrid (UTC+01:00)", substring = true)
                compose.onNodeWithTag("planned-overnight-end").assertTextContains("Europe/Lisbon (UTC+00:00)", substring = true)
                compose.onNodeWithTag("calendar-event-edit").assertDoesNotExist()
                compose.onNodeWithText("Delete").assertDoesNotExist()
                compose.onNodeWithTag("planned-overnight-edit-draft").performClick()
                compose.onNodeWithTag("overnight-draft-end").performScrollTo().performTextReplacement("01:15")
                compose.onNodeWithTag("overnight-draft-check").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("overnight-draft-result").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("overnight-draft-warning").assertIsDisplayed()
                compose.onNodeWithText("Save event").assertDoesNotExist()
                compose.onNodeWithTag("overnight-draft-close").performClick()
                compose.onNodeWithTag("planned-overnight-close").performClick()

                compose.onNodeWithTag("calendar-week-toggle").performClick()
                val weekTag = "week-overnight-$next-${row.id}"
                compose.onNodeWithTag("calendar-week-agenda").performScrollToNode(hasTestTag(weekTag))
                compose.onNodeWithTag(weekTag).assertIsDisplayed()
                compose.onNodeWithText("Continues from previous day: Fictional plan · 00:00–01:00")
                    .assertIsDisplayed()
                compose.onNodeWithTag("week-overnight-$next-${protected.id}").assertDoesNotExist()
                compose.onNodeWithTag(weekTag).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-end").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("planned-overnight-end").assertTextContains("Europe/Lisbon", substring = true)
                compose.onNodeWithTag("planned-overnight-close").performClick()
            }
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals(protected, dao.event(trip.id, protected.id))
            assertEquals(0L, dao.trip(trip.id)?.revision)
        } finally {
            db.close()
        }
    }
}
