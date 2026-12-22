package com.vuelty.travel

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideBrowserSearchTest {
    @Test fun encodesOnlyTheExplicitCityAndFixedCategoryForBothProviders() {
        for ((city, kind, expected) in listOf(
            Triple("  Málaga  ", TravelGuideKind.Lodging, "Málaga places to stay"),
            Triple("תל  אביב-יפו", TravelGuideKind.Activities, "תל אביב-יפו things to do"),
        )) {
            val links = checkNotNull(guideBrowserSearchLinks(city, kind))
            assertEquals(expected, links.query)
            for ((url, host) in listOf(links.google to "www.google.com", links.reddit to "www.reddit.com")) {
                val uri = URI.create(url)
                assertEquals("https", uri.scheme)
                assertEquals(host, uri.host)
                assertNull(uri.fragment)
                assertEquals(expected, URLDecoder.decode(uri.rawQuery.removePrefix("q="), "UTF-8"))
            }
        }
    }

    @Test fun refusesBlankAddressesContactsPrivateSuffixesAndControls() {
        for (text in listOf("", "12 Rue de Paris", "person@example.test", "Paris, booking note",
            "Paris\nprivate", "Paris&date=2026", "https://example.test", "x".repeat(81))) {
            assertNull(text, guideBrowserSearchLinks(text, TravelGuideKind.Activities))
        }
    }
}
