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
class TripBackupUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun mountedLocalBackupCanBePreviewedWithoutRestoringOrIncludingPrivateData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val id = UUID.randomUUID().toString()
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(id, "Synthetic trip", "Paris", day, day)
        val stores = TripTicketStores(context.noBackupFilesDir)
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-backup-fixture-$id.vueltybackup")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = database.travelDao()
            val row = EventRow(id, "provider-event-ID", "Plan de prueba", day.toString(), "17:00", "18:00",
                Category.SIGHTSEEING.name, "private-location-sentinel", "private-event-note-sentinel", true)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(row), emptyList())
            stores.notesForTrip(id).save(OfflineTripNotes(insurance = "private-wallet-note-sentinel"))
            val ticket = stores.forTrip(id).importSelected("%PDF-1.7\nprivate-attachment-sentinel".byteInputStream())
            val repository = TripRepository(dao, stores)
            val actions = mutableListOf<String>()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val request = contract.createIntent(context, input)
                        check(request.type == "application/octet-stream")
                        check(request.hasCategory(Intent.CATEGORY_OPENABLE))
                        check(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                        actions += checkNotNull(request.action)
                        val result = if (actions.size == 2) Intent() else Intent().setData(picked)
                        dispatchResult(requestCode, Activity.RESULT_OK, result)
                    }
                }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                TripCalendar(activity, repository, trip, onTrips = {})
                            }
                        }
                    }
                }
                fun awaitText(text: String) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                }
                awaitText("Import")
                compose.onNodeWithTag("trip-tab-3").performClick()
                compose.onNodeWithText("Save trip backup").performClick()
                awaitText("Choose save location")
                compose.onNodeWithText("Choose save location").performClick()
                awaitText("Trip backup saved.")
                val bytes = checkNotNull(resolver.openInputStream(picked)).use { it.readBytes() }
                val parsed = TripBackupCodec.decode(bytes.inputStream())
                assertEquals(trip.title, parsed.title)
                assertEquals("Plan de prueba", parsed.events.single().title)
                assertEquals(null, parsed.events.single().timing)
                assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("private-"))
                assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("provider-event-ID"))

                compose.onNodeWithText("Preview trip backup").performClick()
                awaitText("No readable backup was selected. Choose a local backup file again.")
                assertEquals(listOf(id), dao.trips().map { it.id })
                assertEquals(0L, dao.trip(id)?.revision)
                compose.onNodeWithText("Preview trip backup").performClick()
                awaitText("Trip backup preview")
                awaitText("$day 17:00 · Plan de prueba")
                compose.onNodeWithText("Close preview").performClick()
                assertEquals(listOf(Intent.ACTION_CREATE_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT), actions)
                assertEquals(listOf(id), dao.trips().map { it.id })
                assertEquals(listOf(row), dao.events(id))
                assertEquals(0L, dao.trip(id)?.revision)
                assertEquals(listOf(ticket), stores.forTrip(id).list())
                assertEquals("private-wallet-note-sentinel", stores.notesForTrip(id).read().insurance)
            }
        } finally {
            resolver.delete(picked, null, null)
            stores.removeTrip(id)
            database.close()
        }
    }
}
