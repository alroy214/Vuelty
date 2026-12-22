package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripIcsExportTest {
    private val stamp = Instant.parse("2026-12-15T05:00:00Z")

    @Test fun unicodeEscapesAndFoldsByBytesWhileKeepingAnOvernightCrossZoneInterval() {
        val interval = TravelInterval(
            TravelEndpoint.resolve(LocalDateTime.parse("2026-12-15T23:00"), ZoneId.of("Europe/Paris")),
            TravelEndpoint.resolve(LocalDateTime.parse("2026-12-16T03:00"), ZoneId.of("Europe/Athens")),
        )
        val title = "לילה".repeat(20) + ", estación; \\ línea\r\nLOCATION:injected"
        val draft = TripIcsExport.render("trip", listOf(IcsExportEvent("1", title, interval), IcsExportEvent("2", "skip me", null)), stamp)
        val file = draft.bytes.toString(Charsets.UTF_8)
        val unfolded = file.replace("\r\n ", "")
        assertEquals(1, draft.included)
        assertEquals(1, draft.skipped)
        assertTrue(file.split("\r\n").all { it.toByteArray().size <= 75 })
        assertTrue(unfolded.contains("DTSTART:20261215T220000Z\r\nDTEND:20261216T010000Z"))
        assertTrue(unfolded.contains("SUMMARY:" + "לילה".repeat(20) + "\\, estación\\; \\\\ línea\\nLOCATION:injected"))
        assertFalse(unfolded.contains("\r\nLOCATION:"))
        assertFalse(unfolded.contains("skip me"))
    }

    @Test fun absentZoneAndAmbiguousOrInvalidTimingAreNotGuessed() {
        val event = Event(title = "Draft", date = LocalDate.of(2026, 10, 25), start = LocalTime.of(2, 30),
            end = LocalTime.of(3, 30), category = Category.OTHER)
        val paris = ZoneId.of("Europe/Paris")
        val legacy = TravelIntervalStorage.Read.Legacy
        assertNull(resolveIcsExportTiming(event, legacy, null))
        assertNull(resolveIcsExportTiming(event, legacy, paris))
        val known = event.copy(start = LocalTime.of(3, 0))
        assertNull(resolveIcsExportTiming(known, TravelIntervalStorage.Read.Invalid, paris))
        assertEquals(Instant.parse("2026-10-25T02:00:00Z"), resolveIcsExportTiming(known, legacy, paris)?.start?.instant)
        assertNull(resolveIcsExportTiming(known.copy(end = null), legacy, paris))
    }

    @Test fun eventIdentityIsStableAcrossRenamesButScopedToEachTrip() {
        val t = TravelEndpoint.resolve(LocalDateTime.parse("2026-12-15T10:00"), ZoneId.of("UTC"))
        val interval = TravelInterval(t, t.copy(localTime = t.localTime.plusHours(1)))
        fun uid(trip: String, title: String): String =
            TripIcsExport.render(trip, listOf(IcsExportEvent("same", title, interval)), stamp).bytes
                .toString(Charsets.UTF_8).replace("\r\n ", "").lineSequence().single { it.startsWith("UID:") }
        assertEquals(uid("first", "Original"), uid("first", "Renamed"))
        assertNotEquals(uid("first", "Original"), uid("second", "Original"))
    }
}
