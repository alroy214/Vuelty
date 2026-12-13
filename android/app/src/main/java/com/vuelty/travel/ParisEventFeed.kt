package com.vuelty.travel

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONException
import org.json.JSONObject

internal sealed interface ParisEventTiming {
    data class Confirmed(val window: ItineraryTimeWindow) : ParisEventTiming
    data class NeedsReview(val startReported: OffsetDateTime, val endReported: OffsetDateTime) :
        ParisEventTiming
}

internal data class ParisEventOccurrence(
    val sourceId: String,
    val title: String,
    val link: URI,
    val latitude: Double,
    val longitude: Double,
    val rawStart: OffsetDateTime,
    val rawEnd: OffsetDateTime,
    val timing: ParisEventTiming
)

internal data class ParisEventPage(
    val totalRows: Int,
    val returnedRows: Int,
    val retrievedAt: Instant,
    val occurrences: List<ParisEventOccurrence>
)

internal data class ParisEventFeed(
    private val now: () -> Instant = Instant::now,
    private val get: (URI) -> String = ::readParisPage,
    private val getDetails: (URI) -> String = ::readParisEventDetails
) {
    /** Blocking and bounded; invoke on an IO dispatcher. Sends only a date filter and page offset. */
    @Throws(IOException::class)
    fun fetch(date: LocalDate, offset: Int = 0): ParisEventPage {
        val response = get(request(date, offset))
        return try {
            parse(response, date, now())
        } catch (e: JSONException) {
            throw IOException("Invalid response from the Paris event feed", e)
        }
    }

    /** Up to two bounded pages per explicit ask. A crowded late-week page can hide earlier dates. */
    @Throws(IOException::class)
    fun fetchWeek(first: LocalDate, last: LocalDate): List<ParisEventOccurrence> {
        val primary = readWeek(weekRequest(first, last), first, last)
        val middle = first.plusDays(ChronoUnit.DAYS.between(first, last) / 2)
        val earlyCovered = primary.occurrences.any {
            val day = it.rawStart.toLocalDate()
            day <= middle && (parisWeekCandidateWindow(it, day, primary.retrievedAt) != null ||
                it.timing is ParisEventTiming.NeedsReview && parisReviewCanCheckDetails(it, day, primary.retrievedAt))
        }
        if (last < first.plusDays(3) || primary.totalRows <= primary.returnedRows || earlyCovered) {
            return primary.occurrences
        }
        val early = try {
            readWeek(earlyWeekRequest(first, middle), first, middle)
        } catch (e: IOException) {
            if (primary.occurrences.isEmpty()) throw e
            return primary.occurrences
        }
        return (primary.occurrences + early.occurrences)
            .distinctBy { Triple(it.sourceId, it.rawStart, it.rawEnd) }
    }

    private fun readWeek(uri: URI, first: LocalDate, last: LocalDate): ParisEventPage {
        val response = get(uri)
        val checked = now()
        return try {
            val firstPage = parse(response, first, checked)
            val rest = generateSequence(first.plusDays(1)) { it.plusDays(1) }.takeWhile { it <= last }
                .flatMap { parse(response, it, checked).occurrences.asSequence() }
            firstPage.copy(occurrences = (firstPage.occurrences.asSequence() + rest)
                .distinctBy { Triple(it.sourceId, it.rawStart, it.rawEnd) }.toList())
        } catch (e: JSONException) {
            throw IOException("Invalid response from the Paris event feed", e)
        }
    }

    fun checkedDetails(event: ParisEventOccurrence): String? {
        val uri = verifiedParisEventUri(event) ?: return null
        return try {
            getDetails(uri)
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        val attribution = "Ville de Paris • Que Faire à Paris (ODbL)"
        private val paris = ZoneId.of("Europe/Paris")
        private const val pageSize = 30
        private const val endpoint =
            "https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/que-faire-a-paris-/records"

        fun request(date: LocalDate, offset: Int): URI {
            require(offset in 0..990 && offset % pageSize == 0)
            // Aggregate dates can be UTC or cover gaps. Use a loose filter here;
            // membership is decided from each written local occurrence below.
            val filter = "date_start <= date'${date.plusDays(1)}' AND date_end >= date'${date.minusDays(1)}'"
            val fields = "id,title,url,address_city,lat_lon,occurrences"
            val query = URLEncoder.encode(filter, "UTF-8")
            return URI("$endpoint?where=$query&select=$fields&order_by=id&limit=$pageSize&offset=$offset")
        }

        fun weekRequest(first: LocalDate, last: LocalDate): URI {
            require(last >= first && last <= first.plusDays(6))
            return listingRequest("date_start <= date'${last.plusDays(1)}' AND date_end >= date'$first'")
        }

        fun earlyWeekRequest(first: LocalDate, last: LocalDate): URI {
            require(last >= first && last <= first.plusDays(3))
            // A full boundary day would crowd out the dates this supplementary page is for.
            return listingRequest("date_start < date'${last.plusDays(1)}' AND date_end >= date'$first'")
        }

        private fun listingRequest(filter: String): URI {
            val query = URLEncoder.encode(filter, "UTF-8")
            return URI("$endpoint?where=$query&select=id,title,url,address_city,lat_lon,occurrences" +
                "&order_by=date_start%20DESC,id&limit=$pageSize")
        }

        fun parse(body: String, date: LocalDate, retrievedAt: Instant): ParisEventPage {
            val data = JSONObject(body)
            val total = data.getInt("total_count")
            if (total < 0) throw JSONException("Negative row count")
            val rows = data.getJSONArray("results")
            val occurrences = (0 until rows.length())
                .flatMap { rows.optJSONObject(it)?.occurrencesOn(date).orEmpty() }
                .distinctBy { Triple(it.sourceId, it.rawStart, it.rawEnd) }
                .sortedWith(compareBy({ it.rawStart.toLocalDateTime() }, { it.sourceId }))
            return ParisEventPage(total, rows.length(), retrievedAt, occurrences)
        }

        private fun JSONObject.occurrencesOn(date: LocalDate): List<ParisEventOccurrence> {
            val id = text("id") ?: return emptyList()
            val title = text("title") ?: return emptyList()
            val link = text("url")?.let(::publicParisLink) ?: return emptyList()
            if (!text("address_city").equals("Paris", ignoreCase = true)) return emptyList()
            val point = optJSONObject("lat_lon") ?: return emptyList()
            val lat = point.optDouble("lat")
            val lon = point.optDouble("lon")
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return emptyList()
            return text("occurrences").orEmpty().split(';').mapNotNull { wire ->
                val times = occurrenceOn(wire, date) ?: return@mapNotNull null
                ParisEventOccurrence(
                    id, title, link, lat, lon, times.first, times.second, timing(times.first, times.second)
                )
            }
        }

        private fun occurrenceOn(wire: String, date: LocalDate): Pair<OffsetDateTime, OffsetDateTime>? {
            val parts = wire.trim().split('_', limit = 3)
            if (parts.size != 2) return null
            val start = runCatching { OffsetDateTime.parse(parts[0].trim()) }.getOrNull() ?: return null
            val end = runCatching { OffsetDateTime.parse(parts[1].trim()) }.getOrNull() ?: return null
            if (!end.isAfter(start)) return null
            val localStart = start.toLocalDateTime()
            val localEnd = end.toLocalDateTime()
            if (localStart >= date.plusDays(1).atStartOfDay() || localEnd <= date.atStartOfDay()) return null
            return start to end
        }

        private fun timing(start: OffsetDateTime, end: OffsetDateTime): ParisEventTiming {
            fun agrees(value: OffsetDateTime) = value.offset in paris.rules.getValidOffsets(value.toLocalDateTime())
            // At least one real winter item reports +02 for a canonical Paris wall clock.
            // Keep the raw values for review rather than silently trusting or rewriting them.
            return if (agrees(start) && agrees(end)) {
                ParisEventTiming.Confirmed(ItineraryTimeWindow(start.toInstant(), end.toInstant()))
            } else {
                ParisEventTiming.NeedsReview(start, end)
            }
        }

        private fun JSONObject.text(key: String): String? =
            if (isNull(key)) null else optString(key).trim().takeIf(String::isNotEmpty)

        private fun publicParisLink(value: String): URI? = runCatching { URI(value) }.getOrNull()
            ?.takeIf {
                it.scheme == "https" && it.host in setOf("paris.fr", "www.paris.fr") &&
                    it.userInfo == null && it.port == -1
            }
    }
}

internal fun parisWeekCandidateWindow(event: ParisEventOccurrence, date: LocalDate,
    now: Instant): ItineraryTimeWindow? {
    val timing = (event.timing as? ParisEventTiming.Confirmed)?.window ?: return null
    val start = timing.start.atZone(parisReviewZone)
    val end = timing.endExclusive.atZone(parisReviewZone)
    val duration = Duration.between(timing.start, timing.endExclusive)
    return timing.takeIf {
        timing.start > now && start.toLocalDate() == date && end.toLocalDate() == date &&
            start.second == 0 && end.second == 0 && start.nano == 0 && end.nano == 0 &&
            duration in Duration.ofMinutes(15)..Duration.ofHours(4)
    }
}

private fun readParisPage(url: URI): String {
    val connection = url.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 7_000
        connection.readTimeout = 7_000
        connection.setRequestProperty("Accept", "application/json")
        val code = connection.responseCode
        if (code != 200) throw IOException("Paris event feed returned HTTP $code")
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val output = StringBuilder()
            val buffer = CharArray(8_192)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (output.length + count > 512_000) throw IOException("Paris feed response is too large")
                output.append(buffer, 0, count)
            }
            output.toString()
        }
    } finally {
        connection.disconnect()
    }
}
