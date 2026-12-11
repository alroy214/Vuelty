package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.text.Normalizer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal val parisReviewZone: ZoneId = ZoneId.of("Europe/Paris")
internal val parisGardenSource = URI("https://www.paris.fr/lieux/jardin-nelson-mandela-1765")
private const val maxPageBytes = 768_000
internal const val parisGardenPlaceId = "paris:jardin-nelson-mandela:paths"
internal const val parisGardenOccurrenceId = "city-garden-paths"

/** Explicit saved destination only. Never infer a city from a substring, zone, or title. */
internal const val parisFranceDestination = "Paris, France"
internal fun isExplicitParisFranceDestination(destination: String): Boolean =
    destination.trim().lowercase(Locale.ROOT) in setOf(parisFranceDestination.lowercase(Locale.ROOT), "paris france")

internal enum class ParisTripEvidenceScope { ELIGIBLE, UNSUPPORTED_DESTINATION, UNSUPPORTED_DAY }

internal fun parisTripEvidenceScope(trip: Trip, date: LocalDate, now: Instant): ParisTripEvidenceScope = when {
    trip.demo || !isExplicitParisFranceDestination(trip.destinations) ->
        ParisTripEvidenceScope.UNSUPPORTED_DESTINATION
    date !in trip.start..trip.end || date != now.atZone(parisReviewZone).toLocalDate() ->
        ParisTripEvidenceScope.UNSUPPORTED_DAY
    else -> ParisTripEvidenceScope.ELIGIBLE
}

internal enum class ParisGardenVisitLength(val minutes: Long) {
    SHORT(15), STANDARD(30), EXTENDED(45);

    val duration: Duration get() = Duration.ofMinutes(minutes)
}

internal data class PublishedParisGardenHours(
    val date: LocalDate,
    val checkedAt: Instant,
    val opening: ItineraryTimeWindow,
)

/** Fixed, user-initiated source. No calendar details are sent, even the selected date. */
internal class OfficialParisGardenHours(
    private val clock: Clock = Clock.systemUTC(),
    private val get: () -> String? = ::readParisGarden,
) {
    fun read(date: LocalDate): PublishedParisGardenHours? {
        if (date != clock.instant().atZone(parisReviewZone).toLocalDate()) return null
        val html = try {
            get() ?: return null
        } catch (_: IOException) {
            return null
        }
        return parseParisGardenHours(html, date, clock.instant())
    }
}

private val htmlParts = Regex(
    """(?is)<!--.*?-->|<(script|style)\b[^>]*>.*?</\1\s*>|<(?:[^"'<>]++|"[^"]*"|'[^']*')*+>"""
)
private val diacritics = Regex("\\p{M}+")
private val dates = Regex("du (\\d{2}/\\d{2}/\\d{4}) au (\\d{2}/\\d{2}/\\d{4})")
private val formatter = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
private val dayNames = "lundi mardi mercredi jeudi vendredi samedi dimanche".split(" ")
private val allDayRows = Regex(dayNames.joinToString(" ") { "$it 24\\s*/\\s*24\\s*h" })
private val partialPlayground = Regex("l['’]aire de jeux des petits sera fermee pour travaux du [^.]{1,50} inclus\\.")
private val closureTerms = Regex("\\b(ferme(?:e|s|es|ture)?|exceptionnel(?:le|lement)?|interdit(?:e|s|es)?|" +
    "restriction|suspendu(?:e|s|es)?|inaccessible|travaux)\\b")

