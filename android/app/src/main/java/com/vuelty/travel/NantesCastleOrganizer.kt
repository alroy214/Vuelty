package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/** One independently matched public pilot occurrence. No provider calls or UI side effects. */
internal object NantesCastleOrganizer {
    const val eventUrl = "https://www.chateaunantes.fr/evenements/grandir-comme-la-riviere/"
    const val hoursUrl = "https://www.chateaunantes.fr/infos-pratiques/horaires-et-acces/"
    const val venueId = "nantes-castle"
    const val listingVenue = "Château des Ducs de Bretagne"
    private val pilotDay = LocalDate.of(2026, 12, 13)
    private val zone = ZoneId.of("Europe/Paris")

    private val canonical = Regex("""<link rel="canonical" href="([^"]+)"\s*/?>""")
    private val datedList = Regex(
        """<h5 class="collapsible_title" data-id="([0-9]{1,12})">Cet événement est programmé aux dates suivantes</h5>""" +
            """\s*<div class="collapsible_content" id="cc_\1">([^<]{0,100}(?:<br\s*/?>[^<]{0,100}){0,64})</div>"""
    )
    private val title = Regex("""<h1\s*>Grandir comme la rivière</h1>""")
    private val hoursBlock = Regex("""<h3[^>]* id="horaires">Horaires</h3>([\s\S]{1,4500}?)<h3[^>]* id="acces">Accès</h3>""")
    private val tags = Regex("<[^>]{1,256}>")
    private val gaps = Regex("[\\s\\u00A0\\u202F]+")
    private val exceptional = Regex("""exceptionnel|annul[ée]|modifi[ée]|suspendu""")

    fun parse(
        key: DiscoveryOccurrenceKey,
        eventHtml: String,
        eventObservedAt: Instant,
        hoursHtml: String,
        hoursObservedAt: Instant,
        now: Instant,
    ): ConfirmedDiscoverySchedule? {
        if (key != DiscoveryOccurrenceKey("3316523_19", venueId, pilotDay, zone) ||
            eventObservedAt > now || hoursObservedAt > now ||
            eventHtml.length > 120_000 || hoursHtml.length > 120_000 ||
            canonical.findAll(eventHtml).singleOrNull()?.groupValues?.get(1) != eventUrl ||
            canonical.findAll(hoursHtml).singleOrNull()?.groupValues?.get(1) != hoursUrl ||
            title.findAll(eventHtml).count() != 1
        ) return null
        val dates = datedList.findAll(eventHtml).singleOrNull()?.groupValues?.get(2) ?: return null
        if (dates.split(Regex("<br\\s*/?>")).map(::plain).count { it == "dimanche 13 décembre 2026" } != 1) return null
        val hours = hoursBlock.findAll(hoursHtml).singleOrNull()?.groupValues?.get(1)?.let(::plain) ?: return null
        if (!hours.contains("intérieurs du château, musée, librairie-boutique et expositions temporaires 10h à 18h, fermé le lundi") ||
            !hours.contains("dernier accès billetterie 30 min avant la fermeture") ||
            !hours.contains("fermetures annuelles du site 1 er janvier, 1 er mai, 1 er novembre, 25 décembre") ||
            exceptional.containsMatchIn(hours)
        ) return null
        return ConfirmedDiscoverySchedule(
            key, minOf(eventObservedAt, hoursObservedAt), LocalTime.of(10, 0), LocalTime.of(18, 0),
            DiscoveryReservation.NotStated, LocalTime.of(17, 30),
        )
    }

    private fun plain(value: String): String = value.replace(tags, " ").replace("&nbsp;", " ")
        .replace(gaps, " ").trim().lowercase(Locale.FRENCH)
}
