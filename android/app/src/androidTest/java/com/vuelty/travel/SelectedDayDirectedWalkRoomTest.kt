package com.vuelty.travel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectedDayDirectedWalkRoomTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val now = Instant.parse("2026-12-11T09:00:00Z")
    private val trip = Trip("walk-room", "Paris", "Paris, France", day, day)
    private val selection = DayPreviewContext(trip.id, 0, day, parisReviewZone)
    // Repository integration fixture only. Live provider bytes are verified independently.
    private val route = ParisDirectedWalkReview(
        selection, now, 1081.1, 1075.3, day.minusDays(1), URI("https://data.geopf.fr"),
    )

    @Test
    fun readingADirectedRouteDoesNotSaveItOrConfirmTheDayZone() = withRepo { repo ->
        assertTrue(repo.create(trip))
        val workspace = repo.workspace(trip.id)
        val evidence = readSelectedWalk(repo, workspace, selection, { now }) { scope, _ ->
            assertEquals(selection, scope)
            route
        }
        assertNotNull(evidence)
        assertEquals(workspace, repo.workspace(trip.id))
        assertNull(repo.confirmedDayZone(trip.id, day, 0))
    }

    @Test
    fun changingTheRevisionDuringProviderReadInvalidatesTheResult() = withRepo { repo ->
        assertTrue(repo.create(trip))
        val workspace = repo.workspace(trip.id)
        val evidence = readSelectedWalk(repo, workspace, selection, { now }) { _, _ ->
            assertTrue(repo.edit(trip.copy(title = "Renamed after the request")))
            route
        }
        assertNull(evidence)
    }

    private fun withRepo(block: (TripRepository) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            block(TripRepository(database.travelDao()))
        } finally {
            database.close()
        }
    }
}
