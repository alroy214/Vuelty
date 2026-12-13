package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
        assertEquals(1, loaded.get())
        compose.onNodeWithText("Jaffa Clock Tower").performClick()
        val detail = target.getString(R.string.travel_guide_listing_source, "Tel Aviv/Jaffa")
        await(detail)
        assertEquals(1, searched.get())
        assertEquals(1, loaded.get())
        compose.onNodeWithText(target.getString(R.string.travel_guide_close_listing)).performClick()
        compose.onNodeWithText(detail).assertDoesNotExist()
        compose.onNodeWithText("Jaffa Clock Tower").assertExists()
        assertEquals(1, loaded.get())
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
                    assertEquals("action=parse&prop=wikitext&format=json&formatversion=2&page=Barcelona", uri.query)
                    """{"parse":{"title":"Barcelona","wikitext":"* {{see | name=City Museum }}"}}"""
                }
                2 -> {
                    assertEquals("action=parse&prop=wikitext&format=json&formatversion=2&page=Barcelona/Ciutat_Vella",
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
