package com.vuelty.travel

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParisDirectedWalkReviewTest {
    private val now = Instant.parse("2026-12-11T09:00:00Z")
    private val date = LocalDate.of(2026, 12, 11)
    private val context = DayPreviewContext("selected-trip", 2, date, parisReviewZone)
    private val geometry = listOf(
        IgnRoutePoint(2.342493, 48.862278), IgnRoutePoint(2.342488, 48.862269),
        IgnRoutePoint(2.330249, 48.864192), IgnRoutePoint(2.330172, 48.864217),
    )
    private val result = IgnWalkingRouteResult.Available(
        1081.1, 1075.3, geometry, URI("https://cartes.gouv.fr"),
        "IGN BD TOPO", "2026-12-10", now,
    )

    @Test fun requestsOnlyTheReviewedDirectionAndDisplaysScopeBoundEvidence() {
        val evidence = readParisDirectedWalk(context, { now }) { start, end ->
            assertEquals(IgnRoutePoint(2.342577, 48.862258), start)
            assertEquals(IgnRoutePoint(2.330183, 48.864231), end)
            result
        }
        assertNotNull(evidence)
        assertEquals(1081.1, evidence!!.distanceMeters, 0.001)
        assertEquals(geometry, evidence.geometry)
        val line = projectParisRouteSchematic(evidence.geometry)
        assertEquals(geometry.size, line.size)
        assertTrue(line.first().east > line.last().east)
        assertTrue(line.first().south > line.last().south)
        assertTrue(line[1].south > line.first().south) // Keeps the provider bend, not a straight line.
        assertTrue(projectParisRouteSchematic(geometry.take(2)).isEmpty())
        assertTrue(evidence.request.query.startsWith(
            "resource=bdtopo-osrm&start=2.342577,48.862258&end=2.330183,48.864231"
        ))
        assertTrue(evidence.visibleAt(context, now.plusSeconds(100)))
        assertFalse(evidence.visibleAt(context.copy(revision = 3), now))
        assertFalse(evidence.visibleAt(context.copy(tripId = "another-trip"), now))
        assertFalse(evidence.visibleAt(context, now.plusSeconds(600)))
    }

    @Test fun rejectsWrongDayAndZoneWithoutMakingARequest() {
        assertNull(readParisDirectedWalk(context.copy(date = date.plusDays(1)), { now }) { _, _ -> error("unexpected") })
        assertNull(readParisDirectedWalk(context.copy(zone = ZoneOffset.UTC), { now }) { _, _ -> error("unexpected") })
    }

    @Test fun rejectsReverseAndUnreviewedButCloseEndpoints() {
        val moved = geometry.toMutableList().apply {
            set(0, IgnRoutePoint(2.342528, 48.862278)) // Still close to the public anchor; not reviewed.
        }
        val changedDeparture = geometry.toMutableList().apply {
            set(1, IgnRoutePoint(2.342404, 48.862269))
        }
        for (path in listOf(geometry.reversed(), moved, changedDeparture)) {
            assertNull(readParisDirectedWalk(context, { now }) { _, _ -> result.copy(geometry = path) })
        }
        assertNull(readParisDirectedWalk(context, { now }) { _, _ -> IgnWalkingRouteResult.EndpointGap(32.0, 2.0) })
    }

    @Test fun rejectsStaleUnknownOrFutureGraphAndPriorResponse() {
        for (version in listOf("2026-12-01", "2026-12-12", "not-a-date")) {
            assertNull(readParisDirectedWalk(context, { now }) { _, _ -> result.copy(resourceVersion = version) })
        }
        assertNull(readParisDirectedWalk(context, { now }) { _, _ -> result.copy(retrievedAt = now.minusSeconds(31)) })
        assertNull(readParisDirectedWalk(context, { now }) { _, _ -> result.copy(retrievedAt = now.plusSeconds(1)) })
    }
}
