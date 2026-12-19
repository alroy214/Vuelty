package com.vuelty.travel

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun resolveIcsExportTiming(event: Event, timing: TravelIntervalStorage.Read, confirmedZone: ZoneId?): TravelInterval? =
    when (timing) {
        is TravelIntervalStorage.Read.Resolved -> timing.interval
        TravelIntervalStorage.Read.Invalid -> null
        TravelIntervalStorage.Read.Legacy -> {
            val end = event.end
            if (confirmedZone == null || end == null || end <= event.start) null
            else runCatching {
                TravelInterval(
                    TravelEndpoint.resolve(event.date.atTime(event.start), confirmedZone),
                    TravelEndpoint.resolve(event.date.atTime(end), confirmedZone),
                )
            }.getOrNull()
        }
    }

internal fun resolveOvernightIcsExportTiming(
    marker: PlannedOvernightRead.Explicit,
    zones: Map<java.time.LocalDate, ZoneId>,
): TravelInterval? {
    val startZone = zones[marker.start.toLocalDate()] ?: return null
    val endZone = zones[marker.endExclusive.toLocalDate()] ?: return null
    return runCatching {
        TravelInterval(TravelEndpoint.resolve(marker.start, startZone),
            TravelEndpoint.resolve(marker.endExclusive, endZone))
    }.getOrNull()
}

internal data class IcsExportEvent(val id: String, val title: String, val interval: TravelInterval?)
internal data class TripIcsDraft(val bytes: ByteArray, val included: Int, val skipped: Int)

internal object TripIcsExport {
    private val utc = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

    fun render(tripId: String, events: List<IcsExportEvent>, now: Instant): TripIcsDraft {
        val lines = mutableListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Vuelty//Trip calendar//EN",
            "CALSCALE:GREGORIAN")
        var count = 0
        for (event in events) {
            val interval = event.interval ?: continue
            val start = utc.format(interval.start.instant)
            val end = utc.format(interval.end.instant)
            if (start.length != 16 || end.length != 16 || start >= end) continue
            lines += listOf("BEGIN:VEVENT", "UID:" + uid(tripId, event.id), "DTSTAMP:" + utc.format(now),
                "DTSTART:" + start, "DTEND:" + end, "SUMMARY:" + escape(event.title), "END:VEVENT")
            count++
        }
        lines += "END:VCALENDAR"
        return TripIcsDraft(lines.joinToString("\r\n", postfix = "\r\n", transform = ::fold).toByteArray(UTF_8),
            count, events.size - count)
    }

    private fun uid(tripId: String, eventId: String): String {
        val key = "${tripId.length}:$tripId$eventId"
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray(UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) } + "@vuelty.local"
    }

    private fun escape(raw: String): String = buildString {
        for (character in raw.replace("\r\n", "\n").replace('\r', '\n')) {
            when (character) {
                '\n' -> append("\\n")
                '\\', ',', ';' -> append('\\').append(character)
                else -> if (!character.isISOControl()) append(character) else append(' ')
            }
        }
    }

    /** RFC 5545 folded content lines are bounded in UTF-8 octets, not characters. */
    private fun fold(line: String): String = buildString {
        var width = 0
        var index = 0
        while (index < line.length) {
            val code = line.codePointAt(index)
            val token = String(Character.toChars(code))
            val size = token.toByteArray(UTF_8).size
            if (width + size > 75) {
                append("\r\n ")
                width = 1
            }
            append(token)
            width += size
            index += Character.charCount(code)
        }
    }
}
