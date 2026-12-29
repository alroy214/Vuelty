package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateItineraryLanguageStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val en = ItineraryLanguage.ENGLISH
    private val es = ItineraryLanguage.SPANISH
    private val he = ItineraryLanguage.HEBREW
    private val day = LocalDate.of(2032, 1, 2)
    private val event = Event("fictional-1", "Lunch", day, LocalTime.NOON, LocalTime.of(13, 0), Category.FOOD)
    private val trip = Trip("fictional-trip", "Fixture trip", "Fixture place", day, day)
    private fun snapshot(entries: List<Event>, revision: Long = 1) = TripTimelineSnapshot(trip, revision,
        entries.map { TripTimelineEntry(it, TravelIntervalStorage.Read.Legacy) })
    @Test fun persistentChoiceIndependentFromUiLanguageAndOtherTrip() {
        val directory = temporary.newFolder(); val first = PrivateItineraryLanguageStore(directory)
        assertEquals(ItineraryTripLanguageChoice(), first.choice(trip.id))
        first.saveChoice(trip.id, ItineraryTripLanguageChoice(en, es))
        val reopened = PrivateItineraryLanguageStore(directory)
        assertEquals(ItineraryTripLanguageChoice(en, es), reopened.choice(trip.id))
        assertEquals(ItineraryTripLanguageChoice(), reopened.choice("another-trip"))
        reopened.saveChoice(trip.id, ItineraryTripLanguageChoice(en, null))
        assertEquals(ItineraryTripLanguageChoice(en, null), first.choice(trip.id))
    }
    @Test fun persistedConsentIsDefaultOffAndBoundToLocalOwner() {
        val directory = temporary.newFolder(); val store = PrivateItineraryLanguageStore(directory)
        assertNull(store.currentOwner()); val owner = store.localOwnerOnOpen()
        assertNull(store.consent(owner))
        store.saveConsent(owner, true)
        val reopened = PrivateItineraryLanguageStore(directory)
        assertEquals(owner, reopened.currentOwner()); assertTrue(reopened.consent(owner)!!.enabled)
        assertNull(reopened.consent("wrong-owner"))
        reopened.saveConsent(owner, false); assertFalse(store.consent(owner)!!.enabled)
    }
    @Test fun exactCacheRestartsButStaleSourceCannotAppearCurrent() {
        val directory = temporary.newFolder(); val store = PrivateItineraryLanguageStore(directory)
        val source = itinerarySourceForSnapshot(snapshot(listOf(event)), en)
        val value = ItineraryTranslation(ItineraryLanguageKey(source.identity, es), mapOf(source.fragments.single().id to "Almuerzo"))
        store.store(value)
        val reopened = PrivateItineraryLanguageStore(directory)
        assertEquals(value, reopened.exact(value.key))
        assertNull(reopened.exact(value.key.copy(target = he)))
        val changed = itinerarySourceForSnapshot(snapshot(listOf(event.copy(location = "Changed fixture"))), en)
        assertNotEquals(source.identity.digest, changed.identity.digest)
        assertNull(reopened.exact(ItineraryLanguageKey(changed.identity, es)))
        assertTrue(reopened.hasEarlier(changed.identity, es))
        val other = changed.identity.copy(tripUid = "different-trip")
        assertFalse(reopened.hasEarlier(other, es))
    }
    @Test fun onlyExactGenericTitleCanTranslateAndAllProtectedFieldsRemainLiteral() {
        val locked = event.copy(id = "fictional-2", locked = true)
        val named = event.copy(id = "fictional-3", title = "Lunch at Fictional Place", location = "Fictional Place", notes = "EUR 42 https://example.invalid")
        val s = itinerarySourceForSnapshot(snapshot(listOf(event, locked, named)), en)
        assertEquals(listOf(ItineraryTextId(event.id, "title", 0)), s.fragments.map { it.id })
        assertTrue(itineraryTitleParts(named, en).single() is ItineraryTextPart.Literal)
        assertTrue(itineraryTitleParts(locked, en).single() is ItineraryTextPart.Literal)
        assertTrue(itinerarySourceForSnapshot(snapshot(listOf(event)), null).fragments.isEmpty())
        val value = ItineraryTranslation(ItineraryLanguageKey(s.identity, es), mapOf(s.fragments.single().id to "Almuerzo"))
        assertEquals("Almuerzo", value.render(itineraryTitleParts(event, en), s.identity))
        assertEquals(named.title, value.render(itineraryTitleParts(named, en), s.identity))
        assertEquals(locked.title, value.render(itineraryTitleParts(locked, en), s.identity))
        assertEquals("Lunch", s.fragments.single().text)
    }
    @Test fun snapshotDigestBindsRevisionLanguageMetadataAndResolvedClock() {
        val baseline = itinerarySourceForSnapshot(snapshot(listOf(event)), en).identity
        assertNotEquals(baseline.digest, itinerarySourceForSnapshot(snapshot(listOf(event), 2), en).identity.digest)
        assertNotEquals(baseline.digest, itinerarySourceForSnapshot(snapshot(listOf(event)), es).identity.digest)
        assertNotEquals(baseline.digest, itinerarySourceForSnapshot(snapshot(listOf(event.copy(category = Category.OTHER))), en).identity.digest)
        val zone = java.time.ZoneId.of("UTC")
        val interval = TravelInterval(TravelEndpoint.resolve(day.atTime(event.start), zone), TravelEndpoint.resolve(day.atTime(event.end!!), zone))
        val resolved = TripTimelineSnapshot(trip, 1, listOf(TripTimelineEntry(event, TravelIntervalStorage.Read.Resolved(interval))))
        assertNotEquals(baseline.digest, itinerarySourceForSnapshot(resolved, en).identity.digest)
    }
    @Test fun legacyHebrewTagsAndModernRegionalTagsRestoreWithoutReset() {
        for (tag in listOf("he", "iw", "he-IL", "iw-IL", "HE_il", "IW_il")) {
            assertEquals(he, ItineraryLanguage.fromTag(tag)); assertEquals("he", ItineraryLanguage.fromTag(tag)!!.tag)
        }
        val directory = temporary.newFolder(); val store = PrivateItineraryLanguageStore(directory)
        store.saveChoice(trip.id, ItineraryTripLanguageChoice(he, en))
        assertEquals(ItineraryTripLanguageChoice(he, en), PrivateItineraryLanguageStore(directory).choice(trip.id))
        store.saveChoice(trip.id, ItineraryTripLanguageChoice(en, he))
        assertEquals(ItineraryTripLanguageChoice(en, he), PrivateItineraryLanguageStore(directory).choice(trip.id))
        val choiceFile = directory.listFiles()!!.single { it.name.startsWith("choice-") }
        java.io.DataOutputStream(choiceFile.outputStream()).use { out ->
            out.writeInt(1); out.writeUTF(trip.id); out.writeUTF("iw-IL"); out.writeUTF("he-IL")
        }
        assertEquals(ItineraryTripLanguageChoice(he, he), PrivateItineraryLanguageStore(directory).choice(trip.id))
        assertEquals("תת־שפה", itineraryLanguageLabels("iw-IL").title)
    }
    @Test fun observedMismatchAndRevocationNeverKeepOrAutoSelectDerivedView() {
        val old = itinerarySourceForSnapshot(snapshot(listOf(event)), en).identity
        val newer = itinerarySourceForSnapshot(snapshot(listOf(event.copy(title = "Dinner")), 2), en).identity
        val id = ItineraryTextId(event.id, "title", 0)
        val previous = ItineraryTranslation(ItineraryLanguageKey(old, es), mapOf(id to "Almuerzo"))
        val current = ItineraryTranslation(ItineraryLanguageKey(newer, es), mapOf(id to "Cena"))
        assertEquals(previous, translationForObservedSnapshot(null, old, previous, true))
        assertEquals(previous, translationForObservedSnapshot(old, old, previous, true))
        assertNull(translationForObservedSnapshot(old, newer, previous, true))
        assertNull(translationForObservedSnapshot(old, newer, current, true))
        assertNull(translationForObservedSnapshot(newer, newer, previous, true))
        assertNull(translationForObservedSnapshot(newer, newer, current, false))
        assertEquals(current, translationForObservedSnapshot(newer, newer, current, true))
    }
    private fun fixtureView(uid: String, prose: Map<ItineraryTextId, String> = mapOf(ItineraryTextId("e", "title", 0) to "Fixture")) =
        ItineraryTranslation(ItineraryLanguageKey(ItinerarySourceKey(uid, 1, "b".repeat(64)), es), prose)
    @Test fun aggregateViewCountAndByteLimitsHoldAcrossTripsAndRestart() {
        val small = temporary.newFolder(); val store = PrivateItineraryLanguageStore(small)
        repeat(15) { store.store(fixtureView("count-fixture-" + it)) }
        assertTrue(small.listFiles()!!.count { it.name.startsWith("view-") } <= PrivateItineraryLanguageStore.MAX_VIEW_COUNT)
        assertNotNull(PrivateItineraryLanguageStore(small).exact(fixtureView("count-fixture-14").key))
        val large = temporary.newFolder(); val volume = PrivateItineraryLanguageStore(large)
        // 48 bounded fragments, about 1.5 MB per synthetic view; no real travel data.
        val prose = (0 until 48).associate { ItineraryTextId("e" + it, "title", 0) to "א".repeat(16000) }
        repeat(9) { volume.store(fixtureView("volume-fixture-" + it, prose)) }
        val views = large.listFiles()!!.filter { it.name.startsWith("view-") }
        assertTrue(views.size <= PrivateItineraryLanguageStore.MAX_VIEW_COUNT)
        assertTrue(views.sumOf { it.length() } <= PrivateItineraryLanguageStore.MAX_VIEW_BYTES)
        assertNotNull(PrivateItineraryLanguageStore(large).exact(fixtureView("volume-fixture-8", prose).key))
    }
    @Test fun deletedTripsPruneOnlyOwnedChoicesAndViewsNotUnknownFilesOrConsent() {
        val directory = temporary.newFolder(); val store = PrivateItineraryLanguageStore(directory)
        val owner = store.localOwnerOnOpen(); store.saveConsent(owner, true)
        val live = fixtureView("live-fixture"); val removed = fixtureView("removed-fixture")
        store.saveChoice(live.key.source.tripUid, ItineraryTripLanguageChoice(he, es))
        store.saveChoice(removed.key.source.tripUid, ItineraryTripLanguageChoice(en, he))
        store.store(live); store.store(removed)
        val unrelated = java.io.File(directory, "view-unrecognized.txt").apply { writeText("do not touch") }
        store.pruneForLiveTrips(setOf(live.key.source.tripUid))
        assertEquals(live, store.exact(live.key)); assertNull(store.exact(removed.key))
        assertEquals(ItineraryTripLanguageChoice(he, es), store.choice(live.key.source.tripUid))
        assertEquals(ItineraryTripLanguageChoice(), store.choice(removed.key.source.tripUid))
        assertEquals("do not touch", unrelated.readText()); assertTrue(store.consent(owner)!!.enabled)
    }
}
