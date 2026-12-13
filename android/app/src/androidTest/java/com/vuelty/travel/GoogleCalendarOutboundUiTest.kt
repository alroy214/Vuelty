package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GoogleCalendarOutboundUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cancelSendsNothingAndExplicitConfirmUsesFreshSavedTripOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val day = LocalDate.parse("2026-12-14")
        val trip = Trip(title = "Private fixture trip", destinations = "Kyoto, Japan", start = day, end = day)
        val zone = ZoneId.of("Asia/Tokyo")
        val id = "bound-calendar@group.calendar.google.com"
        val account = "fixture@example.invalid"
        val allowed = EventRow(trip.id, "local", "Museum afternoon", day.toString(), "14:00", "14:45",
            Category.SIGHTSEEING.name, "private address", "private note", false)
        val protected = allowed.copy(id = "protected", title = "Protected ticket", start = "11:00", end = "12:00", locked = true)
        val requests = CopyOnWriteArrayList<GoogleCalendarRequest>()
        val transport = GoogleCalendarTransport { request, _ ->
            requests += request
            GoogleCalendarResponse(200, JSONObject().put("id",
                if (request.uri.path.endsWith("/events")) stableVueltyGoogleEventId(trip.id, "local") else id))
        }
        val session = VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token", transport)
        val binding = GoogleCalendarConnectionCoordinator(object : GoogleCalendarBindingStore {
            var state: GoogleCalendarBinding? = null
            override fun load() = state
            override fun save(binding: GoogleCalendarBinding) { state = binding }
        })
        try {
            val dao = db.travelDao()
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(allowed, protected), emptyList())
            val repository = TripRepository(dao)
            assertTrue(repository.setConfirmedDayZone(trip.id, day, 0L, zone.id))
            binding.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, session)
            val workspace = repository.workspace(trip.id)
            val selected = workspace.calendar.events.single { it.id == allowed.id }
            val destination = binding.boundDestination(account, session)!!
            assertNull(prepareGoogleCalendarOutbound(workspace,
                workspace.calendar.events.single { it.id == protected.id }, zone, destination))
            val review = prepareGoogleCalendarOutbound(workspace, selected, zone, destination)!!
            compose.setContent {
                val scope = rememberCoroutineScope()
                var show by remember { mutableStateOf(true) }
                var status by remember { mutableStateOf<GoogleCalendarOutboundResult?>(null) }
                MaterialTheme {
                    Column {
                        if (show) GoogleCalendarOutboundConfirmation(review, account, true, onCancel = { show = false },
                            onSend = {
                                show = false
                                scope.launch {
                                    status = withContext(Dispatchers.IO) {
                                        sendGoogleCalendarOutbound(review, true, account, session, binding,
                                            repository::readGoogleCalendarOutbound)
                                    }
                                }
                            })
                        else TextButton(onClick = { show = true }) { Text("Return to fixture review") }
                        status?.let { Text(it.name) }
                    }
                }
            }
            compose.onNodeWithTag("google-outbound-cancel").performClick()
            assertEquals(1, requests.size)
            assertEquals(1L, dao.trip(trip.id)?.revision)
            compose.onNodeWithText("Return to fixture review").performClick()
            compose.onNodeWithTag("google-outbound-confirm").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("SENT").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, requests.size)
            val request = requests.last()
            assertEquals("/calendar/v3/calendars/$id/events", request.uri.path)
            val body = request.body!!.toString()
            assertFalse(body.contains("private address") || body.contains("private note") || body.contains("Protected ticket"))
            assertEquals(listOf(protected, allowed), dao.events(trip.id))
            assertEquals(1L, dao.trip(trip.id)?.revision)
            assertTrue(repository.setConfirmedDayZone(trip.id, day, 1L, "Pacific/Honolulu"))
            assertEquals(GoogleCalendarOutboundResult.STALE, sendGoogleCalendarOutbound(review, true, account,
                session, binding, repository::readGoogleCalendarOutbound))
            assertEquals(2, requests.size)
        } finally {
            session.disconnect()
            db.close()
        }
    }
}
