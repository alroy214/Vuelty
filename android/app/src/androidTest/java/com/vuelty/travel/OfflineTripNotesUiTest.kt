package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.Locale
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
        fun awaitText(text: String) {
            compose.waitUntil(12_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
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
                // Persistence is the subject of this test, not the emulator keyboard.
                field(label).performScrollTo().performSemanticsAction(SemanticsActions.SetText) { setText ->
                    assertTrue("Notes field did not accept its synthetic draft: $label", setText(AnnotatedString(value)))
                }
            }
        }
        fun saveNotes(stage: String) {
            val save = compose.onNodeWithText("Save notes")
            save.assertIsDisplayed().assertIsEnabled()
            android.util.Log.i("VueltyNotesFixture", "$stage: Save displayed and enabled")
            save.performSemanticsAction(SemanticsActions.OnClick) { click ->
                assertTrue("$stage: Save did not handle the click action", click())
            }
            android.util.Log.i("VueltyNotesFixture", "$stage: Save handled the semantics action")
            compose.waitUntil(12_000) {
                assertTrue("$stage: the editor reported a save error",
                    compose.onAllNodesWithText("Could not save the notes.").fetchSemanticsNodes().isEmpty())
                compose.onAllNodesWithText("Private trip notes").fetchSemanticsNodes().isEmpty()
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
                    assertValues(values)
                    saveNotes("Initial write")
                }
            } finally {
                first.close()
            }
            val reopened = database()
            try {
                openMountedNotes(reopened) {
                    compose.onNodeWithText("Save notes").assertDoesNotExist()
                    for ((label, value) in fields.zip(values)) {
                        field(label).assertDoesNotExist()
                        compose.onNodeWithText(value).performScrollTo().assertIsDisplayed()
                    }
                    compose.onNodeWithText("Edit notes").assertIsDisplayed().performClick()
                    assertValues(values)
                    edit(List(3) { "" })
                    assertValues(List(3) { "" })
                    saveNotes("Clear reopened notes")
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


    @Test fun privateNotesUseSelectedLanguageWithoutClearingUnsubmittedDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tripId = UUID.randomUUID().toString()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val locale = mutableStateOf(Locale.forLanguageTag("he"))
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { OfflineTripWalletEntry(tripId, locale.value) } }
                }
                compose.onNodeWithText("הערות ללא אינטרנט").performClick()
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithText("כתובת בשפה המקומית").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithText("הערות פרטיות לטיול").assertIsDisplayed()
                val draft = AnnotatedString("כתובת בדיקה")
                compose.onNode(hasText("כתובת בשפה המקומית") and hasSetTextAction())
                    .performSemanticsAction(SemanticsActions.SetText) { setText -> assertTrue(setText(draft)) }
                compose.runOnIdle { locale.value = Locale.forLanguageTag("es") }
                compose.onNodeWithText("Notas privadas del viaje").assertIsDisplayed()
                compose.onNode(hasText("Dirección en el idioma local") and hasSetTextAction())
                    .performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, draft))
                compose.onNodeWithText("Cancelar").performClick()
                assertTrue(stores.notesForTrip(tripId).read().empty)
            }
        } finally {
            stores.removeTrip(tripId)
        }
    }


    @Test fun unreadableOfflineNotesCanBeRetriedWithoutClosingOrOverwriting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tripId = UUID.randomUUID().toString()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val wallet = stores.forTrip(tripId)
        val notes = stores.notesForTrip(tripId)
        try {
            val ticket = wallet.importSelected("%PDF-1.7\nsynthetic ticket".byteInputStream())
            val local = java.io.File(wallet.localFile(ticket).parentFile, "private-notes-v1")
            val malformed = byteArrayOf(0, 0, 0, 2)
            local.writeBytes(malformed)
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { OfflineTripWalletEntry(tripId, Locale.ENGLISH) } }
                }
                compose.onNodeWithText("Offline notes").performClick()
                val error = "Could not read the saved notes."
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithText(error).fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithText(error).assertIsDisplayed()
                compose.onNodeWithText("Save notes").assertDoesNotExist()
                compose.onNodeWithText("Try again").assertIsDisplayed().assertIsEnabled()
                assertTrue(local.readBytes().contentEquals(malformed))
                val recovered = OfflineTripNotes(address = "Synthetic address")
                notes.save(recovered)
                compose.onNodeWithText("Try again").performClick()
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithText("Address in the local language").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithText(error).assertDoesNotExist()
                compose.onNode(hasText("Address in the local language") and hasSetTextAction()).assertDoesNotExist()
                compose.onNodeWithText(recovered.address).assertIsDisplayed()
                compose.onNodeWithText("Insurance details").assertDoesNotExist()
                compose.onNodeWithText("Save notes").assertDoesNotExist()
                compose.onNodeWithText("Close").performClick()
                assertEquals(recovered, notes.read())
                assertEquals(listOf(ticket), wallet.list())
            }
        } finally {
            stores.removeTrip(tripId)
        }
    }
}
