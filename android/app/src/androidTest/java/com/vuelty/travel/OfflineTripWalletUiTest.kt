package com.vuelty.travel

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class OfflineTripWalletUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun pickerCancellationThenPrivatePdfSurvivesLossOfSourceAndCanBeRemoved() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val id = UUID.randomUUID().toString()
        val day = LocalDate.of(2026, 12, 15)
        val trip = Trip(id, "Synthetic wallet trip", "Paris", day, day)
        val stores = TripTicketStores(context.noBackupFilesDir)
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-wallet-$id.pdf")
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
        }))
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val pdf = PdfDocument()
            try {
                for (number in 1..2) {
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(200, 240, number).create())
                    page.canvas.drawColor(if (number == 1) Color.RED else Color.BLUE)
                    pdf.finishPage(page)
                }
                checkNotNull(resolver.openOutputStream(picked)).use { pdf.writeTo(it) }
            } finally {
                pdf.close()
            }
            val repo = TripRepository(db.travelDao(), stores)
            assertTrue(repo.create(trip))
            var launches = 0
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val request = contract.createIntent(context, input)
                        check(request.action == Intent.ACTION_OPEN_DOCUMENT)
                        check(request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.contains("application/pdf") == true)
                        launches++
                        if (launches == 1) dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                        else dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked))
                    }
                }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                fun mount() {
                    scenario.onActivity { activity ->
                        activity.setContent {
                            MaterialTheme {
                                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                    TripCalendar(activity, repo, trip, onTrips = {})
                                }
                            }
                        }
                    }
                }
                mount()
                fun awaitText(label: String) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                }
                fun awaitPage(number: Int) {
                    val description = "Ticket page $number"
                    compose.waitUntil(12_000) {
                        compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithContentDescription(description).assertIsDisplayed()
                }
                awaitText("Import")
                compose.onNodeWithTag("trip-tab-3").assertIsDisplayed().performClick()
                val openWallet = hasText("Offline tickets") and hasClickAction()
                compose.waitUntil(12_000) { compose.onNode(openWallet).isDisplayed() }
                compose.onNode(openWallet).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                awaitText("No tickets saved for this trip.")
                compose.onNodeWithText("Choose file").performClick()
                compose.onNodeWithText("No tickets saved for this trip.").assertIsDisplayed()
                assertTrue(stores.forTrip(id).list().isEmpty())
                compose.onNodeWithText("Choose file").performClick()
                awaitText("Ticket 1 · PDF")
                assertEquals(1, stores.forTrip(id).list().size)
                assertEquals(1, resolver.delete(picked, null, null))
                scenario.recreate()
                mount()
                awaitText("Ticket 1 · PDF")
                assertEquals(1, stores.forTrip(id).list().size)
                compose.onNodeWithText("View").performClick()
                awaitPage(1)
                compose.onNodeWithText("Page 1 of 2").assertIsDisplayed()
                compose.onNodeWithText("Previous").assertIsNotEnabled()
                compose.onNodeWithText("Next").performClick()
                awaitPage(2)
                compose.onNodeWithText("Page 2 of 2").assertIsDisplayed()
                scenario.recreate()
                mount()
                awaitPage(2)
                compose.onNodeWithText("Page 2 of 2").assertIsDisplayed()
                compose.onNodeWithText("Next").assertIsNotEnabled()
                compose.onNodeWithText("Previous").performClick()
                awaitPage(1)
                compose.onNodeWithText("Page 1 of 2").assertIsDisplayed()
                compose.onNodeWithText("Close").performClick()
                compose.onNodeWithText("Remove").performClick()
                awaitText("Remove offline copy?")
                compose.onNodeWithText("Remove").performClick()
                awaitText("No tickets saved for this trip.")
                assertTrue(stores.forTrip(id).list().isEmpty())
                assertEquals(0L, db.travelDao().trip(id)?.revision)
                assertTrue(db.travelDao().events(id).isEmpty())
            }
        } finally {
            resolver.delete(picked, null, null)
            stores.removeTrip(id)
            db.close()
        }
    }

    @Test fun unreadableLocalPdfOffersRecoveryInSelectedLanguage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val store = stores.forTrip(id)
        try {
            // The local copy has a supported signature but cannot be decoded.
            val ticket = store.importSelected("%PDF-1.7\ntruncated".byteInputStream())
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { OfflineTripWalletEntry(id, Locale.forLanguageTag("he")) } }
                }
                compose.onNodeWithText("כרטיסים ללא אינטרנט").performClick()
                compose.waitUntil(12_000) { compose.onAllNodesWithText("הצגה").fetchSemanticsNodes().size == 1 }
                compose.onNodeWithText("הצגה").performClick()
                val message = "לא הצלחנו לפתוח את העותק הזה. סגור את התצוגה ובחר קובץ PDF, PNG או JPEG שאפשר לפתוח."
                compose.waitUntil(12_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().size == 1 }
                compose.onNodeWithText(message).assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                compose.onNodeWithText("סגירה").performClick()
                compose.onNodeWithText("בחירת קובץ").assertIsDisplayed().assertIsEnabled()
                assertEquals(listOf(ticket), store.list())
            }
        } finally {
            stores.removeTrip(id)
        }
    }

    @Test fun openPdfKeepsItsPageWhenWalletLanguageChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val locale = mutableStateOf(Locale.forLanguageTag("he"))
        val bytes = ByteArrayOutputStream()
        val pdf = PdfDocument()
        try {
            for (number in 1..2) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(200, 240, number).create())
                page.canvas.drawColor(if (number == 1) Color.RED else Color.BLUE)
                pdf.finishPage(page)
            }
            pdf.writeTo(bytes)
        } finally {
            pdf.close()
        }
        try {
            stores.forTrip(id).importSelected(bytes.toByteArray().inputStream())
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { OfflineTripWalletEntry(id, locale.value) } }
                }
                fun awaitText(label: String) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText(label).assertIsDisplayed()
                }
                awaitText("כרטיסים ללא אינטרנט")
                compose.onNodeWithText("כרטיסים ללא אינטרנט").performClick()
                awaitText("הצגה")
                compose.onNodeWithText("הצגה").performClick()
                awaitText("עמוד 1 מתוך 2")
                compose.onNodeWithText("הבא").performClick()
                awaitText("עמוד 2 מתוך 2")
                compose.runOnIdle { locale.value = Locale.forLanguageTag("es") }
                awaitText("Página 2 de 2")
                compose.onNodeWithContentDescription("Página 2 del billete").assertIsDisplayed()
                compose.onNodeWithText("Siguiente").assertIsNotEnabled()
            }
        } finally {
            stores.removeTrip(id)
        }
    }


    @Test fun twoLocalCopiesHaveDistinctAccessibleActionsAndConfirmTheSelectedCopy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val store = stores.forTrip(id)
        try {
            val first = store.importSelected("%PDF-1.7\nfirst".byteInputStream())
            val second = store.importSelected("%PDF-1.7\nsecond".byteInputStream())
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { OfflineTripWalletEntry(id, Locale.ENGLISH) } }
                }
                compose.onNodeWithText("Offline tickets").performClick()
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithContentDescription("Remove Ticket 2 · PDF").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithContentDescription("View Ticket 1 · PDF").assertIsDisplayed()
                compose.onNodeWithContentDescription("View Ticket 2 · PDF").assertIsDisplayed()
                compose.onNodeWithContentDescription("Remove Ticket 2 · PDF").performClick()
                compose.onNodeWithText("Ticket 2 · PDF").assertIsDisplayed()
                compose.onNodeWithText("Ticket 1 · PDF").assertDoesNotExist()
                compose.onNodeWithText("Cancel").performClick()
                assertEquals(setOf(first, second), store.list().toSet())
            }
        } finally {
            stores.removeTrip(id)
        }
    }
}
