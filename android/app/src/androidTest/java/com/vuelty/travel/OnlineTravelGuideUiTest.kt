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
    }
}
