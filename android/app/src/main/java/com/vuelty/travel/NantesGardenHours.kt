package com.vuelty.travel

import java.net.URI
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject

internal val nantesGardenPublishedSource = URI.create("https://metropole.nantes.fr/lieu/jardin-des-plantes")
internal val nantesGardenDataset = URI.create(
    "https://data.nantesmetropole.fr/api/explore/v2.1/catalog/datasets/" +
        "244400404_horaires-equipements-publics-nantes-metropole/records" +
        "?where=nom_complet%20%3D%20%22Jardin%20des%20Plantes%22&limit=10"
)
internal val nantesMoatPublishedSource = URI.create("https://metropole.nantes.fr/lieu/jardin-des-douves-du-chateau")
internal val nantesMoatDataset = URI.create(
    "https://data.nantesmetropole.fr/api/explore/v2.1/catalog/datasets/" +
        "244400404_horaires-equipements-publics-nantes-metropole/records" +
        "?where=nom_complet%20%3D%20%22Jardin%20des%20douves%20du%20Ch%C3%A2teau%22&limit=20"
)
internal val nantesGardenZone: ZoneId = ZoneId.of("Europe/Paris")
private val weekdays = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
private val hourPattern = Regex("[0-9]{2}:[0-9]{2}")
private val spaces = Regex("\\s+")

internal data class NantesGardenHours(val opensAt: LocalTime, val closesAt: LocalTime)

private data class NantesHoursSpec(
    val reviewedDates: ClosedRange<LocalDate>,
    val id: String,
    val name: String,
    val seasonStart: String,
    val seasonEnd: String,
    val hours: NantesGardenHours,
    val note: String,
)

private val botanicalGarden = NantesHoursSpec(
    LocalDate.of(2026, 12, 12)..LocalDate.of(2026, 12, 18), "1016", "Jardin des Plantes",
    "2026-11-01", "2027-03-14", NantesGardenHours(LocalTime.of(8, 30), LocalTime.of(18, 0)),
    "Fermeture exceptionnelle les 24 et 31 décembre à 17h",
)

private val moatGarden = NantesHoursSpec(
    LocalDate.of(2026, 12, 12)..LocalDate.of(2026, 12, 15), "4576", "Jardin des douves du Château",
    "2026-09-01", "2027-06-30", NantesGardenHours(LocalTime.of(8, 0), LocalTime.of(19, 0)),
    "Ouverture tous les jours de 8h à 19h. Du 1er juillet au 31 août : tous les jours de 8h à 20h",
)

internal fun isNantesGardenDateReviewed(day: LocalDate): Boolean = day in botanicalGarden.reviewedDates
internal fun isNantesMoatDateReviewed(day: LocalDate): Boolean = day in moatGarden.reviewedDates

internal fun parseNantesGardenHours(json: String, day: LocalDate): NantesGardenHours? =
    parseNantesHours(json, day, botanicalGarden)

internal fun parseNantesMoatHours(json: String, day: LocalDate): NantesGardenHours? =
    parseNantesHours(json, day, moatGarden)

/** Only independently corroborated public dates, no extrapolation from seasonal prose. */
private fun parseNantesHours(json: String, day: LocalDate, spec: NantesHoursSpec): NantesGardenHours? {
    if (day !in spec.reviewedDates || json.length > 16_384) return null
    return runCatching {
        val result = JSONObject(json)
        if (result.opt("total_count") != 7) return null
        val rows = result.getJSONArray("results")
        if (rows.length() != 7) return null
        val parsed = mutableMapOf<DayOfWeek, NantesGardenHours>()
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            fun value(key: String) = row.opt(key) as? String
            if (value("id_lieu") != "E${spec.id}" || value("id_obj") != spec.id ||
                value("nom_complet") != spec.name || value("categorie") != "Parc" ||
                value("periode") != "Basse saison" || value("type_horaire") != "Ouverture normale" ||
                value("h24") != "Non" || value("rdv") != "Non" ||
                !row.has("jour_exception") || !row.isNull("jour_exception") ||
                !row.has("info_complementaire_periode") || !row.isNull("info_complementaire_periode") ||
                value("info_complementaire")?.trim()?.replace(spaces, " ") != spec.note
            ) return null
            if (value("datedebut") != spec.seasonStart || value("datefin") != spec.seasonEnd) return null
            val weekday = weekdays.indexOf(value("jour") ?: return null)
            if (weekday < 0) return null
            val open = value("heuredebut")?.takeIf(hourPattern::matches)?.let(LocalTime::parse) ?: return null
            val close = value("heurefin")?.takeIf(hourPattern::matches)?.let(LocalTime::parse) ?: return null
            // The municipal venue page independently corroborates these exact ordinary hours.
            if (open != spec.hours.opensAt || close != spec.hours.closesAt) return null
            if (parsed.put(DayOfWeek.of(weekday + 1), NantesGardenHours(open, close)) != null) return null
        }
        parsed[day.dayOfWeek]
    }.getOrNull()
}
