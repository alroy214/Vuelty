package com.vuelty.travel

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTravelGuideTest {
    @Test fun destinationSearchUsesCityOnlyAndRequiresExplicitPageSelection() {
        val hitUris = mutableListOf<URI>()
        val guide = OnlineTravelGuide { uri ->
            hitUris += uri
            """{"pages":[
              {"title":"Tel Aviv/Jaffa","key":"Tel_Aviv/Jaffa","description":"district in Israel"},
              {"title":"Invalid","key":"../wrong"}]}"""
        }
        val page = guide.search("Tel Aviv, Israel").single()
        assertEquals("Tel Aviv/Jaffa", page.title)
        assertEquals("en.wikivoyage.org", hitUris.single().host)
        assertEquals("q=Tel Aviv&limit=5", URLDecoder.decode(hitUris.single().rawQuery, "UTF-8"))
        assertEquals("https://en.wikivoyage.org/wiki/Tel_Aviv/Jaffa", page.source.toString())
    }

    @Test fun guideShowsRealNamedListingsByKindAndDoesNotEvaluateMarkup() {
        val wiki = """
            * {{see | name=Clock Tower | url=https://example.com}}
            * {{do
            | name = Local Market
            | content = Details}}
            * {{do | name=Clock Tower}}
            * {{see | name=[[Unknown]]}}
            * {{sleep | name=Harbour Hotel | price=100}}
        """.trimIndent()
        assertEquals(listOf("Clock Tower", "Local Market"), parseGuidePlaces(wiki, TravelGuideKind.Activities))
        assertEquals(listOf("Harbour Hotel"), parseGuidePlaces(wiki, TravelGuideKind.Lodging))
        assertTrue(parseGuidePlaces("No listings here", TravelGuideKind.Activities).isEmpty())
    }

    @Test fun districtAlternativesAreOnlyCanonicalSubpagesInTheExistingResults() {
        val city = TravelGuidePage("Barcelona", null, "Barcelona")
        val district = TravelGuidePage("Ciutat Vella", null, "Barcelona/Ciutat_Vella")
        val unrelated = TravelGuidePage("Barcelona Province", null, "Barcelona_Province/Barcelona")
        val misleading = TravelGuidePage("Barcelona/Old Town", null, "Lisbon/Alfama")
        val airport = TravelGuidePage("Barcelona/Airport", "international airport", "Barcelona/Airport")
        val nested = TravelGuidePage("Barcelona/Ciutat Vella/Hostels", null, "Barcelona/Ciutat_Vella/Hostels")
        val pages = listOf(city, unrelated, district, misleading, airport, nested, district)
        assertEquals(listOf(district), districtGuideAlternatives(city, pages))
        assertTrue(districtGuideAlternatives(district, pages).isEmpty())
        assertTrue(districtGuideAlternatives(city, pages, savedCity = "Kyoto").isEmpty())
        assertEquals(listOf(district), districtGuideAlternatives(city, pages, savedCity = " barcelona "))
        assertTrue(districtGuideAlternatives(city, listOf(unrelated, misleading)).isEmpty())
    }

    @Test fun automaticGuideSuggestionRequiresTheSavedCityAndExcludesAnAirport() {
        assertTrue(matchesSavedActivityGuide(TravelGuidePage("Kyoto", null, "Kyoto"), "Kyoto, Japan"))
        assertTrue(matchesSavedActivityGuide(TravelGuidePage("Kyoto/Higashiyama", "ward of Kyoto",
            "Kyoto/Higashiyama"), "Kyoto, Japan"))
        assertFalse(matchesSavedActivityGuide(TravelGuidePage("Osaka", null, "Osaka"), "Kyoto, Japan"))
        assertFalse(matchesSavedActivityGuide(TravelGuidePage("Kyoto Airport", "airport",
            "Kyoto/Airport"), "Kyoto, Japan"))
    }

    @Test(expected = java.io.IOException::class)
    fun responseMustMatchTheSelectedPage() {
        OnlineTravelGuide { """{"parse":{"title":"Another City","wikitext":""}}""" }
            .places(TravelGuidePage("Tel Aviv", null, "Tel_Aviv"), TravelGuideKind.Activities)
    }
}
