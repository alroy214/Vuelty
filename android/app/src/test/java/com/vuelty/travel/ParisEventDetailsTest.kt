package com.vuelty.travel

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class ParisEventDetailsTest {
    private val start = OffsetDateTime.parse("2026-12-19T19:30:00+02:00")
    private val end = OffsetDateTime.parse("2026-12-19T21:00:00+02:00")
    private val url = "https://www.paris.fr/evenements/event-1234"
    private val event = ParisEventOccurrence("1234", "Event", URI(url), 48.86, 2.35, start, end,
        ParisEventTiming.NeedsReview(start, end))
    private val html = """<script type="application/ld+json">[{
        "@context":"https://schema.org","@type":"Event","url":"$url",
        "eventStatus":"https://schema.org/EventScheduled",
        "location":{"address":{"addressLocality":"Paris"}},
        "startDate":"2026-12-19T19:30:00+01:00","endDate":"2026-12-19T21:00:00+01:00"
    }]</script>"""

    @Test fun cityPageConfirmsLocalClockInsteadOfMovingTheEventAnHour() {
        val checked = corroborateParisEventTiming(event, html)
        val confirmed = checked?.timing as ParisEventTiming.Confirmed
        assertEquals(Instant.parse("2026-12-19T18:30:00Z"), confirmed.window.start)
        assertEquals(Instant.parse("2026-12-19T20:00:00Z"), confirmed.window.endExclusive)
        assertEquals(start, checked.rawStart)
    }

    @Test fun missingConflictingCanceledAndAmbiguousEvidenceCannotSchedule() {
        for (body in listOf("", html + html, html.replace("EventScheduled", "EventCancelled"),
            html.replace("19:30", "19:00"), html.replace("+01:00", "+02:00"),
            html.replace(url, "$url?other"), html.replace("Paris", "Other city"),
        )) assertNull(body, corroborateParisEventTiming(event, body))
    }

    @Test fun unrelatedCanceledOrUntrustedLinksAreNotFetched() {
        val now = Instant.parse("2026-12-18T10:00:00Z")
        val date = LocalDate.parse("2026-12-19")
        assertTrue(parisReviewCanCheckDetails(event, date, now))
        assertFalse(parisReviewCanCheckDetails(event, date.minusDays(1), now))
        assertFalse(parisReviewCanCheckDetails(event, date, now.plusSeconds(172_800)))
        assertNull(verifiedParisEventUri(event.copy(link = URI("$url#redirect"))))
        assertNull(verifiedParisEventUri(event.copy(link = URI("https://www.paris.fr/redirect?q=$url"))))
        assertNull(verifiedParisEventUri(event.copy(sourceId = "123")))
    }
}
