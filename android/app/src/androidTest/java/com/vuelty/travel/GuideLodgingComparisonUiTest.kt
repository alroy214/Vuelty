package com.vuelty.travel

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideLodgingComparisonUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lodgingComparisonResolvesHebrewResources() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(R.string.guide_lodging_compare, lodgingResource(R.string.guide_lodging_compare, "en"))
        assertEquals("השוואת מקומות לינה", target.getString(lodgingResource(R.string.guide_lodging_compare, "he")))
        assertEquals("ללא החזר", target.getString(lodgingResource(R.string.guide_lodging_cancellation_nonrefundable, "iw")))
        assertEquals(
            "המחיר לאדם זהה בשתי ההצעות במטבע EUR.",
            target.getString(lodgingResource(R.string.guide_lodging_same_price, "he"), "EUR"),
        )
    }

    @Test fun hebrewComparisonRendersInRtlAndCanBeDismissed() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(target.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("he-IL"))
        }
        val dismissed = AtomicInteger()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalConfiguration provides config,
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    GuideLodgingComparison(
                        TravelGuidePage("Fixture City", null, "Fixture_City"),
                        listOf("Fixture Lodge", "Fixture Inn"),
                        null,
                    ) {
                        dismissed.incrementAndGet()
                    }
                }
            }
        }
        compose.onNodeWithText("השוואת מקומות לינה").assertExists()
        compose.onNodeWithText("הזינו מחיר בלי מפריד אלפים", substring = true).assertExists()
        compose.onNodeWithText("אפשרות 1: Fixture Lodge").assertExists()
        compose.onNodeWithText("תנאי ביטול בהצעה 1 (בהזנה ידנית): לא נבדק").assertExists()
        compose.onNodeWithTag("guide-stay-listing-source").assertExists()
        compose.onNodeWithText("חזרה לתוצאות").performClick()
        assertEquals(1, dismissed.get())
    }

    @Test fun savedStaysCompareManualQuotesWithoutLookingUpOrSavingThem() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(target.noBackupFilesDir, UUID.randomUUID().toString())
        val fetchedAt = Instant.parse("2026-11-02T23:45:00Z")
        val store = SavedTravelGuideStore(folder) { fetchedAt }
        val names = listOf("Fixture Lodge · twin room", "Fixture Inn · two-bedroom unit")
        val page = TravelGuidePage("Fixture City", null, "Fixture_City")
        val destination = "Fixture City"
        val kind = TravelGuideKind.Lodging
        requireNotNull(store.save(destination, kind, page, names, 123L))
        val reads = AtomicInteger()
        val opened = CopyOnWriteArrayList<String>()
        val links = object : UriHandler {
            override fun openUri(uri: String) { opened.add(uri) }
        }
        val offline = OnlineTravelGuide { reads.incrementAndGet(); throw IOException("Offline fixture") }
        val compare = target.getString(R.string.guide_lodging_compare)
        val saved = target.getString(R.string.travel_guide_saved_open)
        val changed = target.getString(R.string.guide_lodging_difference, names[1], "30", "EUR")
        fun waitFor(text: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalOnlineTravelGuide provides offline,
                        LocalSavedTravelGuideStore provides store,
                        LocalUriHandler provides links,
                    ) {
                        OnlineTravelGuideCard(destination, kind)
                    }
                }
            }
            waitFor(saved)
            compose.onNodeWithText(saved).performClick()
            waitFor(compare)
            compose.onNodeWithText(compare).performClick()
            compose.onNodeWithText(target.getString(R.string.guide_lodging_choice, 1, names[0])).assertExists()
            compose.onNodeWithText(target.getString(R.string.guide_lodging_listing_date, "2026-11-02")).assertExists()
            val revisionLabel = target.getString(R.string.travel_guide_source_revision, 123L)
            val comparisonSource = compose.onNode(
                hasTestTag("guide-stay-listing-source") and hasText(revisionLabel)
            )
            comparisonSource.assertExists()
            comparisonSource.performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf("https://en.wikivoyage.org/wiki/Special:PermanentLink/123"), opened)
                assertEquals(0, reads.get())
            }
            fun cancellation(quote: Int, value: Int) =
                target.getString(R.string.guide_lodging_cancellation, quote, target.getString(value))
            val unknown = R.string.guide_lodging_cancellation_unknown
            val refundable = R.string.guide_lodging_cancellation_refundable
            val nonrefundable = R.string.guide_lodging_cancellation_nonrefundable
            val preferCancellation = compose.onNodeWithTag("guide-stay-prefer-free-cancellation")
            val preferredStay = target.getString(R.string.guide_lodging_cancellation_match, names[0])
            compose.onNodeWithText(preferredStay).assertDoesNotExist()
            preferCancellation.performScrollTo().performClick()
            waitFor(target.getString(R.string.guide_lodging_cancellation_missing))
            for ((quote, terms) in listOf(1 to refundable, 2 to nonrefundable)) {
                compose.onNodeWithText(cancellation(quote, unknown)).assertExists()
                compose.onNodeWithTag("guide-stay-cancellation-$quote").performScrollTo().performClick()
                compose.onNodeWithText(target.getString(terms)).performClick()
                compose.onNodeWithText(cancellation(quote, terms)).assertExists()
            }
            waitFor(preferredStay)
            preferCancellation.performScrollTo().performClick()
            compose.onNodeWithText(preferredStay).assertDoesNotExist()
            val stepFree = compose.onNodeWithTag("guide-stay-prefer-step-free")
            val stepFreeMatch = target.getString(R.string.guide_lodging_access_match, names[0])
            compose.onNodeWithTag("guide-stay-entrance-1").assertDoesNotExist()
            stepFree.performScrollTo().performClick()
            waitFor(target.getString(R.string.guide_lodging_access_missing))
            compose.onNodeWithTag("guide-stay-entrance-1").performScrollTo().performClick()
            compose.onNodeWithText(target.getString(R.string.guide_lodging_access_yes)).performClick()
            compose.onNodeWithText(stepFreeMatch).assertDoesNotExist()
            compose.onNodeWithTag("guide-stay-entrance-2").performScrollTo().performClick()
            compose.onNodeWithText(target.getString(R.string.guide_lodging_access_no)).performClick()
            waitFor(stepFreeMatch)
            val conflict = target.getString(R.string.guide_lodging_preferences_conflict)
            val secondStepFreeMatch = target.getString(R.string.guide_lodging_access_match, names[1])
            preferCancellation.performScrollTo().performClick()
            waitFor(preferredStay)
            compose.onNodeWithText(conflict).assertDoesNotExist()
            fun selectEntrance(quote: Int, answer: Int) {
                compose.onNodeWithTag("guide-stay-entrance-$quote").performScrollTo().performClick()
                compose.onNodeWithText(target.getString(answer)).performClick()
            }
            selectEntrance(1, R.string.guide_lodging_access_no)
            selectEntrance(2, R.string.guide_lodging_access_yes)
            waitFor(conflict)
            compose.onNodeWithText(preferredStay).assertExists()
            compose.onNodeWithText(secondStepFreeMatch).assertExists()
            selectEntrance(2, R.string.guide_lodging_access_unknown)
            waitFor(target.getString(R.string.guide_lodging_access_missing))
            compose.onNodeWithText(conflict).assertDoesNotExist()
            preferCancellation.performScrollTo().performClick()
            stepFree.performScrollTo().performClick()
            compose.onNodeWithText(stepFreeMatch).assertDoesNotExist()
            for ((tag, value) in listOf("guide-stay-first-price" to "120", "guide-stay-second-price" to "90",
                "guide-stay-currency" to "EUR")) {
                compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)
            }
            // The cheap quote could be for the wrong unit. A numeric entry alone is not approval.
            compose.onNodeWithText(changed).assertDoesNotExist()
            val comparability = compose.onNodeWithTag("guide-stay-confirm-comparable")
            comparability.performScrollTo().performClick()
            waitFor(changed)
            compose.onNodeWithTag("guide-stay-second-price").performScrollTo().performTextReplacement("80")
            compose.onNodeWithText(target.getString(R.string.guide_lodging_difference, names[1], "40", "EUR"))
                .assertDoesNotExist()
            compose.onNodeWithTag("guide-stay-second-price").performScrollTo().performTextReplacement("120")
            comparability.performScrollTo().performClick()
            waitFor(target.getString(R.string.guide_lodging_same_price, "EUR"))
            compose.onNodeWithTag("guide-stay-second-price").performScrollTo().performTextReplacement("140")
            comparability.performScrollTo().performClick()
            waitFor(target.getString(R.string.guide_lodging_difference, names[0], "20", "EUR"))
            compose.onNodeWithText(target.getString(R.string.travel_guide_close_listing)).performClick()
            compose.onNodeWithText(compare).performClick()
            compose.onNodeWithText(changed).assertDoesNotExist()
            compose.onNodeWithText(cancellation(1, unknown)).assertExists()
            compose.onNodeWithText(cancellation(2, unknown)).assertExists()
            compose.onNodeWithTag("guide-stay-entrance-1").assertDoesNotExist()
            stepFree.performScrollTo().performClick()
            waitFor(target.getString(R.string.guide_lodging_access_missing))
            compose.onNodeWithText(stepFreeMatch).assertDoesNotExist()
            assertEquals(0, reads.get())
            assertEquals(names, store.load(destination, kind)?.places)
        } finally {
            folder.deleteRecursively()
        }
    }
}
