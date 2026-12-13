package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal val parisPalaisRoyalSource = URI("https://www.domaine-palais-royal.fr/")
private const val palaisMonumentId = 103851
private const val palaisPlace = "paris:palais-royal-garden:published-ordinary-entry"
private val cmnLocal = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)
private val cmnUtc = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withResolverStyle(ResolverStyle.STRICT)
private val cmnTag = Regex("""(?is)<div\b((?:[^"'<>]++|"[^"]*"|'[^']*')*+)>""")
private val cmnDaily = Regex("""(?:RRULE:)?INTERVAL=1;FREQ=DAILY;UNTIL=(\d{8}T\d{6}Z)""")
private val htmlEntities = Regex("""&(?:quot|apos|amp|lt|gt|#(?:[0-9]{1,7}|[xX][0-9a-fA-F]{1,6}));""")

internal data class PublishedPalaisRoyalHours(val date: LocalDate, val checkedAt: Instant, val opening: ItineraryTimeWindow)

internal class OfficialPalaisRoyalHours(
    private val clock: Clock = Clock.systemUTC(),
    private val get: () -> String? = { readOfficialParisVenueHtml(parisPalaisRoyalSource) },
) {
    fun read(date: LocalDate): PublishedPalaisRoyalHours? {
        if (date != clock.instant().atZone(parisReviewZone).toLocalDate()) return null
        val html = try { get() } catch (_: IOException) { null } ?: return null
        return parsePalaisRoyalHours(html, date, clock.instant())
    }
}

private fun attr(tag: String, name: String): String? =
    Regex("""(?is)(?:^|\s)$name=(?:"([^"]*)"|'([^']*)')""").findAll(tag).singleOrNull()
        ?.let { match -> match.groups[1]?.value ?: match.groups[2]?.value }

private fun decodeAttribute(raw: String) = htmlEntities.replace(raw) { match ->
    val code = when (val token = match.value.removePrefix("&").removeSuffix(";")) {
        "quot" -> 34
        "apos" -> 39
        "amp" -> 38
        "lt" -> 60
        "gt" -> 62
        else -> if (token.startsWith("#x", ignoreCase = true)) token.drop(2).toInt(16) else token.drop(1).toInt()
    }
    if (!Character.isValidCodePoint(code) || code in 0xD800..0xDFFF) "\uFFFD"
    else String(Character.toChars(code))
}

