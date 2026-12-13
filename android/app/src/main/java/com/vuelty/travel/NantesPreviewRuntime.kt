package com.vuelty.travel

import androidx.compose.runtime.staticCompositionLocalOf
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

private val nantesKey = DiscoveryOccurrenceKey(
    "3316523_19", NantesCastleOrganizer.venueId, LocalDate.of(2026, 12, 13), ZoneId.of("Europe/Paris"),
)
private val cityListing = NantesDiscoveryFeed.request(nantesKey.occurrenceId, nantesKey.localDate)
private val eventPage = URI.create(NantesCastleOrganizer.eventUrl)
private val hoursPage = URI.create(NantesCastleOrganizer.hoursUrl)

internal class NantesPreviewRuntime(
    val now: () -> Instant = Instant::now,
    private val read: (URI, Int, String) -> String? = ::readNantesPage,
) {
    fun readGardenHours(day: LocalDate): NantesGardenHours? =
        if (isNantesGardenDateReviewed(day)) {
            readPublishedHours(nantesGardenDataset) { parseNantesGardenHours(it, day) }
        } else null

    fun readMoatGardenHours(day: LocalDate): NantesGardenHours? =
        if (isNantesMoatDateReviewed(day)) {
            readPublishedHours(nantesMoatDataset) { parseNantesMoatHours(it, day) }
        } else null

    /** Reuse one official response per source during a single explicit week request. */
    fun forSingleWeekCheck(): NantesPreviewRuntime {
        val responses = mutableMapOf<URI, String?>()
        return NantesPreviewRuntime(now) { uri, limit, type ->
            if (uri !in responses) {
                responses[uri] = try { read(uri, limit, type) } catch (_: IOException) { null }
                    catch (_: SecurityException) { null }
            }
            responses[uri]
        }
    }

    private fun readPublishedHours(uri: URI, parse: (String) -> NantesGardenHours?): NantesGardenHours? = try {
        read(uri, 16_384, "application/json")?.let(parse)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun canCheck(scope: DayPreviewContext?, destination: String): Boolean {
        if (scope == null || !destination.trim().equals("Nantes, France", ignoreCase = true) ||
            scope.date != nantesKey.localDate || scope.zone != nantesKey.zone
        ) return false
        return now() < nantesKey.localDate.atTime(LocalTime.of(18, 0)).atZone(nantesKey.zone).toInstant()
    }

    fun check(scope: DayPreviewContext, destination: String): SelectedDayDiscoveryInput? {
        if (!canCheck(scope, destination)) return null
        return try {
            val listing = read(cityListing, 32_768, "application/json") ?: return null
            val listingAt = now()
            val event = read(eventPage, 120_000, "text/html") ?: return null
            val eventAt = now()
            val hours = read(hoursPage, 120_000, "text/html") ?: return null
            val checkedAt = now()
            val publisher = NantesCastleOrganizer.parse(nantesKey, event, eventAt, hours, checkedAt, checkedAt)
                ?: return null
            prepareNantesSelectedDayDiscovery(scope, destination, listing, listingAt,
                NantesCastleOrganizer.listingVenue, publisher, checkedAt)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

internal val LocalNantesPreviewRuntime = staticCompositionLocalOf { NantesPreviewRuntime() }

private fun readNantesPage(uri: URI, limit: Int, type: String): String? {
    if (uri !in setOf(cityListing, eventPage, hoursPage, nantesGardenDataset, nantesMoatDataset)) return null
    val connection = uri.toURL().openConnection() as? HttpsURLConnection ?: return null
    return try {
        connection.connectTimeout = 4_000
        connection.readTimeout = 4_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Accept", type)
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (connection.responseCode != 200 ||
            !connection.contentType.orEmpty().substringBefore(';').trim().equals(type, ignoreCase = true) ||
            connection.contentLength > limit
        ) return null
        connection.inputStream.use { stream ->
            val result = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            val deadline = System.nanoTime() + 8_000_000_000L
            while (true) {
                if (System.nanoTime() >= deadline) return null
                val count = stream.read(chunk)
                if (count < 0) break
                if (result.size() + count > limit) return null
                result.write(chunk, 0, count)
            }
            result.toString("UTF-8")
        }
    } finally {
        connection.disconnect()
    }
}
