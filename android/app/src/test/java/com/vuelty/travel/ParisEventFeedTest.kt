package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParisEventFeedTest {
    private val received = Instant.parse("2026-12-09T12:00:00Z")

    @Test fun broadDateRangeDoesNotInventAnOccurrence() {
        val raw = listing("36806", "2026-12-28T20:45:00+02:00_2026-12-28T22:00:00+02:00")
        val page = ParisEventFeed.parse(envelope(raw), day("2026-12-10"), received)
        assertTrue(page.occurrences.isEmpty())
        assertEquals(1, page.returnedRows)
    }

    @Test fun anomalousWinterOffsetIsNotAConfirmedSlot() {
        val raw = listing("36806", "2026-12-28T20:45:00+02:00_2026-12-28T22:00:00+02:00")
        val occurrence = ParisEventFeed.parse(envelope(raw), day("2026-12-28"), received).occurrences.single()
        assertEquals("36806", occurrence.sourceId)
        assertEquals(20, occurrence.rawStart.hour)
        assertTrue(occurrence.timing is ParisEventTiming.NeedsReview)
    }

    @Test fun validOvernightSlotAppearsOnBothLocalDatesButNotAfterEnd() {
        val raw = listing("41", "2026-12-10T23:30:00+01:00_2026-12-11T00:30:00+01:00")
        val onFirstDay = ParisEventFeed.parse(envelope(raw), day("2026-12-10"), received)
        val onNextDay = ParisEventFeed.parse(envelope(raw), day("2026-12-11"), received)
        assertEquals(onFirstDay.occurrences, onNextDay.occurrences)
        val time = onFirstDay.occurrences.single().timing as ParisEventTiming.Confirmed
        assertEquals(Instant.parse("2026-12-10T22:30:00Z"), time.window.start)
        assertTrue(ParisEventFeed.parse(envelope(raw), day("2026-12-12"), received).occurrences.isEmpty())
    }

    @Test fun dropsMalformedRowsAndDuplicates() {
        val wire = "2026-12-10T11:00:00+01:00_2026-12-10T12:00:00+01:00"
        val valid = listing("1", "invalid;$wire;$wire")
        val noCoords = listing("2", wire, lat = 0.0, lon = 0.0)
        val invalidLink = listing("3", wire, url = "https://www.paris.fr@untrusted.example/event")
        val outside = listing("4", wire, city = "Not Paris")
        val page = ParisEventFeed.parse(envelope(valid, noCoords, invalidLink, outside), day("2026-12-10"), received)
        assertEquals(4, page.returnedRows)
        assertEquals(listOf("1"), page.occurrences.map { it.sourceId })
    }

    @Test fun fetchUsesBoundedPublicQueryAndKeepsRetrievalTime() {
        lateinit var requested: URI
        val feed = ParisEventFeed(now = { received }, get = { requested = it; envelope() })
        val page = feed.fetch(day("2026-12-10"), offset = 30)
        assertEquals("opendata.paris.fr", requested.host)
        assertTrue(requested.query.contains("limit=30&offset=30"))
        assertTrue(requested.query.contains("date'2026-12-09'"))
        assertFalse(requested.query.contains("token="))
        assertEquals(received, page.retrievedAt)
    }

    @Test fun weekReadsOnePageAndOnlyUsesFutureSameDayReliableWindows() {
        val date = day("2026-12-10")
        var requests = 0
        val feed = ParisEventFeed(now = { received }, get = { uri ->
            requests += 1
            assertEquals("opendata.paris.fr", uri.host)
            assertTrue(uri.query.contains("date'2026-12-17'"))
            assertTrue(uri.query.contains("limit=30"))
            envelope(
                listing("yes", "2026-12-10T12:00:00+01:00_2026-12-10T13:30:00+01:00"),
                listing("offset", "2026-12-10T12:00:00+02:00_2026-12-10T13:30:00+02:00"),
                listing("overnight", "2026-12-10T23:00:00+01:00_2026-12-11T01:00:00+01:00"),
                listing("all-day", "2026-12-10T08:00:00+01:00_2026-12-10T18:00:00+01:00"),
                listing("outside", "2026-12-19T08:00:00+01:00_2026-12-19T10:00:00+01:00"),
            )
        })
        val results = feed.fetchWeek(date, date.plusDays(6))
        assertEquals(1, requests)
        assertEquals(4, results.size)
        assertEquals(listOf("yes"), results.filter { parisWeekCandidateWindow(it, date, received) != null }.map { it.sourceId })
        assertTrue(results.none { parisWeekCandidateWindow(it, date, received.plusSeconds(172800)) != null })
    }

    @Test fun crowdedLateWeekPageRequestsOneNarrowerEarlyPage() {
        val date = day("2026-12-10")
        val requests = mutableListOf<URI>()
        val late = listing("late", "2026-12-16T10:00:00+01:00_2026-12-16T11:00:00+01:00")
        val early = listing("early", "2026-12-11T10:00:00+01:00_2026-12-11T11:00:00+01:00")
        val feed = ParisEventFeed(now = { received }, get = { uri ->
            requests += uri
            when (requests.size) {
                1 -> """{"total_count":40,"results":[$late]}"""
                2 -> envelope(early, late)
                else -> error("Exceeded two pages")
            }
        })
        val results = feed.fetchWeek(date, date.plusDays(6))
        assertEquals(listOf(ParisEventFeed.weekRequest(date, date.plusDays(6)),
            ParisEventFeed.earlyWeekRequest(date, date.plusDays(3))), requests)
        assertTrue(requests.last().query.contains("date_start+<+date'2026-12-14'"))
        assertEquals(listOf("late", "early"), results.map { it.sourceId })
    }

    @Test fun failedEarlyLookupKeepsLateWeekResults() {
        val date = day("2026-12-10")
        var requests = 0
        val late = listing("late", "2026-12-16T10:00:00+01:00_2026-12-16T11:00:00+01:00")
        val feed = ParisEventFeed(now = { received }, get = {
            if (++requests == 1) """{"total_count":40,"results":[$late]}""" else throw IOException("Unavailable")
        })
        assertEquals(listOf("late"), feed.fetchWeek(date, date.plusDays(6)).map { it.sourceId })
        assertEquals(2, requests)
    }

    @Test(expected = IOException::class)
    fun invalidResponseDoesNotLookLikeNoEvents() {
        ParisEventFeed(now = { received }, get = { "{}" }).fetch(day("2026-12-10"))
    }

    private fun day(value: String) = LocalDate.parse(value)
    private fun envelope(vararg rows: String) =
        """{"total_count":${rows.size},"results":[${rows.joinToString()}]}"""

    private fun listing(
        id: String,
        wire: String,
        lat: Double = 48.85,
        lon: Double = 2.35,
        url: String = "https://www.paris.fr/evenements/event-$id",
        city: String = "Paris"
    ) = """{"id":"$id","title":"Event $id","url":"$url","address_city":"$city",
            "lat_lon":{"lat":$lat,"lon":$lon},"occurrences":"$wire",
            "date_start":"2026-12-01","date_end":"2026-12-31"}"""
}
