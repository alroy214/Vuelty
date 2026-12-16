package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TripBackupCodecTest {
    private val date = LocalDate.of(2026, 12, 15)
    private val night = TravelInterval(
        TravelEndpoint.resolve(date.atTime(23, 0), ZoneId.of("Europe/Paris")),
        TravelEndpoint.resolve(date.plusDays(1).atTime(3, 0), ZoneId.of("Europe/Athens")),
    )
    private val event = BackupEventV1(0, "ערב en tránsito", date, LocalTime.of(23, 0), LocalTime.of(3, 0), Category.TRANSIT, night)
    private val fixture = TripBackupV1("נסיעת בדיקה", "Paris, Αθήνα", date, date.plusDays(1), listOf(event))

    @Test fun roundTripsUnicodeAndMixedZoneOvernightWithoutInventingMissingTime() {
        val draft = event.copy(fileId = 1, end = null, timing = null)
        val backup = fixture.copy(events = listOf(event, draft))
        assertEquals(backup, TripBackupCodec.decode(TripBackupCodec.encode(backup).inputStream()))
    }

    @Test fun rejectsInvalidSchemaVersionsPayloadsAndBounds() {
        val encoded = TripBackupCodec.encode(fixture)
        val badVersion = encoded.copyOf().apply { this[16] = 2 }
        for (bytes in listOf(badVersion, encoded.copyOf(encoded.size - 1), encoded + byteArrayOf(0),
            ByteArray(TripBackupCodec.MAX_BYTES + 1))) {
            assertThrows(Exception::class.java) { TripBackupCodec.decode(bytes.inputStream()) }
        }
    }

    @Test fun rejectsDuplicateIdsAndTimingThatDoesNotMatchTheStoredClock() {
        assertThrows(IllegalArgumentException::class.java) { TripBackupCodec.encode(fixture.copy(events = listOf(event, event))) }
        assertThrows(IllegalArgumentException::class.java) {
            TripBackupCodec.encode(fixture.copy(events = listOf(event.copy(start = LocalTime.NOON))))
        }
    }
}
