package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModernPreviewOnlineGuideAcceptanceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun doesNotSearchWhenWithheldClosedOrDestinationRejected() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val search = context.getString(R.string.travel_guide_find_activities)
        val phase = mutableStateOf(0)
        val requests = CopyOnWriteArrayList<URI>()
        val guide = OnlineTravelGuide { uri ->
            requests += uri
            throw IOException("Acceptance fixture should never contact its transport")
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOnlineTravelGuide provides guide) {
                    when (phase.value) {
                        0 -> OnlineTravelGuideCard("Kyoto, synthetic fixture", TravelGuideKind.Activities)
                        1 -> Unit // Caller dismissed the choice without authorizing a lookup.
                        2 -> OnlineTravelGuideCard("x", TravelGuideKind.Activities) // Ineligible city.
                        else -> Unit
                    }
                }
            }
        }
        compose.onNodeWithText(search).assertExists()
        compose.runOnIdle {
            assertEquals(0, requests.size)
            phase.value = 1
        }
        compose.onNodeWithText(search).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, requests.size)
            phase.value = 2
        }
        compose.onNodeWithText(search).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, requests.size) }
    }

    @Test fun explicitTapGetsOnePublicCitySearchFromTheRealProvider() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Explicit CI consent for the fixed public city query required",
            InstrumentationRegistry.getArguments().getString("vueltyModernLiveGuide") == "true")
        val search = instrumentation.targetContext.getString(R.string.travel_guide_find_activities)
        compose.setContent {
            MaterialTheme {
                // Real default transport, fixed public destination; no user account or saved trip.
                OnlineTravelGuideCard("Kyoto, synthetic fixture", TravelGuideKind.Activities)
            }
        }
        compose.onNodeWithText("Kyoto").assertDoesNotExist()
        compose.onNodeWithText(search).performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Kyoto").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Kyoto").assertExists()
        // Stop here: opening a guide article or venue would be a distinct user action/request.
    }
}
