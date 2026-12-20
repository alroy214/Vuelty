package com.vuelty.travel

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideBrowserSearchTest {
    @Test fun encodesOnlyTheCityAndStableCategoryForEachProvider() {
        val lodging = checkNotNull(guideBrowserSearchLinks("Málaga, España", TravelGuideKind.Lodging))
        val activities = checkNotNull(guideBrowserSearchLinks("תל אביב-יפו, ישראל", TravelGuideKind.Activities))
        for ((links, expected) in listOf(
            lodging to "Málaga places to stay",
            activities to "תל אביב-יפו things to do",
        )) {
            for ((url, host) in listOf(links.google to "www.google.com", links.reddit to "www.reddit.com")) {
                val uri = URI.create(url)
                assertEquals("https", uri.scheme)
                assertEquals(host, uri.host)
                assertNull(uri.fragment)
                assertTrue(uri.rawQuery.startsWith("q="))
                assertEquals(expected, URLDecoder.decode(uri.rawQuery.removePrefix("q="), "UTF-8"))
                assertTrue(uri.rawQuery.contains("%"))
            }
        }
    }

    @Test fun excludesPrivateSuffixAndRejectsNonPlaceInput() {
        val link = checkNotNull(guideBrowserSearchLinks("Dublin, booking #42", TravelGuideKind.Lodging))
        assertEquals("q=Dublin%20places%20to%20stay", URI.create(link.google).rawQuery)
        for (value in listOf("", "12 Rue de Paris", "someone@example.test", "Paris\nprivate", "Paris&date=2026")) {
            assertNull(guideBrowserSearchLinks(value, TravelGuideKind.Activities))
        }
    }
}
