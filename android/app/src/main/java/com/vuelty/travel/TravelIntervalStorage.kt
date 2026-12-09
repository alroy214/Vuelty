package com.vuelty.travel

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Nullable storage format: null represents a legacy event with no recorded zone.
 * A bad non-null value must not be treated as a legacy event or guessed into the device zone.
 */
internal object TravelIntervalStorage {
    private const val FORMAT_VERSION = "1"
    private const val FIELD_COUNT = 7
    private const val MAX_RECORD_LENGTH = 256

    sealed interface Read {
        data object Legacy : Read
        data object Invalid : Read
        data class Resolved(val interval: TravelInterval) : Read
    }

    fun encode(interval: TravelInterval): String {
        fun TravelEndpoint.fields() = listOf(localTime.toString(), zone.id, offset.id)
        return (listOf(FORMAT_VERSION) + interval.start.fields() + interval.end.fields())
            .joinToString("|")
    }

    fun decode(value: String?): Read {
        if (value == null) return Read.Legacy
        if (value.length > MAX_RECORD_LENGTH) return Read.Invalid
        val parts = value.split('|', limit = FIELD_COUNT + 1)
        if (parts.size != FIELD_COUNT || parts.first() != FORMAT_VERSION) return Read.Invalid
        return try {
            Read.Resolved(TravelInterval(endpoint(parts, 1), endpoint(parts, 4)))
        } catch (_: DateTimeException) {
            Read.Invalid
        } catch (_: IllegalArgumentException) {
            Read.Invalid
        }
    }

    private fun endpoint(parts: List<String>, start: Int) = TravelEndpoint.resolve(
        localTime = LocalDateTime.parse(parts[start]),
        zone = ZoneId.of(parts[start + 1]),
        offset = ZoneOffset.of(parts[start + 2])
    )
}
