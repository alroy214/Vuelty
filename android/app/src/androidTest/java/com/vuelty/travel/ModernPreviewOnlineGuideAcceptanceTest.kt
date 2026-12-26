package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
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

    @Test fun normalDirectGuideGateRejectsUnusableOrNonPublicCityAndPreservesMunicipalGate() {
        fun city(value: String, enabled: Boolean = true, demo: Boolean = false) =
            directAssistantGuideDestination(false, enabled, demo, value)
        assertEquals("Kyoto", city("  Kyoto, synthetic private suffix"))
        assertEquals("San Francisco", city("San   Francisco"))
        for (value in listOf("", "X", "Kyoto 12 hotel", "Kyoto\nprivate", "Kyoto@example.com", "a".repeat(81), "Kyoto," + "a".repeat(101))) {
            assertEquals(null, city(value))
        }
        assertEquals(null, city("Kyoto", enabled = false))
        assertEquals(null, city("Kyoto", demo = true))
        assertEquals("Kyoto, Japan", directAssistantGuideDestination(true, false, false, "Kyoto, Japan"))
    }

    @Test fun normalPreviewDirectSheetRequiresCityConsentWithMunicipalGateDisabled() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val date = java.time.LocalDate.of(2026, 12, 15)
        val trip = Trip(title = "Synthetic local title", destinations = "Kyoto, synthetic private suffix", start = date, end = date.plusDays(1))
        val db = androidx.room.Room.inMemoryDatabaseBuilder(ctx, TravelDatabase::class.java).build()
        val requests = CopyOnWriteArrayList<URI>()
        val guide = OnlineTravelGuide { uri ->
            requests += uri
            """{"pages":[{"key":"Kyoto","title":"Kyoto"}]}"""
        }
        val clock = NantesPreviewRuntime({ java.time.Instant.parse("2026-12-15T07:00:00Z") }) { _, _, _ ->
            error("Municipal network must remain disabled")
        }
        val showing = mutableStateOf(true)
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(),
                trip.end.toString(), trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                emptyList(), emptyList())
            val repository = TripRepository(dao)
            val workspace = repository.workspace(trip.id)
            val suggestion = ctx.getString(R.string.calendar_assistant_discover_activities)
            val search = ctx.getString(R.string.travel_guide_find_activities)
            val intro = ctx.getString(R.string.calendar_assistant_guide_for, "Kyoto")
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalOnlineTravelGuide provides guide) {
                        if (showing.value) CalendarAssistantSheet(repository, workspace, date, clock,
                            sourceEnabled = false, publicPreviewGuideEnabled = true,
                            onClose = { showing.value = false }, onOpenDay = {}, showing = true,
                            onOpenTravelEvent = { _, _, _ -> error("No event action") },
                            onApply = { error("No calendar mutation") }, onApplyWeek = { error("No calendar mutation") })
                    }
                }
            }
            compose.onNodeWithTag("calendar-assistant-input").performTextReplacement("local text")
            compose.onNodeWithText(suggestion).assertDoesNotExist()
            compose.onNodeWithTag("calendar-assistant-input").performTextReplacement("")
            compose.onNodeWithText(suggestion).performScrollTo().performClick()
            compose.onNodeWithText(intro).assertExists()
            compose.onNodeWithText(search).assertExists()
            compose.runOnIdle { assertEquals(0, requests.size); showing.value = false }
            compose.onNodeWithText(search).assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, requests.size); showing.value = true }
            compose.onNodeWithText(suggestion).performScrollTo().performClick()
            compose.onNodeWithText(intro).assertExists()
            compose.runOnIdle { assertEquals(0, requests.size) }
            compose.onNodeWithText(search).performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Kyoto", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf(URI.create("https://en.wikivoyage.org/w/rest.php/v1/search/title?q=Kyoto&limit=5")), requests.toList())
            assertTrue(dao.events(trip.id).isEmpty())
        } finally { db.close() }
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
