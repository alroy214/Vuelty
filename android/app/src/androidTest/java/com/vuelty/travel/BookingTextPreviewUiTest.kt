package com.vuelty.travel

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookingTextPreviewUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun importTabShowsEditableUnverifiedDuplicateAndDiscardsWithoutWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("booking-preview", "Disposable itinerary", "Paris, France", day, day)
        val protected = EventRow(trip.id, "protected", "Tren Mérida", day.toString(),
            "10:00", "11:00", Category.TRANSIT.name, "Fixture station", "Keep", true,
            "1|${day}T10:00|Europe/Paris|+01:00|${day}T11:00|Europe/Paris|+01:00")
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(protected), emptyList())
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            TripCalendar(activity, repository, trip, onTrips = {})
                        }
                    }
                }
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText("Import").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Import").performClick()
                val input = compose.onNodeWithTag("booking-text-input")
                input.performScrollTo().performTextReplacement("Reserved train tomorrow at 10:00")
                label(R.string.booking_text_preview).performScrollTo().performClick()
                label(R.string.booking_text_bad_format).performScrollTo().assertIsDisplayed()
                input.performScrollTo().performTextReplacement(
                    "Title: Tren\u00A0Me\u0301rida\nDate: $day\nStart: 10:00\nEnd: 11:00\nZone: Europe/Paris")
                label(R.string.booking_text_preview).performScrollTo().performClick()
                label(R.string.booking_text_source).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_duplicate).performScrollTo().assertIsDisplayed()
                val zone = compose.onNodeWithTag("booking-draft-zone")
                zone.performScrollTo().performTextReplacement("CET")
                label(R.string.booking_text_bad_zone).performScrollTo().assertIsDisplayed()
                zone.performScrollTo().performTextReplacement("Europe/Paris")
                compose.onNodeWithTag("booking-draft-title").performScrollTo().performTextReplacement("Different train")
                label(R.string.booking_text_duplicate).assertDoesNotExist()
                label(R.string.booking_text_schedule_overlap).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_review_add).assertDoesNotExist()
                compose.onNodeWithTag("booking-draft-end").performScrollTo().performTextReplacement("12:00")
                compose.onNodeWithTag("booking-draft-start").performScrollTo().performTextReplacement("11:00")
                label(R.string.booking_text_schedule_overlap).assertDoesNotExist()
                label(R.string.booking_text_review_add).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_discard).performScrollTo().performClick()
                label(R.string.booking_text_source).assertDoesNotExist()
                assertEquals(listOf(protected), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
            } finally {
                scenario.close()
            }
        } finally {
            database.close()
        }
    }

    @Test fun confirmedPlanReopensOfflineWithExactZoneWithoutChangingTheProtectedRow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("confirmed-paste", "Disposable itinerary", "Paris, France", day, day)
        val protected = EventRow(trip.id, "protected", "Reserved train", day.toString(),
            "10:00", "11:00", Category.TRANSIT.name, "Fixture station", "Keep", true,
            "1|${day}T10:00|Europe/Paris|+01:00|${day}T11:00|Europe/Paris|+01:00")
        val filename = "confirmed-paste-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, filename).build()
        try {
            val database = open()
            try {
                val dao = database.travelDao()
                dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                    trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                    listOf(protected), emptyList())
                val repository = TripRepository(dao)
                val scenario = ActivityScenario.launch(ComponentActivity::class.java)
                try {
                    scenario.onActivity { activity ->
                        activity.setContent {
                            MaterialTheme(colorScheme = darkColorScheme()) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                    fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                    fun awaitText(id: Int) = compose.waitUntil(timeoutMillis = 12_000) {
                        compose.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.waitUntil(timeoutMillis = 12_000) {
                        compose.onAllNodesWithText("Import").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithText("Import").performClick()
                    compose.onNodeWithTag("booking-text-input").performScrollTo().performTextReplacement(
                        "Title: User-entered appointment\nDate: $day\nStart: 13:15\nEnd: 14:00\nZone: Europe/Paris")
                    label(R.string.booking_text_preview).performScrollTo().performClick()
                    label(R.string.booking_text_review_add).performScrollTo().performClick()
                    val details = context.getString(R.string.booking_text_confirm_details,
                        trip.title, "User-entered appointment", day.toString(), "13:15", "14:00", "Europe/Paris")
                    compose.onNodeWithText(details).assertIsDisplayed()
                    assertEquals(listOf(protected), dao.events(trip.id))
                    label(R.string.booking_text_confirm_cancel).performClick()
                    assertEquals(listOf(protected), dao.events(trip.id))
                    assertEquals(0L, dao.trip(trip.id)?.revision)
                    label(R.string.booking_text_review_add).performScrollTo().performClick()
                    compose.onNodeWithText(details).assertIsDisplayed()
                    label(R.string.booking_text_confirm_add).performClick()
                    awaitText(R.string.itinerary_preview_open)
                    assertEquals(1L, dao.trip(trip.id)?.revision)
                    assertEquals(protected, dao.event(trip.id, protected.id))
                } finally {
                    scenario.close()
                }
            } finally {
                database.close()
            }
            val reopened = open()
            try {
                val dao = reopened.travelDao()
                val saved = dao.events(trip.id).single { it.id != protected.id }
                assertEquals("User-entered appointment", saved.title)
                assertEquals(day.toString(), saved.date)
                assertEquals("13:15", saved.start)
                assertEquals("14:00", saved.end)
                assertEquals(PASTED_BOOKING_NOTES, saved.notes)
                assertFalse(saved.locked)
                assertTrue(saved.travelTiming?.contains("Europe/Paris") == true)
                assertEquals(protected, dao.event(trip.id, protected.id))
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(filename)
        }
    }

    @Test fun explicitlyConfirmedIcsPlanKeepsFileProvenanceAfterOfflineReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("ics-preview", "Disposable .ics itinerary", "Paris, France", day, day)
        val row = EventRow(trip.id, "protected", "Calendar event", day.toString(),
            "10:00", "11:00", Category.TRANSIT.name, "Keep", "", true,
            "1|${day}T10:00|UTC|Z|${day}T11:00|UTC|Z")
        val resolver = context.contentResolver
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-ics-test-${UUID.randomUUID()}.ics")
            put(MediaStore.Downloads.MIME_TYPE, "text/calendar")
        }))
        val filename = "confirm-ics-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, filename).build()
        val database = open()
        try {
            val content = listOf(
                "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Disposable Vuelty test//EN",
                "BEGIN:VEVENT", "UID:unused-private-test-uid", "DTSTAMP:20261201T120000Z",
                "DTSTART:20261211T100000Z", "DTEND:20261211T110000Z", "SUMMARY:Calendar event",
                "CONTACT:unused-private-contact", "DESCRIPTION:unused-private-details",
                "END:VEVENT", "END:VCALENDAR",
            ).joinToString("\r\n", postfix = "\r\n")
            checkNotNull(resolver.openOutputStream(picked)).use { it.write(content.toByteArray()) }
            val dao = database.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(row), emptyList())
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val request = contract.createIntent(context, input)
                        check(request.action == Intent.ACTION_GET_CONTENT)
                        check(request.hasCategory(Intent.CATEGORY_OPENABLE))
                        check(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked))
                    }
                }
            }
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                val repository = TripRepository(dao)
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText("Import").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Import").performClick()
                label(R.string.booking_ics_pick).performScrollTo().performClick()
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.booking_ics_source))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                label(R.string.booking_ics_source).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_duplicate).performScrollTo().assertIsDisplayed()
                label(R.string.booking_text_review_add).assertDoesNotExist()
                compose.onNodeWithTag("booking-draft-title").performScrollTo().performTextReplacement("Edited preview")
                compose.onNodeWithTag("booking-draft-start").performScrollTo().performTextReplacement("13:15")
                compose.onNodeWithTag("booking-draft-end").performScrollTo().performTextReplacement("14:00")
                label(R.string.booking_ics_review_copy).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("unused-private-contact").assertDoesNotExist()
                compose.onNodeWithText("unused-private-details").assertDoesNotExist()
                label(R.string.booking_text_review_add).performScrollTo().performClick()
                val exact = context.getString(R.string.booking_text_confirm_details, trip.title,
                    "Edited preview", day.toString(), "13:15", "14:00", "UTC")
                compose.onNodeWithText(exact).assertIsDisplayed()
                label(R.string.booking_text_confirm_cancel).performClick()
                assertEquals(listOf(row), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
                label(R.string.booking_text_review_add).performScrollTo().performClick()
                compose.onNodeWithText(exact).assertIsDisplayed()
                label(R.string.booking_text_confirm_add).performClick()
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.itinerary_preview_open))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(1L, dao.trip(trip.id)?.revision)
                assertEquals(row, dao.event(trip.id, row.id))
                assertTrue(resolver.persistedUriPermissions.none { it.uri == picked })

                // A new pick with recurrence fails before any approval action.
                checkNotNull(resolver.openOutputStream(picked, "wt")).use {
                    it.write(content.replace("SUMMARY:Calendar event", "RRULE:FREQ=DAILY\r\nSUMMARY:Calendar event").toByteArray())
                }
                compose.onNodeWithText("Import").performClick()
                label(R.string.booking_ics_pick).performScrollTo().performClick()
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.booking_ics_recurring))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                label(R.string.booking_text_review_add).assertDoesNotExist()
                assertEquals(1L, dao.trip(trip.id)?.revision)
                // Replace the disposable fixture and retry at the same entry without restarting Import.
                checkNotNull(resolver.openOutputStream(picked, "wt")).use { it.write(content.toByteArray()) }
                label(R.string.booking_ics_retry).performScrollTo().performClick()
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.booking_ics_source))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                label(R.string.booking_ics_source).performScrollTo().assertIsDisplayed()
                label(R.string.booking_ics_recurring).assertDoesNotExist()
                label(R.string.booking_text_discard).performScrollTo().performClick()
                assertEquals(1L, dao.trip(trip.id)?.revision)
            } finally {
                scenario.close()
            }
            database.close()
            val reopened = open()
            try {
                val dao = reopened.travelDao()
                val saved = dao.events(trip.id).single { it.id != row.id }
                assertEquals("Edited preview", saved.title)
                assertEquals(day.toString(), saved.date)
                assertEquals("13:15", saved.start)
                assertEquals("14:00", saved.end)
                assertEquals(ICS_BOOKING_NOTES, saved.notes)
                assertFalse(saved.locked)
                assertTrue(saved.travelTiming?.contains("UTC") == true)
                assertEquals(row, dao.event(trip.id, row.id))
            } finally {
                reopened.close()
            }
        } finally {
            if (database.isOpen) database.close()
            context.deleteDatabase(filename)
            resolver.delete(picked, null, null)
        }
    }

    @Test fun latePickedFileIsDiscardedWhenTheCalendarRevisionChangesAndCanBeRepicked() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("late-local-file", "Disposable trip", "Paris, France", day, day)
        val row = EventRow(trip.id, "protected", "Keep", day.toString(),
            "08:00", "09:00", Category.TRANSIT.name, "", "Unchanged", true)
        val resolver = context.contentResolver
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-late-file-${UUID.randomUUID()}.ics")
            put(MediaStore.Downloads.MIME_TYPE, "text/calendar")
        }))
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val contents = listOf(
                "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Vuelty disposable late file//EN", "BEGIN:VEVENT",
                "UID:fixture-only", "DTSTAMP:20261201T120000Z", "DTSTART:20261211T101500Z",
                "DTEND:20261211T110000Z", "SUMMARY:Late arrival", "END:VEVENT", "END:VCALENDAR",
            ).joinToString("\r\n", postfix = "\r\n")
            checkNotNull(resolver.openOutputStream(picked)).use { it.write(contents.toByteArray()) }
            val dao = database.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(row), emptyList())
            val repository = TripRepository(dao)
            val visible = mutableStateOf(repository.workspace(trip.id))
            var pendingCode: Int? = null
            val registry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    check(pendingCode == null)
                    pendingCode = requestCode
                }
            }
            val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                BookingTextPreview(visible.value, false) { error("Test never confirms") }
                            }
                        }
                    }
                }
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                fun returnValidDocument() = compose.runOnIdle {
                    val request = checkNotNull(pendingCode)
                    pendingCode = null
                    registry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(picked))
                }
                label(R.string.booking_ics_pick).performClick()
                label(R.string.booking_ics_pick).assertIsNotEnabled()
                // Model an external update while Android still has the document picker open.
                assertEquals(1, dao.advance(trip.id, 0, 1))
                val fresh = repository.workspace(trip.id)
                compose.runOnIdle { visible.value = fresh }
                compose.waitForIdle()
                returnValidDocument()
                label(R.string.booking_ics_stale).performScrollTo().assertIsDisplayed()
                label(R.string.booking_ics_source).assertDoesNotExist()
                label(R.string.booking_text_review_add).assertDoesNotExist()
                assertEquals(listOf(row), dao.events(trip.id))

                label(R.string.booking_ics_retry).performScrollTo().performClick()
                returnValidDocument()
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.booking_ics_source))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                label(R.string.booking_ics_source).performScrollTo().assertIsDisplayed()
                label(R.string.booking_ics_stale).assertDoesNotExist()
                assertEquals(1L, dao.trip(trip.id)?.revision)
                assertEquals(listOf(row), dao.events(trip.id))
                assertTrue(resolver.persistedUriPermissions.none { it.uri == picked })
            } finally {
                scenario.close()
            }
        } finally {
            database.close()
            resolver.delete(picked, null, null)
        }
    }
}
