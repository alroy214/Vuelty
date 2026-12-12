package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NantesGardenHoursTest {
    private val day = LocalDate.of(2026, 12, 13)

    @Test fun acceptsAllSevenReviewedWinterRowsInProviderOrder() {
        assertEquals(NantesGardenHours(LocalTime.of(8, 30), LocalTime.of(18, 0)),
            parseNantesGardenHours(source(), day))
    }

    @Test fun neverAssumesNormalHoursOnUncorroboratedHolidayDates() {
        for (i in listOf(19, 24, 31)) assertNull(parseNantesGardenHours(source(), day.withDayOfMonth(i)))
    }

    @Test fun rejectsNewExceptionNotesDuplicateDaysOrChangedHours() {
        assertNull(parseNantesGardenHours(source { put("info_complementaire", "Fermeture temporaire") }, day))
        assertNull(parseNantesGardenHours(source { put("jour", "lundi") }, day))
        assertNull(parseNantesGardenHours(source { put("heurefin", "17:00") }, day))
        assertNull(parseNantesGardenHours(source { remove("jour_exception") }, day))
    }

    private fun source(adjust: JSONObject.() -> Unit = {}): String {
        val weekdays = listOf("jeudi", "mardi", "dimanche", "mercredi", "samedi", "lundi", "vendredi")
        val rows = JSONArray()
        weekdays.forEachIndexed { index, day ->
            val row = JSONObject()
                .put("id_lieu", "E1016").put("id_obj", "1016")
                .put("nom_complet", "Jardin des Plantes").put("categorie", "Parc")
                .put("periode", "Basse saison").put("jour", day)
                .put("datedebut", "2026-11-01").put("datefin", "2027-03-14")
                .put("heuredebut", "08:30").put("heurefin", "18:00")
                .put("jour_exception", JSONObject.NULL).put("info_complementaire_periode", JSONObject.NULL)
                .put("type_horaire", "Ouverture normale").put("h24", "Non").put("rdv", "Non")
                .put("info_complementaire", "Fermeture exceptionnelle  les 24 et 31 décembre à 17h")
            if (index == 0) row.adjust()
            rows.put(row)
        }
        return JSONObject().put("total_count", 7).put("results", rows).toString()
    }
}
