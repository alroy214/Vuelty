package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NantesCastleOrganizerTest {
    private val now = Instant.parse("2026-12-12T01:30:00Z")
    private val key = DiscoveryOccurrenceKey(
        "3316523_19", NantesCastleOrganizer.venueId, LocalDate.parse("2026-12-13"), ZoneId.of("Europe/Paris"),
    )
    private val event = """
        <link rel="canonical" href="${NantesCastleOrganizer.eventUrl}" />
        <h1 >Grandir comme la rivière</h1>
        <h5 class="collapsible_title" data-id="1060462">Cet événement est programmé aux dates suivantes</h5>
        <div class="collapsible_content" id="cc_1060462">Samedi 12 Décembre 2026<br/>Dimanche 13 Décembre 2026<br/></div>
    """.trimIndent()
    private val hours = """
        <link rel="canonical" href="${NantesCastleOrganizer.hoursUrl}" />
        <h3 class="wp-block-heading" id="horaires">Horaires</h3>
        <p><strong>Intérieurs du château, musée, librairie-boutique et expositions</strong>
          <strong>temporaires</strong><br>10h à 18h, fermé le lundi</p>
        <p><strong>Dernier accès billetterie 30 min avant la fermeture</strong>.</p>
        <p><strong>Fermetures annuelles du site</strong><br>1<sup>er</sup> janvier, 1<sup>er</sup> mai,
          1<sup>er</sup> novembre, 25 décembre</p>
        <h3 class="wp-block-heading" id="acces">Accès</h3>
    """.trimIndent()

    @Test fun confirmsDatedInteriorHoursWithoutAssumingReservationsOrCapacity() {
        val s = requireNotNull(NantesCastleOrganizer.parse(key, event, now.minusSeconds(20), hours, now, now))
        assertEquals(now.minusSeconds(20), s.observedAt)
        assertEquals(LocalTime.of(10, 0), s.doorsOpen)
        assertEquals(LocalTime.of(18, 0), s.visitEndsBy)
        assertEquals(LocalTime.of(17, 30), s.ticketCutoff)
        assertEquals(DiscoveryReservation.NotStated, s.reservation)
    }

    @Test fun acceptsChangingWidgetIdButRejectsUnboundOrDuplicateSchedules() {
        val newer = event.replace("1060462", "3590107")
        assertEquals(LocalTime.of(10, 0), NantesCastleOrganizer.parse(key, newer, now, hours, now, now)?.doorsOpen)
        assertNull(NantesCastleOrganizer.parse(key, newer.replace("cc_3590107", "cc_123"), now, hours, now, now))
        assertNull(NantesCastleOrganizer.parse(key, newer.replace("Cet événement est programmé aux dates suivantes",
            "Événements recommandés"), now, hours, now, now))
        val duplicate = newer.substringAfter("<h1 >Grandir comme la rivière</h1>")
        assertNull(NantesCastleOrganizer.parse(key, newer + duplicate, now, hours, now, now))
    }

    @Test fun refusesChangedPublisherWitnessesAndUnmatchedDate() {
        fun parse(e: String = event, h: String = hours, k: DiscoveryOccurrenceKey = key) =
            NantesCastleOrganizer.parse(k, e, now, h, now, now)
        assertNull(parse(k = key.copy(localDate = key.localDate.plusDays(1))))
        assertNull(parse(e = event.replace("Dimanche 13", "Dimanche 20")))
        assertNull(parse(e = event + event))
        assertNull(parse(h = hours.replace("30 min", "45 min")))
        assertNull(parse(h = hours.replace("</p>", "Fermeture exceptionnelle</p>")))
        assertNull(parse(h = hours.replace(NantesCastleOrganizer.hoursUrl, NantesCastleOrganizer.eventUrl)))
        assertNull(NantesCastleOrganizer.parse(key, event, now.plusSeconds(1), hours, now, now))
    }
}
