package com.vuelty.travel

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class TripIcsExportUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun cancelledLocalPickerDoesNotWriteAndExportContainsOnlyVerifiedEventTitleAndTimes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val tripId = UUID.randomUUID().toString()
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(tripId, "Private trip title marker", "Paris", day, day)
        val stores = TripTicketStores(context.noBackupFilesDir)
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-export-fixture-$tripId.ics")
            put(MediaStore.Downloads.MIME_TYPE, "text/calendar")
        }))
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            fun exportedText() = checkNotNull(resolver.openInputStream(picked)).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            checkNotNull(resolver.openOutputStream(picked)).use { it.write("unchanged fixture".toByteArray()) }
            stores.notesForTrip(tripId).save(OfflineTripNotes(insurance = "private insurance marker"))
            val ticket = stores.forTrip(tripId).importSelected("%PDF-1.7\nprivate ticket marker".byteInputStream())
            val dao = db.travelDao()
            val rows = listOf(
                EventRow(tripId, "planned", "Visita, ערב", day.toString(), "17:00", "18:30", Category.SIGHTSEEING.name,
                    "private location marker", "private event note marker", true),
                EventRow(tripId, "unfinished", "unknown timing marker", day.toString(), "19:00", null, Category.OTHER.name,
                    "", "", false),
            )
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), rows, emptyList())
            val repo = TripRepository(dao, stores)
            assertTrue(repo.setConfirmedDayZone(tripId, day, 0, "Europe/Paris"))
            var launches = 0
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val request = contract.createIntent(context, input)
                        check(request.action == Intent.ACTION_CREATE_DOCUMENT)
                        check(request.type == "text/calendar")
                        check(request.hasCategory(Intent.CATEGORY_OPENABLE))
                        check(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                        launches++
                        dispatchResult(requestCode, if (launches == 1) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                            Intent().setData(picked))
                    }
                }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                TripCalendar(activity, repo, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun awaitText(text: String) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                }
                fun openExport() {
                    compose.onNodeWithText("Export calendar (.ics)").performClick()
                    awaitText("Choose save location")
                    awaitText("Events to export: 1. Events skipped because their timing is incomplete or unverified: 1. Only event titles and times are included. No wallet files or notes are exported.")
                    compose.onNodeWithText("Choose save location").performClick()
                }
                awaitText("Import")
                compose.onNodeWithTag("trip-tab-3").performClick()
                openExport()
                compose.waitForIdle()
                assertEquals("unchanged fixture", exportedText())
                openExport()
                awaitText("Calendar file saved.")
                val output = exportedText()
                assertTrue(output.startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"))
                assertTrue(output.endsWith("END:VCALENDAR\r\n"))
                assertTrue(output.contains("DTSTART:20261215T160000Z\r\nDTEND:20261215T173000Z"))
                assertTrue(output.contains("SUMMARY:Visita\\, ערב\r\n"))
                assertEquals(1, output.lineSequence().count { it == "BEGIN:VEVENT" })
                listOf("private", "Private", "unknown timing marker", "LOCATION:", "DESCRIPTION:", "ATTACH:").forEach {
                    assertFalse(output.contains(it))
                }
            }
            assertEquals(1L, dao.trip(tripId)?.revision)
            assertEquals(rows.toSet(), dao.events(tripId).toSet())
            assertEquals(listOf(ticket), stores.forTrip(tripId).list())
            assertEquals("private insurance marker", stores.notesForTrip(tripId).read().insurance)
        } finally {
            resolver.delete(picked, null, null)
            stores.removeTrip(tripId)
            db.close()
        }
    }
}
