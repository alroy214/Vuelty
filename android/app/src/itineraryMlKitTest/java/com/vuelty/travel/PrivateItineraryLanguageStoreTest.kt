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
}