/** Narrow parser: require the titled city page and complete matching dated opening rows. */
internal fun parseParisGardenHours(
    html: String, date: LocalDate, checkedAt: Instant,
): PublishedParisGardenHours? {
    if (html.length !in 1..maxPageBytes || date != checkedAt.atZone(parisReviewZone).toLocalDate()) return null
    val text = Normalizer.normalize(
        htmlParts.replace(html, " ").replace("&nbsp;", " ").replace("&#160;", " ")
            .replace("&rsquo;", "’").replace("&#8217;", "’").replace("&#39;", "'")
            .replace("&eacute;", "é").replace("&agrave;", "à").replace("&egrave;", "è"),
        Normalizer.Form.NFD,
    ).replace(diacritics, "").lowercase(Locale.ROOT)
        .replace(Regex("[\\s\\p{Z}]+"), " ").trim()
    val title = text.indexOf("jardin nelson mandela")
    if (title < 0) return null
    val heading = Regex("\\bhoraires (du \\d{2}/\\d{2}/\\d{4} au \\d{2}/\\d{2}/\\d{4})")
        .findAll(text, title).toList().singleOrNull() ?: return null
    // These terms are only ignored in the precise known partial-playground notice.
    // An ambiguous change or a closure of the garden itself invalidates the evidence.
    val notices = partialPlayground.replace(text.substring(title, heading.range.first), "")
    if (closureTerms.containsMatchIn(notices)) return null
    val section = text.substring(heading.range.first).substringBefore("tableau des horaires des")
        .takeIf { it.length < 6_000 } ?: return null
    val rows = allDayRows.findAll(section).toList()
    if (rows.isEmpty()) return null
    val firstRow = rows.first().range.first
    val periods = try {
        dates.findAll(section.take(firstRow)).map {
            LocalDate.parse(it.groupValues[1], formatter)..LocalDate.parse(it.groupValues[2], formatter)
        }.distinct().toList()
    } catch (_: java.time.format.DateTimeParseException) {
        return null
    }
    if (periods.size != rows.size || periods.size !in 1..12 || periods.any { it.isEmpty() } ||
        periods.count { date in it } != 1 ||
        periods.zipWithNext().any { (before, after) -> before.endInclusive >= after.start }
    ) return null
    val table = section.substring(firstRow)
    if (allDayRows.replace(table, "").isNotBlank()) return null
    val start = date.atStartOfDay(parisReviewZone).toInstant()
    return PublishedParisGardenHours(date, checkedAt, ItineraryTimeWindow(
        start, date.plusDays(1).atStartOfDay(parisReviewZone).toInstant(),
    ))
}

/** Sole explicit input is being at the public garden before and after this path-only visit. */
internal fun parisGardenEvidence(
    source: PublishedParisGardenHours, scope: DayPreviewContext, now: Instant, displayName: String,
    length: ParisGardenVisitLength = ParisGardenVisitLength.STANDARD,
    within: ItineraryTimeWindow? = null,
): ReviewedParisEvidenceBatch? {
    if (scope.date != source.date || scope.zone != parisReviewZone || source.checkedAt > now ||
        Duration.between(source.checkedAt, now) > Duration.ofMinutes(10)
    ) return null
    val readyAfter = maxOf(now, source.opening.start).plusSeconds(359)
        .truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
    val start = if (within == null) readyAfter else maxOf(readyAfter, within.start)
    val end = start.plus(length.duration)
    if (end >= source.opening.endExclusive || (within != null && end > within.endExclusive)) return null
    val window = ItineraryTimeWindow(start, end)
    val evidence = ParisVisitEvidence(
        scope.date, parisGardenOccurrenceId, parisGardenPlaceId, source.opening, source.opening,
        parisGardenSource, source.checkedAt,
    )
    return ReviewedParisEvidenceBatch(
        scope, ProposalAnchor(parisGardenPlaceId, start), ProposalAnchor(parisGardenPlaceId, end), emptyMap(),
        listOf(ReviewedParisVisit(evidence, window, displayName)), emptyList(),
    )
}

private fun readParisGarden(): String? = readOfficialParisVenueHtml(parisGardenSource)

internal fun readOfficialParisVenueHtml(source: URI): String? {
    if (source != parisGardenSource && source != parisMonceauSource && source != parisPalaisRoyalSource) return null
    val connection = source.toURL().openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 7_000
        connection.readTimeout = 7_000
        connection.setRequestProperty("Accept", "text/html")
        if (connection.responseCode != 200 ||
            connection.contentType?.substringBefore(';')?.trim() != "text/html" ||
            connection.contentLength > maxPageBytes
        ) return null
        val body = ByteArrayOutputStream()
        connection.inputStream.use { response ->
            val bytes = ByteArray(8_192)
            while (true) {
                val count = response.read(bytes)
                if (count < 0) break
                if (count + body.size() > maxPageBytes) return null
                body.write(bytes, 0, count)
            }
        }
        body.toString(Charsets.UTF_8.name())
    } finally {
        connection.disconnect()
    }
}
