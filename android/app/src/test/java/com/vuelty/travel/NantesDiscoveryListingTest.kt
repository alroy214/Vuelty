package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NantesDiscoveryListingTest {
    private val checkedAt = Instant.parse("2026-12-12T00:30:00Z")
    private val day = LocalDate.parse("2026-12-13")
    private val key = DiscoveryOccurrenceKey("300001_8", "museum-fixture", day, ZoneId.of("Europe/Paris"))
    private val venue = "Fixture museum"

    private fun row() = JSONObject()
        .put("id_agenda_in", key.occurrenceId).put("date", day.toString())
        .put("ville", "Nantes").put("lieu", venue).put("nom", "A published exhibit")
        .put("heure_debut", "11:00").put("heure_fin", "19:00")
        .put("annule", "non").put("complet", "non").put("reporte", "non")
        .put("date_report", JSONObject.NULL)

    private fun parse(row: JSONObject) = NantesDiscoveryFeed.parse(
        JSONObject().put("total_count", 1).put("results", JSONArray().put(row)).toString(),
        key, venue, checkedAt,
    )

    @Test fun fixedRequestContainsOnlyTypedCityDateAndId() {
        val request = NantesDiscoveryFeed.request(key.occurrenceId, day)
        assertEquals("data.nantesmetropole.fr", request.host)
        assertTrue(request.query.contains("id_agenda_in='${key.occurrenceId}'"))
        assertTrue(request.query.contains("date=date'$day'"))
        assertTrue(runCatching { NantesDiscoveryFeed.request("bad id", day) }.isFailure)
    }

    @Test fun oneScheduledListingRequiresSeparateConfirmedScheduleBeforePresentation() {
        val result = requireNotNull(parse(row()))
        assertEquals("A published exhibit", result.title)
        val publisher = ConfirmedDiscoverySchedule(
            key, checkedAt, LocalTime.of(11, 0), LocalTime.of(18, 45), DiscoveryReservation.Required,
        )
        val view = requireNotNull(
            qualifyDiscoveryOccurrence(result.listing, publisher, day, key.zone, checkedAt, checkedAt),
        )
        assertEquals(Instant.parse("2026-12-13T17:45:00Z"), view.endsAt)
        assertEquals(DiscoveryAvailability.NotVerified, view.availability)
    }

    @Test fun rejectsWrongVenueDateUnknownFlagsAndPlaceholders() {
        for ((field, value) in listOf(
            "lieu" to "Different venue", "date" to "2026-12-14", "ville" to "Rezé",
            "annule" to "oui", "complet" to "oui", "reporte" to JSONObject.NULL,
            "date_report" to "2026-12-14", "heure_debut" to "00:00",
            "heure_fin" to "23:59", "heure_fin" to "99:00", "nom" to "<script>",
        )) assertNull(parse(row().put(field, value)))
        assertNull(parse(row().apply { remove("date_report") }))
    }

    @Test fun rejectsOversizedMalformedAndAmbiguousPages() {
        val rows = JSONArray().put(row()).put(row())
        val duplicate = JSONObject().put("total_count", 2).put("results", rows).toString()
        assertNull(NantesDiscoveryFeed.parse(duplicate, key, venue, checkedAt))
        assertNull(NantesDiscoveryFeed.parse(duplicate + " x", key, venue, checkedAt))
        assertNull(NantesDiscoveryFeed.parse(" ".repeat(32_769), key, venue, checkedAt))
    }
}
