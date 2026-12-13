package com.vuelty.travel

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class OfficialPalaisRoyalHoursTest {
    private val date = LocalDate.of(2026, 12, 11)
    private val checked = Instant.parse("2026-12-11T09:00:00Z")
    private val regular = """{"id":12770,"startDate":"2026-10-01T08:00:00","endDate":"2026-10-01T20:30:00",
        "allDay":false,"rRule":"RRULE:INTERVAL=1;FREQ=DAILY;UNTIL=20270331T203000Z","notes":[],
        "highlightingExceptionalClosure":[],"type":"open","monumentId":103851}"""
    private fun page(vararg rows: String) = """<link rel="canonical" href="https://www.domaine-palais-royal.fr/">
        <div data-type="homepage" class="opening js-opening-hours-widget"
        data-json="[${rows.joinToString(",").replace("\"", "&quot;")}]"></div>"""

    @Test fun exactUniqueFreshRecordUsesParisWallTimeAndOnlyOneStandaloneVisit() {
        val older = regular.replace("12770", "12771").replace("2026-10-01", "2026-09-18")
            .replace("20270331T203000Z", "20260930T203000Z").replace("\"notes\":[]", "\"notes\":{}")
        val hours = parsePalaisRoyalHours(page(older, regular), date, checked)!!
        assertEquals("2026-12-11T07:00:00Z", hours.opening.start.toString())
        assertEquals("2026-12-11T19:30:00Z", hours.opening.endExclusive.toString())
        val context = DayPreviewContext("trip", 3, date, parisReviewZone)
        val batch = palaisRoyalEvidence(hours, context, checked, "Palais-Royal")!!
        assertEquals(1, batch.visits.size)
        assertEquals(parisPalaisRoyalSource, batch.visits.single().evidence.officialSource)
        assertTrue(batch.walks.isEmpty())
        assertNull(palaisRoyalEvidence(hours, context, checked.plusSeconds(600), "Palais-Royal"))
    }

    @Test fun malformedActiveOverrideAndAmbiguousOccurrencesAreRejected() {
        val oneOff = regular.replace("12770", "15770").replace("2026-10-01", "2026-12-11")
            .replace("RRULE:INTERVAL=1;FREQ=DAILY;UNTIL=20270331T203000Z", "")
        assertNull(parsePalaisRoyalHours(page(regular, oneOff), date, checked))
        assertNotNull(parsePalaisRoyalHours(page(oneOff), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular.replace("FREQ=DAILY", "FREQ=WEEKLY")), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular.replace("103851", "103852")), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular.replace("\"notes\":[]", "\"notes\":[\"special\"]")), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular.replace("20270331T203000Z", "20261210T203000Z")), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular).replace("data-type=\"homepage\"", "data-type=\"elsewhere\""), date, checked))
        assertNull(parsePalaisRoyalHours(page(regular, regular), date, checked))
    }

    @Test fun wrongDateDoesNotRequestAnySource() {
        val clock = Clock.fixed(checked, ZoneOffset.UTC)
        assertNull(OfficialPalaisRoyalHours(clock) { error("not permitted") }.read(date.plusDays(1)))
    }
}
