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
internal val nantesGardenZone: ZoneId = ZoneId.of("Europe/Paris")
private val reviewedWeek = LocalDate.of(2026, 12, 12)..LocalDate.of(2026, 12, 18)
private val weekdays = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
private val hourPattern = Regex("[0-9]{2}:[0-9]{2}")
private val spaces = Regex("\\s+")
private const val REVIEWED_NOTE = "Fermeture exceptionnelle les 24 et 31 décembre à 17h"

internal data class NantesGardenHours(val opensAt: LocalTime, val closesAt: LocalTime)

internal fun isNantesGardenDateReviewed(day: LocalDate): Boolean = day in reviewedWeek

/** One corroborated public week, no extrapolation across the prose holiday exceptions. */
internal fun parseNantesGardenHours(json: String, day: LocalDate): NantesGardenHours? {
    if (!isNantesGardenDateReviewed(day) || json.length > 16_384) return null
    return runCatching {
        val result = JSONObject(json)
        if (result.opt("total_count") != 7) return null
        val rows = result.getJSONArray("results")
        if (rows.length() != 7) return null
        val parsed = mutableMapOf<DayOfWeek, NantesGardenHours>()
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            fun value(key: String) = row.opt(key) as? String
            if (value("id_lieu") != "E1016" || value("id_obj") != "1016" ||
                value("nom_complet") != "Jardin des Plantes" || value("categorie") != "Parc" ||
                value("periode") != "Basse saison" || value("type_horaire") != "Ouverture normale" ||
                value("h24") != "Non" || value("rdv") != "Non" ||
                !row.has("jour_exception") || !row.isNull("jour_exception") ||
                !row.has("info_complementaire_periode") || !row.isNull("info_complementaire_periode") ||
                value("info_complementaire")?.trim()?.replace(spaces, " ") != REVIEWED_NOTE
            ) return null
            if (value("datedebut") != "2026-11-01" || value("datefin") != "2027-03-14") return null
            val weekday = weekdays.indexOf(value("jour") ?: return null)
            if (weekday < 0) return null
            val open = value("heuredebut")?.takeIf(hourPattern::matches)?.let(LocalTime::parse) ?: return null
            val close = value("heurefin")?.takeIf(hourPattern::matches)?.let(LocalTime::parse) ?: return null
            // The municipal venue page independently corroborates these exact ordinary hours.
            if (open != LocalTime.of(8, 30) || close != LocalTime.of(18, 0)) return null
            if (parsed.put(DayOfWeek.of(weekday + 1), NantesGardenHours(open, close)) != null) return null
        }
        parsed[day.dayOfWeek]
    }.getOrNull()
}
