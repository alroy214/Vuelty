package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConfirmedDayZoneTest {
    @Test
    fun acceptsNamedZonesButNotOffsetsAndAbbreviatedGuesses() {
        assertEquals(ZoneId.of("Europe/Paris"), ConfirmedDayZone.parse("Europe/Paris"))
        assertEquals(ZoneId.of("UTC"), ConfirmedDayZone.parse("UTC"))
        listOf("", "Paris", "+01:00", "GMT+01:00", "CET", "Europe/Paris ", "Europe/Unknown")
            .forEach { assertNull(it, ConfirmedDayZone.parse(it)) }
    }

    @Test
    fun storageKeyIsSplitByExactTripAndCivilDate() {
        val day = LocalDate.parse("2026-12-10")
        assertNotEquals(ConfirmedDayZone.key("one", day), ConfirmedDayZone.key("one", day.plusDays(1)))
        assertNotEquals(ConfirmedDayZone.key("one", day), ConfirmedDayZone.key("one:%_🗺", day))
    }
}
