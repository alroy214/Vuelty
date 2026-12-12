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
                ?: return nantesDiagnostic("organizer-parse")
            prepareNantesSelectedDayDiscovery(scope, destination, listing, listingAt,
                NantesCastleOrganizer.listingVenue, publisher, checkedAt)
                ?: nantesDiagnostic("listing-or-qualification")
        } catch (error: IOException) {
            nantesDiagnostic("transport:" + error.javaClass.simpleName)
            null
        } catch (_: SecurityException) {
            nantesDiagnostic("network-permission")
            null
        }
    }
}

internal val LocalNantesPreviewRuntime = staticCompositionLocalOf { NantesPreviewRuntime() }

// QA branch only: never emit URLs, payloads, trip identifiers, or exception messages.
private fun nantesDiagnostic(reason: String): Nothing? {
    android.util.Log.i("VueltyLiveNantes", reason)
    return null
}

private fun readNantesPage(uri: URI, limit: Int, type: String): String? {
    if (uri !in setOf(cityListing, eventPage, hoursPage)) return null
    val stage = when (uri) {
        cityListing -> "city"
        eventPage -> "event"
        else -> "hours"
    }
    android.util.Log.i("VueltyLiveNantes", "begin:" + stage)
    val connection = uri.toURL().openConnection() as? HttpsURLConnection ?: return null
    return try {
        connection.connectTimeout = 4_000
        connection.readTimeout = 4_000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Accept", type)
        connection.setRequestProperty("Accept-Encoding", "identity")
        val status = connection.responseCode
        if (status != 200) return nantesDiagnostic(stage + ":http:" + status)
        if (!connection.contentType.orEmpty().substringBefore(';').trim().equals(type, ignoreCase = true)) {
            return nantesDiagnostic(stage + ":media-type")
        }
        if (connection.contentLength > limit) return nantesDiagnostic(stage + ":content-length")
        connection.inputStream.use { stream ->
            val result = ByteArrayOutputStream()
            val chunk = ByteArray(4096)
            val deadline = System.nanoTime() + 8_000_000_000L
            while (true) {
                if (System.nanoTime() >= deadline) return nantesDiagnostic(stage + ":deadline")
                val count = stream.read(chunk)
                if (count < 0) break
                if (result.size() + count > limit) return nantesDiagnostic(stage + ":byte-limit")
                result.write(chunk, 0, count)
            }
            android.util.Log.i("VueltyLiveNantes", stage + ":body-read")
            result.toString("UTF-8")
        }
    } finally {
        connection.disconnect()
    }
}
