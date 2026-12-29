package com.vuelty.travel

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MlKitItineraryTranslatorTest {
    private val en = ItineraryLanguage.ENGLISH
    private val he = ItineraryLanguage.HEBREW
    private val es = ItineraryLanguage.SPANISH
    private val id = ItineraryTextId("fixture-event", "title", 0)
    private val key = ItinerarySourceKey("fixture-trip", 1, "a".repeat(64))
    private val input = mapOf(id to "A reviewed phrase")
    private val source = ItineraryLanguageSource(key, en, listOf(ItineraryTextPart.ReviewedProse(id, input.getValue(id))))
    private class FakeModels : ItineraryOnDeviceModels {
        var starts = 0
        var reads = 0
        var opens = 0
        var closes = 0
        var wifi = true
        var translated = 0
        var afterTranslate: () -> Unit = {}
        var afterDownload: () -> Unit = {}
        val installed = mutableSetOf<ItineraryLanguage>()
        val downloads = mutableListOf<ItineraryLanguage>()
        override fun initializeAfterConsent() { starts++ }
        override fun connectedWifi() = wifi
        override suspend fun downloaded(language: ItineraryLanguage): Boolean { reads++; return language in installed }
        override suspend fun downloadOnWifi(language: ItineraryLanguage) { downloads.add(language); installed.add(language); afterDownload() }
        override fun localSession(source: ItineraryLanguage, target: ItineraryLanguage): ItineraryOnDeviceSession {
            opens++
            return object : ItineraryOnDeviceSession {
                override suspend fun translate(text: String): String { translated++; afterTranslate(); return "Synthetic translated fixture" }
                override fun close() { closes++ }
            }
        }
    }
    private data class Fixture(var owner: String? = "fixture-owner", var consent: ItineraryMlKitConsent? =
        ItineraryMlKitConsent("fixture-owner", ITINERARY_MLKIT_DISCLOSURE_VERSION, true), var current: ItinerarySourceKey)
    private fun fullGate() = ItineraryMlKitPresentationGate(true, true, true, true)
    private fun adapter(f: Fixture, fake: FakeModels, gate: ItineraryMlKitPresentationGate = fullGate(), s: ItineraryLanguageSource = source) =
        MlKitItineraryTranslator("fixture-owner", s, { f.owner }, { f.consent }, { f.current }, gate, fake)
    @Test fun defaultGateOrMissingRevokedConsentNeverInitializeProvider() = runBlocking {
        val f = Fixture(current = key); val fake = FakeModels()
        val disabled = adapter(f, fake, ItineraryMlKitPresentationGate())
        assertFalse(disabled.eligible(es))
        assertEquals(ItineraryMlKitModels.UNAVAILABLE, disabled.prepareModelsOnTap(es, true))
        val ready = adapter(f, fake)
        f.consent = null
        assertFalse(ready.eligible(es))
        f.consent = ItineraryMlKitConsent("fixture-owner", 0, true)
        assertFalse(ready.eligible(es))
        f.consent = ItineraryMlKitConsent("wrong", 1, true)
        assertFalse(ready.eligible(es))
        f.consent = ItineraryMlKitConsent("fixture-owner", 1, false)
        assertFalse(ready.eligible(es))
        assertEquals(0, fake.starts)
    }
    @Test fun pureEligibilityAndModelCheckDoNotDownload() = runBlocking {
        val f = Fixture(current = key); val fake = FakeModels(); val a = adapter(f, fake)
        assertTrue(a.eligible(es)); assertEquals(0, fake.starts)
        assertEquals(ItineraryMlKitModels.DOWNLOAD_REQUIRED, a.prepareModelsOnTap(es))
        assertEquals(1, fake.starts); assertTrue(fake.downloads.isEmpty()); assertEquals(0, fake.opens)
        fake.wifi = false
        assertEquals(ItineraryMlKitModels.WIFI_REQUIRED, a.prepareModelsOnTap(es, true))
        assertTrue(fake.downloads.isEmpty())
        fake.wifi = true
        assertEquals(ItineraryMlKitModels.READY, a.prepareModelsOnTap(es, true))
        assertEquals(listOf(es), fake.downloads)
        assertEquals(ItineraryMlKitModels.READY, a.prepareModelsOnTap(es, true))
        assertEquals(listOf(es), fake.downloads)
    }
    @Test fun nonEnglishPairRequiresOnlyItsMissingModelsAndStopsOnRevoke() = runBlocking {
        val f = Fixture(current = key); val fake = FakeModels(); val a = adapter(f, fake, s = source.copy(originalLanguage = he))
        fake.afterDownload = { f.consent = null }
        assertNotEquals(ItineraryMlKitModels.READY, a.prepareModelsOnTap(es, true))
        assertEquals(listOf(he), fake.downloads)
        assertEquals(0, fake.opens)
    }
    @Test fun exactReviewedInputAndDownloadedModelsRequiredToTranslateOffline() = runBlocking {
        val f = Fixture(current = key); val fake = FakeModels(); val a = adapter(f, fake)
        val cache = InMemoryItineraryTranslationCache(); val controller = ItineraryLanguageController(cache, a)
        assertEquals(ItineraryLanguageResult.Unavailable, controller.createOrRefreshOnTap(source, es) { key })
        assertTrue(fake.downloads.isEmpty()); assertEquals(0, fake.opens)
        fake.installed.add(es); fake.wifi = false
        val invalidInput = runCatching { a.translate(es, mapOf(id to "unreviewed")) }
        assertTrue(invalidInput.isFailure); assertEquals(0, fake.opens)
        val result = controller.createOrRefreshOnTap(source, es) { key }
        assertTrue(result is ItineraryLanguageResult.Ready)
        assertEquals(1, fake.opens); assertEquals(1, fake.closes); assertEquals(1, fake.translated)
        assertTrue(fake.downloads.isEmpty())
    }
    @Test fun ownerAndSourceChangesDuringInferenceNeverCachePartialResultAndCloseSession() = runBlocking {
        val f = Fixture(current = key); val fake = FakeModels(); fake.installed.add(es)
        val cache = InMemoryItineraryTranslationCache(); val a = adapter(f, fake); val c = ItineraryLanguageController(cache, a)
        fake.afterTranslate = { f.owner = "different" }
        assertEquals(ItineraryLanguageResult.Unavailable, c.createOrRefreshOnTap(source, es) { f.current })
        assertEquals(1, fake.closes); assertNull(c.current(source, es))
        f.owner = "fixture-owner"; fake.afterTranslate = { f.current = key.copy(revision = 2) }
        assertEquals(ItineraryLanguageResult.Unavailable, c.createOrRefreshOnTap(source, es) { f.current })
        assertEquals(2, fake.closes); assertNull(c.current(source, es))
    }
    @Test fun unknownSourceLanguageAndUnverifiedBrandingStayOff() {
        val f = Fixture(current = key); val fake = FakeModels()
        assertFalse(adapter(f, fake, s = source.copy(originalLanguage = null)).eligible(es))
        assertFalse(adapter(f, fake, fullGate().copy(officialAdjacentBadgeVerified = false)).eligible(es))
        assertFalse(adapter(f, fake, fullGate().copy(requiredDisclaimerPublished = false)).eligible(es))
        assertFalse(adapter(f, fake).eligible(en))
        assertEquals(0, fake.starts)
    }
}
