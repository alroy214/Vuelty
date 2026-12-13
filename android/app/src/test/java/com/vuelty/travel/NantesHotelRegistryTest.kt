package com.vuelty.travel

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NantesHotelRegistryTest {
    private val today = LocalDate.of(2026, 12, 12)

    @Test fun readsObservedRegistryFields() {
        assertEquals(listOf(NantesHotelListing(
            "HÔTEL IBIS STYLES NANTES CENTRE PLACE GRASLIN", "5 rue du chapeau rouge, 44000 Nantes", 3,
            LocalDate.of(2026, 8, 19),
        )), parseNantesHotelListings(page(row()), today))
    }

    @Test fun rejectsWrongScopeUnknownExtensionInvalidDatesAndUntrustedText() {
        listOf(
            row().put("COMMUNE", "REZÉ"), row().put("CODE POSTAL", "44800"),
            row().put("TYPOLOGIE ÉTABLISSEMENT", "CAMPING"), row().put("CLASSEMENT", "3/5"),
            row().put("DATE DE CLASSEMENT", "2026-12-13"), row().put("DATE DE CLASSEMENT", "2021-12-12"),
            row().put("DATE DE CLASSEMENT", "2026-02-30"), row().put("classement prorogé", true),
            row().put("classement prorogé", "false"), row().put("NOM COMMERCIAL", "Hôtel\u202E faux"),
            row().put("ADRESSE", "5 rue\nOther"),
        ).forEach { assertNull(parseNantesHotelListings(page(it), today)) }
    }

    @Test fun distinguishesEmptyUnavailableAndTruncatedPage() {
        assertEquals(emptyList<NantesHotelListing>(), parseNantesHotelListings(page(), today))
        assertNull(parseNantesHotelListings(page(row(), total = 8), today))
        assertNull(parseNantesHotelListings(page(row(), pageIndex = 2), today))
        assertNull(parseNantesHotelListings(" ".repeat(25_000) + page(row()), today))
        assertNull(parseNantesHotelListings("not json", today))
    }

    @Test fun filtersInvalidRowsAndKeepsNewestOfDuplicateHotel() {
        val older = row().put("DATE DE CLASSEMENT", "2025-09-19").put("CLASSEMENT", "2 étoiles")
        val unrelated = row().put("COMMUNE", "PARIS")
        assertEquals(listOf(3), parseNantesHotelListings(page(older, row(), unrelated), today)?.map { it.stars })
    }

    private fun row() = JSONObject()
        .put("DATE DE CLASSEMENT", "2026-08-19").put("TYPOLOGIE ÉTABLISSEMENT", "HÔTEL DE TOURISME")
        .put("CLASSEMENT", "3 étoiles").put("NOM COMMERCIAL", "HÔTEL IBIS STYLES NANTES CENTRE PLACE GRASLIN")
        .put("ADRESSE", "5 rue du chapeau rouge").put("CODE POSTAL", "44000").put("COMMUNE", "NANTES")
        .put("classement prorogé", false).put("SITE INTERNET", "https://example.invalid/not-returned")

    private fun page(vararg rows: JSONObject, total: Int = rows.size, pageIndex: Int = 1): String = JSONObject()
        .put("data", JSONArray().apply { rows.forEach { put(it) } })
        .put("meta", JSONObject().put("page", pageIndex).put("page_size", 8).put("total", total))
        .toString()
}
