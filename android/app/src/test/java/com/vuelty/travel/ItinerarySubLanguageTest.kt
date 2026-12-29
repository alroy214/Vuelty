package com.vuelty.travel

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ItinerarySubLanguageTest {
    private val he = ItineraryLanguage.HEBREW
    private val en = ItineraryLanguage.ENGLISH
    private val es = ItineraryLanguage.SPANISH
    private val id = ItineraryTextId("fixture-event", "title", 0)
    private fun key(revision: Long = 1, digest: String = "a".repeat(64), trip: String = "fixture-trip") =
        ItinerarySourceKey(trip, revision, digest)
    private fun source(key: ItinerarySourceKey = key()) = ItineraryLanguageSource(key, en,
        listOf(ItineraryTextPart.ReviewedProse(id, "Walk near ")))
    private class FixtureTranslator : ApprovedLocalItineraryTranslator {
        var calls = 0
        var enabled = true
        var onTranslate: () -> Unit = {}
        var response = mapOf(ItineraryTextId("fixture-event", "title", 0) to "Pasear cerca de ")
        override fun eligible(target: ItineraryLanguage) = enabled
        override suspend fun translate(target: ItineraryLanguage, reviewedProse: Map<ItineraryTextId, String>): Map<ItineraryTextId, String> {
            calls++
            assertEquals(setOf(ItineraryTextId("fixture-event", "title", 0)), reviewedProse.keys)
            assertEquals(listOf("Walk near "), reviewedProse.values.toList())
            onTranslate()
            return response
        }
    }
    @Test fun uiLocaleChangeOnlySuggestsAndDoesNotSelectOrTranslate() {
        val translator = FixtureTranslator()
        val controller = ItineraryLanguageController(InMemoryItineraryTranslationCache(), translator)
        assertEquals(ItineraryLanguageOffer(null, he, ItineraryLanguageState.ORIGINAL), controller.offer(source(), null, "he-IL"))
        assertEquals(ItineraryLanguageOffer(es, he, ItineraryLanguageState.CREATE), controller.offer(source(), es, "he-IL"))
        assertEquals(null, controller.current(source(), null))
        assertEquals(0, translator.calls)
        assertEquals("תת־שפה", itineraryLanguageLabels("he-IL").title)
        assertEquals("Idioma secundario", itineraryLanguageLabels("es-ES").title)
    }
    @Test fun noProviderOrNothingReviewedFailsClosed() = runBlocking {
        val controller = ItineraryLanguageController(InMemoryItineraryTranslationCache())
        assertEquals(ItineraryLanguageState.UNAVAILABLE, controller.offer(source(), es, "he").state)
        assertEquals(ItineraryLanguageResult.Unavailable, controller.createOrRefreshOnTap(source(), es) { key() })
        val empty = source().copy(fragments = emptyList())
        assertEquals(ItineraryLanguageResult.NoReviewedProse, controller.createOrRefreshOnTap(empty, es) { key() })
        assertEquals(ItineraryLanguageResult.Original, controller.createOrRefreshOnTap(source(), null) { key() })
        assertEquals(ItineraryLanguageResult.Original, controller.createOrRefreshOnTap(source(), en) { key() })
    }
    @Test fun explicitCreateCachesOnlyProseAndKeepsProtectedLiteralsExact() = runBlocking {
        val translator = FixtureTranslator()
        val controller = ItineraryLanguageController(InMemoryItineraryTranslationCache(), translator)
        val s = source()
        val literal = ItineraryTextPart.Literal("Synthetic Place | 23:45+02:00 | EUR 12.50 | https://example.invalid/t | CONFIRMED | #086E66")
        val parts = s.fragments + literal
        val created = controller.createOrRefreshOnTap(s, es) { s.identity } as ItineraryLanguageResult.Ready
        assertEquals("Pasear cerca de " + literal.text, created.value.render(parts, s.identity))
        assertEquals("Walk near " + literal.text, created.value.render(parts, key(2)))
        assertEquals(ItineraryLanguageState.READY, controller.offer(s, es, "he").state)
        assertEquals(created, controller.createOrRefreshOnTap(s, es) { s.identity })
        assertEquals(1, translator.calls)
        assertEquals(setOf(id), created.value.prose.keys)
        assertEquals(null, controller.current(s, he))
    }
    @Test fun newerRevisionAndSameRevisionDifferentDigestAreStaleButNeverAutoRefresh() = runBlocking {
        val translator = FixtureTranslator()
        val controller = ItineraryLanguageController(InMemoryItineraryTranslationCache(), translator)
        controller.createOrRefreshOnTap(source(), es) { key() }
        for (changed in listOf(source(key(2)), source(key(digest = "b".repeat(64))))) {
            assertEquals(ItineraryLanguageState.STALE, controller.offer(changed, es, "en").state)
            assertNull(controller.current(changed, es))
        }
        assertEquals(ItineraryLanguageState.CREATE, controller.offer(source(key(trip = "another-trip")), es, "en").state)
        assertEquals(1, translator.calls)
        assertTrue(controller.createOrRefreshOnTap(source(key(2)), es) { key(2) } is ItineraryLanguageResult.Ready)
        assertEquals(2, translator.calls)
    }
    @Test fun revisionRacesAndRevokedProviderNeverCache() = runBlocking {
        val translator = FixtureTranslator()
        val cache = InMemoryItineraryTranslationCache()
        val controller = ItineraryLanguageController(cache, translator)
        assertEquals(ItineraryLanguageResult.SourceChanged, controller.createOrRefreshOnTap(source(), es) { key(2) })
        assertEquals(0, translator.calls)
        var latest = key()
        translator.onTranslate = { latest = key(2) }
        assertEquals(ItineraryLanguageResult.SourceChanged, controller.createOrRefreshOnTap(source(), es) { latest })
        assertNull(controller.current(source(), es))
        latest = key()
        translator.onTranslate = { translator.enabled = false }
        assertEquals(ItineraryLanguageResult.Unavailable, controller.createOrRefreshOnTap(source(), es) { latest })
        assertNull(controller.current(source(), es))
    }
    @Test fun partialExtraBlankOrOversizedResultNeverBecomesAView() = runBlocking {
        val translator = FixtureTranslator()
        val controller = ItineraryLanguageController(InMemoryItineraryTranslationCache(), translator)
        for (wrong in listOf(emptyMap(), mapOf(id to ""), mapOf(id to "x".repeat(16385)),
            mapOf(id to "okay", ItineraryTextId("foreign", "title", 0) to "extra"))) {
            translator.response = wrong
            assertEquals(ItineraryLanguageResult.InvalidResult, controller.createOrRefreshOnTap(source(), es) { key() })
            assertNull(controller.current(source(), es))
        }
    }
}