/** Active opening is the unique supported dated row, not merely an intersection with the general season. */
internal fun parsePalaisRoyalHours(html: String, date: LocalDate, checkedAt: Instant): PublishedPalaisRoyalHours? {
    if (html.length !in 1..768_000 || date != checkedAt.atZone(parisReviewZone).toLocalDate()) return null
    val canonical = Regex("""(?is)<link\b((?:[^"'<>]++|"[^"]*"|'[^']*')*+)>""")
        .findAll(html).map { it.groupValues[1] }.filter { attr(it, "rel") == "canonical" }.singleOrNull() ?: return null
    if (attr(canonical, "href") != parisPalaisRoyalSource.toString()) return null
    val widget = cmnTag.findAll(html).filter { tag ->
        attr(tag.groupValues[1], "class")?.split(Regex("\\s+"))?.contains("js-opening-hours-widget") == true
    }.singleOrNull()?.groupValues?.get(1) ?: return null
    if (attr(widget, "data-type") != "homepage") return null
    val json = attr(widget, "data-json")?.takeIf { it.length in 1..70_000 } ?: return null
    val rows = runCatching {
        val input = JSONTokener(decodeAttribute(json))
        val value = input.nextValue() as? JSONArray ?: return null
        if (input.nextClean() != '\u0000') return null
        value
    }.getOrNull() ?: return null
    if (rows.length() !in 1..40) return null
    val active = mutableListOf<ItineraryTimeWindow>()
    val ids = mutableSetOf<Int>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: return null
        val id = row.opt("id") as? Int ?: return null
        if (id <= 0 || !ids.add(id) || row.opt("monumentId") != palaisMonumentId) return null
        val start = row.localTime("startDate") ?: return null
        val end = row.localTime("endDate") ?: return null
        if (start.toLocalDate() != end.toLocalDate() || end <= start) return null
        if (date < start.toLocalDate()) continue
        val rule = row.optionalString("rRule") ?: return null
        if (rule.isEmpty() && date != start.toLocalDate()) continue
        val from = date.atTime(start.toLocalTime()).singleParisInstant() ?: return null
        if (rule.isNotEmpty()) {
            val match = cmnDaily.matchEntire(rule) ?: return null
            val until = utcInstant(match.groupValues[1]) ?: return null
            if (from > until) continue
        }
        val exceptionDates = row.optionalString("exDate") ?: return null
        if (exceptionDates.isNotEmpty()) {
            if (rule.isEmpty()) return null
            val excluded = exceptionDates.split(',').map { utcInstant(it) ?: return null }
            if (excluded.toSet().size != excluded.size) return null
            if (excluded.any { it.atZone(parisReviewZone).toLocalDate() == date && it != from }) return null
            if (from in excluded) continue
        }
        // Do not treat an active override, note, all-day record or unknown shape as ordinary admission.
        val expectedKeys = setOf("id", "title", "startDate", "endDate", "allDay", "rRule", "notes",
            "highlightingExceptionalClosure", "type", "monumentId", "exDate")
        if (row.keys().asSequence().any { it !in expectedKeys } || row.opt("type") != "open" ||
            row.opt("allDay") != false || row.optJSONArray("notes")?.length() != 0 ||
            row.optJSONArray("highlightingExceptionalClosure")?.length() != 0
        ) return null
        val until = date.atTime(end.toLocalTime()).singleParisInstant() ?: return null
        if (until <= from) return null
        active += ItineraryTimeWindow(from, until)
    }
    val opening = active.singleOrNull() ?: return null
    return PublishedPalaisRoyalHours(date, checkedAt, opening)
}

private fun JSONObject.localTime(key: String): LocalDateTime? =
    (opt(key) as? String)?.let { runCatching { LocalDateTime.parse(it, cmnLocal) }.getOrNull() }

private fun JSONObject.optionalString(key: String): String? =
    if (!has(key) || isNull(key)) "" else opt(key) as? String

private fun utcInstant(value: String): Instant? =
    runCatching { LocalDateTime.parse(value, cmnUtc).toInstant(ZoneOffset.UTC) }.getOrNull()

private fun LocalDateTime.singleParisInstant() =
    parisReviewZone.rules.getValidOffsets(this).singleOrNull()?.let { toInstant(it) }

internal fun palaisRoyalEvidence(
    source: PublishedPalaisRoyalHours, scope: DayPreviewContext, now: Instant, title: String,
): ReviewedParisEvidenceBatch? {
    if (scope.zone != parisReviewZone || scope.date != source.date || now < source.checkedAt ||
        now >= source.checkedAt.plusSeconds(600) || now.atZone(parisReviewZone).toLocalDate() != scope.date
    ) return null
    val start = maxOf(now.plusSeconds(359).truncatedTo(ChronoUnit.MINUTES), source.opening.start)
    val end = start.plusSeconds(30 * 60L)
    if (end > source.opening.endExclusive) return null
    val evidence = ParisVisitEvidence(scope.date, "cmn-palais-royal-ordinary", palaisPlace,
        source.opening, source.opening, parisPalaisRoyalSource, source.checkedAt)
    return ReviewedParisEvidenceBatch(scope, ProposalAnchor(palaisPlace, start), ProposalAnchor(palaisPlace, end),
        emptyMap(), listOf(ReviewedParisVisit(evidence, ItineraryTimeWindow(start, end), title)), emptyList())
}
