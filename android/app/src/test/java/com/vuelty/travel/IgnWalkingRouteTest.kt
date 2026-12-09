package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IgnWalkingRouteTest {
    private val clock = MutableClock(Instant.parse("2026-12-09T15:00:00Z"))
    private val start = IgnRoutePoint(2.337325, 48.84932)
    private val end = IgnRoutePoint(2.367842, 48.85278)
    private val coordinates = "[[2.337325,48.84932],[2.355,48.850],[2.367842,48.85278]]"

    @Test
    fun preservesProviderFactsAndOnlySendsCoordinatesAndPublicOptions() {
        val result = adapter {
            assertEquals("data.geopf.fr", it.host)
            assertEquals("/navigation/itineraire", it.path)
            assertTrue(it.query.contains("start=2.337325,48.84932&end=2.367842,48.85278"))
            assertTrue(it.query.contains("profile=pedestrian"))
            assertTrue(it.query.contains("geometryFormat=geojson"))
            assertTrue(it.query.contains("distanceUnit=meter&timeUnit=second"))
            clock.now = clock.now.plusMillis(90)
            IgnRouteHttpResponse(200, body())
        }.route(start, end) as IgnWalkingRouteResult.Available
        assertEquals(2510.5, result.distanceMeters, 0.0)
        assertEquals(2510.0, result.estimatedDurationSeconds, 0.0)
        assertEquals(listOf(start, IgnRoutePoint(2.355, 48.850), end), result.geometry)
        assertEquals("2026-12-09", result.resourceVersion)
        assertEquals(clock.now, result.retrievedAt)
        assertEquals("cartes.gouv.fr", result.source.host)
        assertTrue(result.attribution.contains("IGN"))
    }

    @Test
    fun rejectsWrongUnitsProfileCrsAndMalformedOrReversedGeometry() {
        val invalid = listOf(
            body().replace("\"meter\"", "\"kilometer\""),
            body().replace("\"second\"", "\"minute\""),
            body().replace("\"pedestrian\"", "\"car\""),
            body().replace("\"EPSG:4326\"", "\"EPSG:3857\""),
            body().replace("\"duration\":2510", "\"duration\":null"),
            body().replace("\"duration\":2510", "\"duration\":-1"),
            body("[[48.84932,2.337325],[48.85278,2.367842]]"),
            body("[[2.367842,48.85278],[2.337325,48.84932]]"),
            body("[[2.337325,48.84932],[3.0,48.85],[2.367842,48.85278]]"),
            body("[[2.337325,48.84932]]"),
            "not json",
            " ".repeat(512_001)
        )
        invalid.forEach {
            assertEquals(IgnWalkingRouteResult.Unavailable, adapter { _ ->
                IgnRouteHttpResponse(200, it)
            }.route(start, end))
        }
    }

    @Test
    fun disconnectedGraphReturnsGapRatherThanPlannerDuration() {
        val museum = IgnRoutePoint(2.314255, 48.866069)
        val gate = IgnRoutePoint(2.322398, 48.865085)
        val result = adapter {
            IgnRouteHttpResponse(200, body("[[2.313824,48.866092],[2.322385,48.865067]]"))
        }.route(museum, gate) as IgnWalkingRouteResult.EndpointGap
        assertTrue(result.startMeters in 30.0..35.0)
        assertTrue(result.endMeters in 0.0..3.0)

        val farEnd = adapter {
            IgnRouteHttpResponse(200, body("[[2.314255,48.866069],[2.3221,48.865085]]"))
        }.route(museum, gate) as IgnWalkingRouteResult.EndpointGap
        assertEquals(0.0, farEnd.startMeters, 0.0)
        assertTrue(farEnd.endMeters > 10.0)

        val near = adapter {
            IgnRouteHttpResponse(200, body("[[2.314255,48.866039],[2.322385,48.865067]]"))
        }.route(museum, gate)
        assertTrue(near is IgnWalkingRouteResult.Available)
    }

    @Test
    fun neverCallsProviderOutsidePilotOrForIdenticalEndpoints() {
        val never = adapter { error("Unexpected provider request") }
        assertEquals(
            IgnWalkingRouteResult.OutsidePilot,
            never.route(start, IgnRoutePoint(5.37, 43.29))
        )
        assertEquals(IgnWalkingRouteResult.Unavailable, never.route(start, start))
    }

    @Test
    fun honors429RetryAfterAcrossCallsWithoutAutoRetry() {
        val begin = clock.now
        var calls = 0
        val client = adapter {
            calls++
            if (calls == 1) IgnRouteHttpResponse(429, retryAfter = "11")
            else IgnRouteHttpResponse(200, body())
        }
        val until = IgnWalkingRouteResult.Deferred(begin.plusSeconds(11), true)
        assertEquals(until, client.route(start, end))
        clock.now = begin.plusSeconds(10)
        assertEquals(until, client.route(start, end))
        assertEquals(1, calls)
        clock.now = begin.plusSeconds(11)
        assertTrue(client.route(start, end) is IgnWalkingRouteResult.Available)
        assertEquals(2, calls)
        assertEquals(IgnWalkingRouteResult.Deferred(clock.now.plusMillis(200), false), client.route(start, end))
    }

    @Test
    fun handlesHttpDateAndFallbackCooldown() {
        val at = clock.now
        val httpDate = adapter {
            IgnRouteHttpResponse(429, retryAfter = "Wed, 9 Dec 2026 15:00:12 GMT")
        }
        assertEquals(IgnWalkingRouteResult.Deferred(at.plusSeconds(12), true), httpDate.route(start, end))
        val malformed = adapter { IgnRouteHttpResponse(429, retryAfter = "?") }
        assertEquals(IgnWalkingRouteResult.Deferred(at.plusSeconds(5), true), malformed.route(start, end))
    }

    @Test
    fun unavailableProviderAndNetworkNeverYieldAnEstimate() {
        assertEquals(IgnWalkingRouteResult.Unavailable, adapter {
            IgnRouteHttpResponse(503, body())
        }.route(start, end))
        assertEquals(IgnWalkingRouteResult.Unavailable, adapter {
            throw IOException()
        }.route(start, end))
    }

    private fun adapter(get: (URI) -> IgnRouteHttpResponse) =
        IgnWalkingRouteAdapter(clock, IgnRouteRequestGate(), get)

    private fun body(points: String = coordinates) = """
        {"resource":"bdtopo-osrm","resourceVersion":"2026-12-09","profile":"pedestrian",
         "crs":"EPSG:4326","distanceUnit":"meter","timeUnit":"second","distance":2510.5,"duration":2510,
         "geometry":{"type":"LineString","coordinates":$points}}
    """.trimIndent()

    private class MutableClock(var now: Instant) : Clock() {
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }
}
