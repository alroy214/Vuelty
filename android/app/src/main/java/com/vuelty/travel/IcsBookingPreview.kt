package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

internal const val MAX_ICS_PREVIEW_BYTES = 32 * 1024
private val calendarHeaders = setOf("VERSION", "PRODID", "CALSCALE", "METHOD")
private val eventMetadata = setOf(
    "LOCATION", "DESCRIPTION", "CLASS", "CATEGORIES", "TRANSP", "SEQUENCE", "PRIORITY",
    "CREATED", "LAST-MODIFIED", "ORGANIZER", "ATTENDEE", "CONTACT", "URL", "COMMENT",
)
private val dateTime = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val endpointSyntax = Regex("""(?:;VALUE=DATE-TIME)?(?:;TZID=([A-Za-z0-9_+./-]{1,100}))?""")
private val allowedStartOrEnd = Regex("""[0-9]{8}T[0-9]{6}Z?""")

internal fun readSingleIcsPreview(stream: InputStream): BookingTextFields? {
    val buffer = ByteArrayOutputStream()
    val block = ByteArray(4096)
    while (true) {
        val limit = minOf(block.size, MAX_ICS_PREVIEW_BYTES + 1 - buffer.size())
        val count = stream.read(block, 0, limit)
        if (count < 0) break
        if (count == 0 || buffer.size() + count > MAX_ICS_PREVIEW_BYTES) return null
        buffer.write(block, 0, count)
    }
    return parseSingleIcsPreview(buffer.toByteArray())
}

/** Bounded preview profile based on RFC 5545 §§3.1, 3.2.19, 3.3.5 and 3.6.1, not a full calendar reader. */
internal fun parseSingleIcsPreview(bytes: ByteArray): BookingTextFields? {
    if (bytes.size !in 1..MAX_ICS_PREVIEW_BYTES || bytes.last() != 10.toByte()) return null
    val lines = unfoldUtf8(bytes) ?: return null
    if (lines.size < 8 || !lines.first().equals("BEGIN:VCALENDAR", true) ||
        !lines.last().equals("END:VCALENDAR", true)) return null
    val headers = mutableMapOf<String, String>()
    var insideEvent = false
    var eventComplete = false
    val fields = mutableMapOf<String, Pair<String, String>>()
    for (line in lines.subList(1, lines.lastIndex)) {
        if (line.equals("BEGIN:VEVENT", true)) {
            if (insideEvent || eventComplete) return null
            insideEvent = true
            continue
        }
        if (line.equals("END:VEVENT", true)) {
            if (!insideEvent || eventComplete) return null
            insideEvent = false
            eventComplete = true
            continue
        }
        val separator = line.indexOf(':')
        if (separator <= 0 || separator == line.lastIndex) return null
        val key = line.substring(0, separator)
        val name = key.substringBefore(';').uppercase(Locale.ROOT)
        val parameters = key.drop(name.length)
        val value = line.substring(separator + 1)
        if (insideEvent) {
            when (name) {
                "SUMMARY", "UID", "DTSTAMP", "DTSTART", "DTEND", "STATUS" ->
                    if (fields.put(name, parameters to value) != null) return null
                in eventMetadata -> Unit // Never exposed, copied, dereferenced or interpreted.
                else -> return null // Includes recurrence, custom components, attachments, and unknown semantics.
            }
        } else {
            if (eventComplete || parameters.isNotEmpty() || name !in calendarHeaders ||
                headers.put(name, value) != null) return null
        }
    }
    if (!eventComplete || headers["VERSION"] != "2.0" || headers["PRODID"].isNullOrBlank() ||
        headers["CALSCALE"]?.equals("GREGORIAN", true) == false ||
        headers["METHOD"]?.equals("PUBLISH", true) == false) return null
    val uid = fields["UID"] ?: return null
    val stamp = fields["DTSTAMP"] ?: return null
    if (uid.first.isNotEmpty() || uid.second.isBlank() || stamp.first.isNotEmpty() || !stamp.second.endsWith('Z') ||
        parseIcsEndpoint(stamp) == null) return null
    fields["STATUS"]?.let { (parameters, value) ->
        if (parameters.isNotEmpty() || value.uppercase(Locale.ROOT) !in setOf("TENTATIVE", "CONFIRMED")) return null
    }
    val summary = fields["SUMMARY"] ?: return null
    if (summary.first.isNotEmpty()) return null
    val title = unescapeIcsTitle(summary.second) ?: return null
    val start = parseIcsEndpoint(fields["DTSTART"] ?: return null) ?: return null
    val end = parseIcsEndpoint(fields["DTEND"] ?: return null) ?: return null
    if (start.zone != end.zone || start.localTime.toLocalDate() != end.localTime.toLocalDate() ||
        start.localTime >= end.localTime || start.instant >= end.instant ||
        start.localTime.second != 0 || end.localTime.second != 0) return null
    return BookingTextFields(title, start.localTime.toLocalDate().toString(),
        start.localTime.format(clock), end.localTime.format(clock), start.zone.id)
}

private fun parseIcsEndpoint(property: Pair<String, String>): TravelEndpoint? {
    val zoneName = endpointSyntax.matchEntire(property.first)?.groupValues?.get(1) ?: return null
    val value = property.second
    if (!allowedStartOrEnd.matches(value)) return null
    val zone = if (value.endsWith('Z') && zoneName.isEmpty()) ZoneId.of("UTC") else {
        if (value.endsWith('Z') || '/' !in zoneName || zoneName !in ZoneId.getAvailableZoneIds()) return null
        ZoneId.of(zoneName)
    }
    val local = try {
        LocalDateTime.parse(value.removeSuffix("Z"), dateTime)
    } catch (_: DateTimeParseException) {
        return null
    }
    val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
    return TravelEndpoint.resolve(local, zone, offset)
}

private fun unescapeIcsTitle(value: String): String? = buildString {
    var i = 0
    while (i < value.length) {
        val char = value[i++]
        if (char == '\\') {
            if (i >= value.length || value[i] !in "\\;,") return null
            append(value[i++])
        } else {
            if (char.isISOControl() || char == ',' || char == ';') return null
            append(char)
        }
    }
}.trim().takeIf { it.length in 1..MAX_BOOKING_TITLE_LENGTH }

/** Unfold bytes before strict UTF-8 decoding, including folds inside a multibyte sequence. */
private fun unfoldUtf8(source: ByteArray): List<String>? {
    val result = ByteArrayOutputStream()
    var pos = 0
    while (pos < source.size) {
        val byte = source[pos++].toInt()
        if (byte == 13 && (pos >= source.size || source[pos++].toInt() != 10)) return null
        if (byte == 13 || byte == 10) {
            if (pos < source.size && source[pos].toInt() in listOf(9, 32)) pos++
            else result.write(10)
        } else {
            result.write(byte)
        }
    }
    val decoded = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(result.toByteArray())).toString()
    } catch (_: CharacterCodingException) {
        return null
    }
    return decoded.split('\n').dropLast(1).takeIf { lines ->
        lines.all { line -> line.length in 1..4096 && line.none { it.isISOControl() && it != '\t' } }
    }
}
