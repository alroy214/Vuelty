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
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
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
        val ctx = instrumentation.targetContext
        val search = ctx.getString(R.string.travel_guide_find_activities)
        val unavailable = ctx.getString(R.string.travel_guide_unavailable)
        val noDestination = ctx.getString(R.string.travel_guide_no_destination, "Kyoto, synthetic fixture")
        val requests = CopyOnWriteArrayList<URI>()
        val result = AtomicReference("not reached")
        val guide = OnlineTravelGuide { uri ->
            requests += uri
            result.set("request started")
            try {
                readGuide(uri).also { result.set("provider returned JSON") }
            } catch (error: IOException) {
                result.set(error.javaClass.simpleName)
                throw error
            }
        }
        fun hasText(value: String) =
            compose.onAllNodesWithText(value, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOnlineTravelGuide provides guide) {
                    // Observe the same production HTTPS transport; no mock or retry for this check.
                    OnlineTravelGuideCard("Kyoto, synthetic fixture", TravelGuideKind.Activities)
                }
            }
        }
        compose.onNodeWithText("Kyoto", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, requests.size)
        compose.onNodeWithText(search).performClick()
        try {
            compose.waitUntil(22_000) { hasText("Kyoto") || hasText(unavailable) || hasText(noDestination) }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Guide state did not settle; requests=${requests.size}; transport=${result.get()}", error)
        }
        assertEquals(listOf(URI.create("https://en.wikivoyage.org/w/rest.php/v1/search/title?q=Kyoto&limit=5")),
            requests.toList())
        assertTrue("No Kyoto result; transport=${result.get()}; unavailable=${hasText(unavailable)}; " +
            "noDestination=${hasText(noDestination)}", hasText("Kyoto"))
        // Stop here: opening a guide article or venue would be a distinct user action/request.
    }
}
