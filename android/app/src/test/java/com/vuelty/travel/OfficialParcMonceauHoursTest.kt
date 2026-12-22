package com.vuelty.travel

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class OfficialParcMonceauHoursTest {
    private val date = LocalDate.of(2026, 12, 11)
    private val now = Instant.parse("2026-12-11T09:00:00Z")

    @Test fun readsTheExactDatedVenueWithAnIndependentReadOnlyAlternative() {
        val hours = parseParcMonceauHours(monceauPage(), date, now)!!
        assertEquals("2026-12-11T06:00:00Z", hours.opening.start.toString())
        assertEquals("2026-12-11T19:00:00Z", hours.opening.endExclusive.toString())
        val selection = DayPreviewContext("trip", 3, date, parisReviewZone)
        val review = monceauEvidence(hours, selection, now, "Parc Monceau")!!
        assertEquals(1, review.visits.size)
        assertTrue(review.walks.isEmpty())
        assertEquals(parisMonceauSource, review.visits.single().evidence.officialSource)
        assertEquals("2026-12-11T09:05:00Z", review.start.at.toString())
        assertNull(monceauEvidence(hours, selection, now.plusSeconds(600), "Parc Monceau"))
    }

    @Test fun rejectsVenueMismatchCurrentExceptionsMismatchedSeasonAndAmbiguousWeekday() {
        val normal = monceauPage()
        assertNull(parseParcMonceauHours(normal.replace("1804", "1765"), date, now))
        assertNull(parseParcMonceauHours(monceauPage(exception = "<p>Parc fermé aujourd’hui</p>"), date, now))
        assertNull(parseParcMonceauHours(monceauPage(winterFriday = "07 h 00 – 20 h 00 et 21 h 00"), date, now))
        assertNull(parseParcMonceauHours(normal.replace("data-index=\"1\"", "data-index=\"0\""), date, now))
        assertNull(parseParcMonceauHours(normal, LocalDate.of(2027, 3, 2), Instant.parse("2027-03-02T09:00:00Z")))
    }

    @Test fun wrongDayNeverFetchesTheSource() {
        val fixedClock = Clock.fixed(now, ZoneOffset.UTC)
        assertNull(OfficialParcMonceauHours(fixedClock) { error("wrong day must not fetch") }.read(date.plusDays(1)))
    }
}
private fun monceauPage(exception: String = "", winterFriday: String = "07&nbsp;h&nbsp;00 – 20&nbsp;h&nbsp;00"): String {
    val dates = listOf("Du 25/10/2026 au 28/02/2027", "Du 01/03/2027 au 27/03/2027")
    val dayNames = "Lundi Mardi Mercredi Jeudi Vendredi Samedi Dimanche".split(" ")
    val rows = dayNames.joinToString("") {
        val hours = if (it == "Vendredi") winterFriday else "07&nbsp;h&nbsp;00 – 20&nbsp;h&nbsp;00"
        """<div class="places--schedules-regular-content-row highlight">
            <div class="places--schedules-regular-content-weekday">$it</div>
            <div class="places--schedules-regular-content-timerange"><ul><li>
            <div class="places--schedules-regular-content-exceptional-sub">$hours<br /></div>
            </li></ul></div></div>"""
    }
    val options = dates.mapIndexed { i, range ->
        """<li role="option" aria-selected="${i == 0}" data-index="$i" data-regular-schedules-target="option" data-action="click->regular-schedules#selectPeriod keydown.enter->regular-schedules#selectPeriod">$range</li>"""
    }.joinToString("")
    return """<link rel="canonical" href="https://www.paris.fr/lieux/parc-monceau-1804">
        <h1 class="title" id="parc-monceau">Parc Monceau</h1>$exception
        <div class="disclosure" id="horaires">
        <div data-regular-schedules-target="mainTitle">${dates.first()}</div><ul>$options</ul>
        <div data-regular-schedules-target="tab" data-index="0">$rows</div>
        <div data-regular-schedules-target="tab" data-index="1">$rows</div>
        <a href="/lieux/parcs-jardins-et-bois/tous-les-horaires">Tableau des horaires</a></div>
        <div class="disclosure" id="sur-place">Partial paths may close.</div>"""
}
