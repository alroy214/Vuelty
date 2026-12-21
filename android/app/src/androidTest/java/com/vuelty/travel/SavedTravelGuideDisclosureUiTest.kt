package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedTravelGuideDisclosureUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun restoredSavedGuideStaysOpenAfterExplicitOfflineRefreshFails() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = context.noBackupFilesDir.resolve("saved-guide-disclosure-${UUID.randomUUID()}")
        val store = SavedTravelGuideStore(folder) { Instant.parse("2026-12-13T00:00:00Z") }
        val calls = AtomicInteger()
        val provider = OnlineTravelGuide {
            calls.incrementAndGet()
            throw IOException("Offline")
        }
        val destination = "Kyoto, Japan"
        val listing = "Kiyomizu Temple"
        val kind = TravelGuideKind.Activities
        val restored = StateRestorationTester(compose)
        fun await(value: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            assertNotNull(store.save(destination, kind,
                TravelGuidePage("Kyoto/Higashiyama", null, "Kyoto/Higashiyama"), listOf(listing)))
            restored.setContent {
                CompositionLocalProvider(
                    LocalOnlineTravelGuide provides provider,
                    LocalSavedTravelGuideStore provides store,
                ) {
                    MaterialTheme { OnlineTravelGuideCard(destination, kind) }
                }
            }
            val open = context.getString(R.string.travel_guide_saved_open)
            await(open)
            compose.onNodeWithText(open).performClick()
            compose.onNodeWithText(listing).assertIsDisplayed()

            restored.emulateSavedInstanceStateRestore()
            await(listing)
            assertEquals(0, calls.get())
            compose.onNodeWithText(context.getString(R.string.travel_guide_find_activities)).performClick()
            await(context.getString(R.string.travel_guide_unavailable))
            compose.onNodeWithText(listing).assertIsDisplayed()
            assertEquals(1, calls.get())
            compose.onNodeWithText(context.getString(R.string.travel_guide_saved_hide)).performClick()

            restored.emulateSavedInstanceStateRestore()
            await(open)
            compose.onNodeWithText(listing).assertDoesNotExist()
            assertEquals(1, calls.get())
        } finally {
            folder.deleteRecursively()
        }
    }
}
