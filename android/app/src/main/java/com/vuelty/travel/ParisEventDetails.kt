package com.vuelty.travel

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

private val eventPath = Regex("/evenements/[a-z0-9-]+")
private val eventId = Regex("[0-9]{1,10}")
private val script = Regex("""(?is)<script\b([^>]*)>(.*?)</script\s*>""")
private val jsonLdType = Regex("""(?i)(?:^|\s)type\s*=\s*(['"])application/ld\+json\1(?:\s|$)""")
private const val maxDetailsChars = 1_500_000

internal fun verifiedParisEventUri(event: ParisEventOccurrence): URI? = event.link.takeIf {
    it.scheme == "https" && it.rawAuthority == "www.paris.fr" && it.rawQuery == null && it.rawFragment == null &&
        eventId.matches(event.sourceId) && eventPath.matches(it.rawPath) && it.rawPath.endsWith("-${event.sourceId}")
}

internal fun parisReviewCanCheckDetails(event: ParisEventOccurrence, date: LocalDate, now: Instant): Boolean {
    val start = event.rawStart.toLocalDateTime()
    val end = event.rawEnd.toLocalDateTime()
    val offsets = parisReviewZone.rules.getValidOffsets(start)
    return start.toLocalDate() == date && end.toLocalDate() == date && offsets.size == 1 &&
        start.toInstant(offsets.single()) > now && Duration.between(start, end) in
        Duration.ofMinutes(15)..Duration.ofHours(4) && verifiedParisEventUri(event) != null
}

internal fun corroborateParisEventTiming(event: ParisEventOccurrence, html: String): ParisEventOccurrence? {
    val uri = verifiedParisEventUri(event) ?: return null
    if (event.timing !is ParisEventTiming.NeedsReview || html.length > maxDetailsChars) return null
    val exact = script.findAll(html)
        .filter { jsonLdType.containsMatchIn(it.groupValues[1]) }
        .flatMap { block ->
            val body = block.groupValues[2].trim()
            when (body.firstOrNull()) {
                '[' -> runCatching { JSONArray(body) }.getOrNull()?.let { a ->
                    (0 until minOf(a.length(), 64)).mapNotNull(a::optJSONObject).asSequence()
                } ?: emptySequence()
                '{' -> listOfNotNull(runCatching { JSONObject(body) }.getOrNull()).asSequence()
                else -> emptySequence()
            }
        }.mapNotNull { record ->
            if (record.optString("@context") != "https://schema.org" || record.optString("@type") != "Event" ||
                record.optString("url") != uri.toString() ||
                record.optJSONObject("location")?.optJSONObject("address")?.optString("addressLocality") != "Paris"
            ) return@mapNotNull null
            val start = parseOffset(record.optString("startDate")) ?: return@mapNotNull null
            val end = parseOffset(record.optString("endDate")) ?: return@mapNotNull null
            if (start.toLocalDateTime() != event.rawStart.toLocalDateTime() ||
                end.toLocalDateTime() != event.rawEnd.toLocalDateTime()
            ) return@mapNotNull null
            Triple(start, end, record.optString("eventStatus"))
        }.take(2).toList().singleOrNull() ?: return null
    val (start, end, status) = exact
    if (status != "https://schema.org/EventScheduled" || !end.isAfter(start) ||
        parisReviewZone.rules.getValidOffsets(start.toLocalDateTime()) != listOf(start.offset) ||
        parisReviewZone.rules.getValidOffsets(end.toLocalDateTime()) != listOf(end.offset)
    ) return null
    return event.copy(timing = ParisEventTiming.Confirmed(ItineraryTimeWindow(start.toInstant(), end.toInstant())))
}

private fun parseOffset(value: String): OffsetDateTime? = runCatching { OffsetDateTime.parse(value) }.getOrNull()

internal fun readParisEventDetails(url: URI): String {
    val connection = url.toURL().openConnection() as HttpURLConnection
    val deadline = System.nanoTime() + 3_000_000_000
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 1_500
        connection.readTimeout = 1_500
        connection.setRequestProperty("Accept", "text/html")
        if (connection.responseCode != 200 ||
            connection.contentType?.substringBefore(';')?.trim()?.lowercase() != "text/html"
        ) throw IOException("Paris event page unavailable")
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val out = StringBuilder()
            val buf = CharArray(8192)
            while (true) {
                if (System.nanoTime() - deadline >= 0) throw IOException("Paris event details timeout")
                val n = reader.read(buf)
                if (n < 0) break
                if (out.length + n > maxDetailsChars) throw IOException("Paris event page too large")
                out.append(buf, 0, n)
            }
            out.toString()
        }
    } finally {
        connection.disconnect()
    }
}
