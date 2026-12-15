package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineTripNotesUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun typedNotesReopenWithPersistedTripAndBlankSaveClearsOnlyNotes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tripId = UUID.randomUUID().toString()
        val dbName = "private-notes-test-$tripId.db"
        val stores = TripTicketStores(context.noBackupFilesDir)
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(tripId, "Synthetic notes trip", "Madrid", day, day)
        val fields = listOf("Address in the local language", "Emergency contact", "Insurance details")
        val values = listOf("כתובת בדיקה", "Contacto de prueba", "Seguro de prueba")
        val privateStore = stores.notesForTrip(tripId)

        fun database() = Room.databaseBuilder(context, TravelDatabase::class.java, dbName).build()
        fun awaitText(text: String, present: Boolean = true) {
            compose.waitUntil(12_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == present
            }
        }
        fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())
        fun assertValues(expected: List<String>) {
            for ((label, value) in fields.zip(expected)) {
                field(label).performScrollTo().assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value)),
                )
            }
        }
        fun edit(values: List<String>) {
            for ((label, value) in fields.zip(values)) {
                field(label).performScrollTo().performTextReplacement(value)
            }
        }
        fun openMountedNotes(db: TravelDatabase, assertions: () -> Unit) {
            val repository = TripRepository(db.travelDao(), stores)
            val persisted = repository.trips().single { it.id == tripId }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, persisted, onTrips = {}) } }
                }
                awaitText("Import")
                compose.onNodeWithTag("trip-tab-3").performClick()
                compose.onNodeWithText("Offline notes").performClick()
                awaitText(fields.first())
                assertions()
            }
        }

        try {
            val first = database()
            try {
                assertTrue(TripRepository(first.travelDao(), stores).create(trip))
                openMountedNotes(first) {
                    assertValues(List(3) { "" })
                    edit(values)
                    compose.onNodeWithText("Save notes").performClick()
                    awaitText("Private trip notes", present = false)
                }
            } finally {
                first.close()
            }
            val reopened = database()
            try {
                openMountedNotes(reopened) {
                    assertValues(values)
                    edit(List(3) { "" })
                    compose.onNodeWithText("Save notes").performClick()
                    awaitText("Private trip notes", present = false)
                }
                assertTrue(privateStore.read().empty)
                assertEquals(0L, reopened.travelDao().trip(tripId)?.revision)
                assertTrue(reopened.travelDao().events(tripId).isEmpty())
                openMountedNotes(reopened) { assertValues(List(3) { "" }) }
            } finally {
                reopened.close()
            }
        } finally {
            stores.removeTrip(tripId)
            context.deleteDatabase(dbName)
        }
    }
}
