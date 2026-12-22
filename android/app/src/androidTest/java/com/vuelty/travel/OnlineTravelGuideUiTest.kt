package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnlineTravelGuideUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun otherDestinationsShowListingsOnlyAfterCityAndGuideAreChosen() {
        val searched = AtomicInteger()
        val loaded = AtomicInteger()
        val runtime = OnlineTravelGuide { uri ->
            if (uri.path.endsWith("/search/title")) {
                assertEquals("q=Tel Aviv&limit=5", uri.query)
                searched.incrementAndGet()
                """{"pages":[{"title":"Tel Aviv/Jaffa","key":"Tel_Aviv/Jaffa","description":"Israel"}]}"""
            } else {
                loaded.incrementAndGet()
                """{"parse":{"title":"Tel Aviv/Jaffa","wikitext":"* {{see | name=Jaffa Clock Tower }}"}}"""
            }
        }
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        fun await(value: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOnlineTravelGuide provides runtime) {
                    OnlineTravelGuideCard("Tel Aviv, Israel", TravelGuideKind.Activities)
                }
            }
        }
        assertEquals(0, searched.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_find_activities)).performClick()
        await("Tel Aviv/Jaffa")
        assertEquals(1, searched.get())
        assertEquals(0, loaded.get())
        compose.onNodeWithText("Tel Aviv/Jaffa").performClick()
        await("Jaffa Clock Tower")
        await(target.getString(R.string.travel_guide_verify))
        await(target.getString(R.string.travel_guide_attribution))
        assertEquals(1, loaded.get())
        compose.onNodeWithText("Jaffa Clock Tower").performClick()
        val detail = target.getString(R.string.travel_guide_listing_source, "Tel Aviv/Jaffa")
        await(detail)
        compose.onNodeWithTag("guide-official-venue-hours").assertDoesNotExist()
        assertEquals(1, searched.get())
        assertEquals(1, loaded.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_close_listing)).performClick()
        compose.onNodeWithText(detail).assertDoesNotExist()
        compose.onNodeWithText("Jaffa Clock Tower").assertExists()
        assertEquals(1, loaded.get())
    }

    @Test fun savedGuideReopensWithoutNetworkAndDoesNotLeakAcrossDestinationOrKind() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.io.File(target.noBackupFilesDir, "guide-cache-test-${java.util.UUID.randomUUID()}")
        val now = java.time.Instant.parse("2026-12-13T12:00:00Z")
        val reads = AtomicInteger()
        val reopenedReads = AtomicInteger()
        val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
        val initial = OnlineTravelGuide { uri ->
            reads.incrementAndGet()
            if (uri.path.endsWith("/search/title")) {
                """{"pages":[{"title":"Kyoto/Higashiyama","key":"Kyoto/Higashiyama"}]}"""
            } else {
                """{"parse":{"title":"Kyoto/Higashiyama","revid":123456,"wikitext":"* {{see | name=Kiyomizu Temple }}\n* {{see | name=Saved garden }}"}}"""
            }
        }
        val offline = OnlineTravelGuide { reopenedReads.incrementAndGet(); throw java.io.IOException("Offline test") }
        val handler = object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) { opened.add(uri) }
        }
        val phase = androidx.compose.runtime.mutableIntStateOf(0)
        fun await(text: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            compose.setContent {
                MaterialTheme {
                    androidx.compose.runtime.key(phase.intValue) {
                        val store = androidx.compose.runtime.remember { SavedTravelGuideStore(dir) { now } }
                        CompositionLocalProvider(LocalOnlineTravelGuide provides (if (phase.intValue == 0) initial else offline),
                            LocalSavedTravelGuideStore provides store, androidx.compose.ui.platform.LocalUriHandler provides handler) {
                            OnlineTravelGuideCard(if (phase.intValue == 2) "Osaka, Japan" else "Kyoto, Japan",
                                if (phase.intValue == 3) TravelGuideKind.Lodging else TravelGuideKind.Activities)
                        }
                    }
                }
            }
            compose.onNodeWithText(target.getString(R.string.travel_guide_find_activities)).performClick()
            await("Kyoto/Higashiyama")
            compose.onNodeWithText("Kyoto/Higashiyama").performClick()
            await("Kiyomizu Temple")
            assertEquals(2, reads.get())
            assertEquals(null, SavedTravelGuideStore(dir) { now.plus(java.time.Duration.ofDays(30)) }
                .load("Kyoto, Japan", TravelGuideKind.Activities))
            compose.runOnIdle { phase.intValue = 1 }
            val reopen = target.getString(R.string.travel_guide_saved_open)
            await(reopen)
            compose.onNodeWithText("Kiyomizu Temple").assertDoesNotExist()
            compose.onNodeWithText(reopen).performClick()
            await("Kiyomizu Temple")
            await(target.getString(R.string.travel_guide_saved_read_only))
            await(target.getString(R.string.travel_guide_saved_date, "2026-12-13"))
            compose.onNodeWithText(target.getString(R.string.travel_guide_day_suggest)).assertDoesNotExist()
            assertEquals(0, opened.size)
            compose.onNodeWithText(target.getString(R.string.travel_guide_open, "Kyoto/Higashiyama")).performClick()
            compose.waitUntil(5_000) { opened.size == 1 }
            assertEquals("https://en.wikivoyage.org/wiki/Kyoto/Higashiyama", opened.single())
            val attribution = target.getString(R.string.travel_guide_attribution)
            await(attribution)
            compose.onNodeWithText(attribution).performClick()
            compose.waitUntil(5_000) { opened.size == 2 }
            assertEquals("https://en.wikivoyage.org/wiki/Wikivoyage:Copyleft", opened.last())
            val revision = target.getString(R.string.travel_guide_source_revision, 123456L)
            await(revision)
            compose.onNodeWithText(revision).performClick()
            compose.waitUntil(5_000) { opened.size == 3 }
            assertEquals("https://en.wikivoyage.org/wiki/Special:PermanentLink/123456", opened.last())
            compose.onNodeWithTag("guide-official-venue-hours").performClick()
            compose.waitUntil(5_000) { opened.size == 4 }
            assertEquals("https://www.kiyomizudera.or.jp/en/location/", opened.last())
            assertEquals(0, reopenedReads.get())
            compose.runOnIdle { phase.intValue = 2 }
            compose.onNodeWithText(reopen).assertDoesNotExist()
            compose.runOnIdle { phase.intValue = 3 }
            compose.onNodeWithText(reopen).assertDoesNotExist()
            assertEquals(0, reopenedReads.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun thinKyotoOverviewSuggestsOnlySameCityDistrictsAndRetriesOnDemand() {
        val calls = AtomicInteger()
        val runtime = OnlineTravelGuide { uri ->
            when (calls.getAndIncrement()) {
                0 -> {
                    assertEquals("q=Kyoto&limit=5", uri.query)
                    """{"pages":[
                        {"title":"Kyoto","key":"Kyoto"},
                        {"title":"Kyoto/Higashiyama","key":"Kyoto/Higashiyama"},
                        {"title":"Kyoto/Airport","key":"Kyoto/Airport","description":"international airport"},
                        {"title":"Osaka/Central","key":"Osaka/Central"},
                        {"title":"Kyoto/Higashiyama/Hotels","key":"Kyoto/Higashiyama/Hotels"}
                    ]}"""
                }
                1 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Kyoto", uri.query)
                    """{"parse":{"title":"Kyoto","wikitext":"* {{see | name=Funaoka Onsen }}\n* {{do | name=Toei Kyoto Studio Park }}"}}"""
                }
                2, 3 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Kyoto/Higashiyama", uri.query)
                    if (calls.get() == 3) throw java.io.IOException("Selected district unavailable")
                    org.json.JSONObject().put("parse", org.json.JSONObject()
                        .put("title", "Kyoto/Higashiyama")
                        .put("wikitext", (1..9).joinToString("\n") { "* {{see | name=District activity $it }}" }))
                        .toString()
                }
                else -> error("Unexpected guide request")
            }
        }
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        fun await(value: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOnlineTravelGuide provides runtime) {
                    OnlineTravelGuideCard("Kyoto, Japan", TravelGuideKind.Activities)
                }
            }
        }
        assertEquals(0, calls.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_find_activities)).performClick()
        await("Kyoto")
        assertEquals(1, calls.get())
        compose.onNodeWithText("Kyoto").performClick()
        await(target.getString(R.string.travel_guide_few_try_district, "Kyoto"))
        compose.onNodeWithText("Funaoka Onsen").assertExists()
        compose.onNodeWithText("Toei Kyoto Studio Park").assertExists()
        compose.onNodeWithText("Kyoto/Higashiyama").assertExists()
        compose.onNodeWithText("Kyoto/Airport").assertDoesNotExist()
        compose.onNodeWithText("Osaka/Central").assertDoesNotExist()
        compose.onNodeWithText("Kyoto/Higashiyama/Hotels").assertDoesNotExist()
        assertEquals(2, calls.get())
        compose.onNodeWithText("Kyoto/Higashiyama").performClick()
        await(target.getString(R.string.travel_guide_listings_unavailable, "Kyoto/Higashiyama"))
        assertEquals(3, calls.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_retry_listings)).performClick()
        await(target.getString(R.string.travel_guide_shortlist, 8))
        compose.onNodeWithText("District activity 1").assertExists()
        compose.onNodeWithText("District activity 8").assertExists()
        compose.onNodeWithText("District activity 9").assertDoesNotExist()
        assertEquals(4, calls.get())
    }

    @Test fun emptyCityOverviewPromptsForAnExplicitDistrictChoice() {
        val calls = AtomicInteger()
        val runtime = OnlineTravelGuide { uri ->
            when (calls.getAndIncrement()) {
                0 -> {
                    assertEquals("q=Barcelona&limit=5", uri.query)
                    """{"pages":[
                        {"title":"Barcelona","key":"Barcelona"},
                        {"title":"Barcelona Province","key":"Barcelona_Province"},
                        {"title":"Barcelona/Ciutat Vella","key":"Barcelona/Ciutat_Vella"}
                    ]}"""
                }
                1 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Barcelona", uri.query)
                    """{"parse":{"title":"Barcelona","wikitext":"* {{see | name=City Museum }}"}}"""
                }
                2 -> {
                    assertEquals("action=parse&prop=wikitext|revid&format=json&formatversion=2&page=Barcelona/Ciutat_Vella",
                        uri.query)
                    """{"parse":{"title":"Barcelona/Ciutat Vella","wikitext":"* {{sleep | name=District Hotel }}"}}"""
                }
                else -> error("Unexpected extra guide request")
            }
        }
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        fun await(value: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOnlineTravelGuide provides runtime) {
                    OnlineTravelGuideCard("Barcelona, Spain", TravelGuideKind.Lodging)
                }
            }
        }
        assertEquals(0, calls.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_find_lodging)).performClick()
        await("Barcelona")
        compose.onNodeWithText("Barcelona").performClick()
        await(target.getString(R.string.travel_guide_try_district, "Barcelona"))
        compose.onNodeWithText("Barcelona Province").assertDoesNotExist()
        assertEquals(2, calls.get())
        compose.onNodeWithText("Barcelona/Ciutat Vella").performClick()
        await("District Hotel")
        await(target.getString(R.string.travel_guide_lodging_verify))
        assertEquals(3, calls.get())
    }
}
