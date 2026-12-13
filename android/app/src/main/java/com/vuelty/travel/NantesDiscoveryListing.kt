package com.vuelty.travel

import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal data class NantesDiscoveryListing(
    val title: String,
    val listing: PublicDiscoveryListing,
)

/** Decode only the fixed city feed's evidence; it never confirms organizer or capacity. */
internal object NantesDiscoveryFeed {
    const val attribution = "Nantes Métropole • Agenda des événements (Licence Ouverte)"
    private const val endpoint =
        "https://data.nantesmetropole.fr/api/explore/v2.1/catalog/datasets/244400404_agenda-evenements-nantes-metropole_v3/records"
    private const val resultLimit = 3
    private const val responseLimit = 32_768
    private val occurrencePattern = Regex("[0-9]{1,12}_[0-9]{1,6}")
    private val localClock = Regex("[0-9]{2}:[0-9]{2}")
    private val zone = ZoneId.of("Europe/Paris")

    fun request(occurrenceId: String, date: LocalDate): URI {
        require(occurrencePattern.matches(occurrenceId) && date.year in 1900..9999)
        val filter = "date=date'$date' AND ville='Nantes' AND id_agenda_in='$occurrenceId'"
        val fields = "id_agenda_in,nom,date,ville,lieu,heure_debut,heure_fin,annule,complet,reporte,date_report"
        return URI("$endpoint?where=${URLEncoder.encode(filter, "UTF-8")}&select=$fields&limit=$resultLimit")
    }

    /**
     * The caller supplies the independent source's already-reviewed venue binding.
     * Raw API URLs, coordinates and descriptive markup never enter this data model.
     */
    fun parse(
        body: String,
        key: DiscoveryOccurrenceKey,
        expectedListingVenue: String,
        observedAt: Instant,
    ): NantesDiscoveryListing? {
        if (body.length > responseLimit || key.zone != zone || !occurrencePattern.matches(key.occurrenceId)) return null
        if (key.venueId.isBlank() || expectedListingVenue.isBlank()) return null
        val row = try {
            val tokener = JSONTokener(body)
            val page = tokener.nextValue() as? JSONObject ?: return null
            if (tokener.nextClean().code != 0 || page.opt("total_count") != 1) return null
            val rows = page.optJSONArray("results") ?: return null
            if (rows.length() != 1) return null
            rows.optJSONObject(0) ?: return null
        } catch (_: JSONException) {
            return null
        }
        if (row.opt("id_agenda_in") != key.occurrenceId || row.opt("date") != key.localDate.toString() ||
            row.opt("ville") != "Nantes" || row.opt("lieu") != expectedListingVenue
        ) return null
        if (listOf("annule", "complet", "reporte").any { row.opt(it) != "non" } ||
            !row.has("date_report") || !row.isNull("date_report")
        ) return null
        val start = clock(row.opt("heure_debut")) ?: return null
        val end = clock(row.opt("heure_fin")) ?: return null
        // The feed publishes 00:00 and/or 23:59 for some undated or open-ended entries.
        if (start == LocalTime.MIDNIGHT || end == LocalTime.of(23, 59) || start >= end) return null
        val title = (row.opt("nom") as? String)?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= 200 && it.none { c -> c.isISOControl() || c == '<' || c == '>' }
        } ?: return null
        return NantesDiscoveryListing(
            title,
            PublicDiscoveryListing(key, observedAt, start, end, DiscoveryListingStatus.Scheduled),
        )
    }

    private fun clock(value: Any?): LocalTime? = (value as? String)?.takeIf(localClock::matches)
        ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
}
