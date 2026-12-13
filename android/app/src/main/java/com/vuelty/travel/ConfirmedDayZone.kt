package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64

/** A user's explicit local-day setting. Never infer it from a trip title, booking or device. */
internal object ConfirmedDayZone {
    private val knownZones = ZoneId.getAvailableZoneIds()

    fun parse(id: String): ZoneId? {
        // Accept a named tzdb region or UTC; do not accept offsets or abbreviated guesses.
        if (id.length > 128 || (id != "UTC" && '/' !in id) || id !in knownZones) return null
        return ZoneId.of(id)
    }

    fun tripPrefix(tripId: String): String = "confirmed-day-zone:v1:" +
        Base64.getUrlEncoder().withoutPadding().encodeToString(tripId.encodeToByteArray()) + ":"

    fun key(tripId: String, date: LocalDate): String = tripPrefix(tripId) + date
}
