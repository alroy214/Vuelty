package com.vuelty.travel

import java.io.IOException
import java.net.URI
import java.text.Normalizer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

internal val parisMonceauSource = URI("https://www.paris.fr/lieux/parc-monceau-1804")
internal const val monceauPlace = "paris:parc-monceau:ordinary-public-visit"
internal const val monceauOccurrence = "city-parc-monceau"
private val monceauDate = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
private val monceauPeriod = Regex("""du (\d{2}/\d{2}/\d{4}) au (\d{2}/\d{2}/\d{4})""")
private val monceauDays = "lundi mardi mercredi jeudi vendredi samedi dimanche".split(" ")
private val monceauHours = Regex("""(\d{2})\s*h\s*(\d{2})\s*[-–—]\s*(\d{2})\s*h\s*(\d{2})""")
private val tags = Regex("""(?is)<!--.*?-->|<(script|style)\b[^>]*>.*?</\1\s*>|<(?:[^"'<>]++|"[^"]*"|'[^']*')*+>""")
private val tagsForCanonical = Regex("""(?is)<link\b[^>]*\brel=["']canonical["'][^>]*>""")
private val option = Regex("""(?is)<li\b((?:[^"'<>]++|"[^"]*"|'[^']*')*+)>(.*?)</li>""")
private val tab = Regex("""(?is)<div\b([^>]*\bdata-regular-schedules-target=["']tab["'][^>]*)>""")
private val markupRow = Regex("""(?is)<div\b[^>]*\bclass=["']places--schedules-regular-content-row(?:[\s][^"']*)?["'][^>]*>""")
private val exceptionText = Regex("""\b(ferme(?:e|s|es|ture)?|horaires exceptionnels|acces suspendu|parc inaccessible|parc interdit)\b""")

private fun text(html: String) = Normalizer.normalize(
    tags.replace(html, " ").replace("&nbsp;", " ").replace("&#160;", " ")
        .replace("&ndash;", "–").replace("&#8211;", "–").replace("&eacute;", "é").replace("&agrave;", "à"),
    Normalizer.Form.NFD,
).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[\\s\\p{Z}]+"), " ").trim()

private fun attr(tag: String, key: String) =
    Regex("""(?is)(?:^|\s)$key=["']([^"']*)["']""").find(tag)?.groupValues?.get(1)

internal data class PublishedMonceauHours(val date: LocalDate, val checkedAt: Instant, val opening: ItineraryTimeWindow)

internal class OfficialParcMonceauHours(
    private val clock: Clock = Clock.systemUTC(),
    private val get: () -> String? = { readOfficialParisVenueHtml(parisMonceauSource) },
) {
    fun read(date: LocalDate): PublishedMonceauHours? {
        if (date != clock.instant().atZone(parisReviewZone).toLocalDate()) return null
        val html = try { get() } catch (_: IOException) { null } ?: return null
        return parseParcMonceauHours(html, date, clock.instant())
    }
}

/** Current active City season only. Unexpected structure, exceptional hours, or conflicting rows fail closed. */
internal fun parseParcMonceauHours(html: String, date: LocalDate, checkedAt: Instant): PublishedMonceauHours? {
    if (html.length !in 1..768_000 || date != checkedAt.atZone(parisReviewZone).toLocalDate()) return null
    val canonical = tagsForCanonical.findAll(html).singleOrNull()?.value ?: return null
    if (attr(canonical, "href") != parisMonceauSource.toString()) return null
    val heading = Regex("""(?is)<h1\b[^>]*\bid=["']parc-monceau["'][^>]*>(.*?)</h1>""")
        .findAll(html).singleOrNull() ?: return null
    if (text(heading.groupValues[1]) != "parc monceau") return null
    val marker = Regex("""(?is)<div\b[^>]*\bid=["']horaires["'][^>]*>""").find(html, heading.range.last)
        ?: return null
    val boundary = Regex("""(?is)<div\b[^>]*\bid=["']sur-place["'][^>]*>""").find(html, marker.range.last)
        ?: return null
    if (boundary.range.first - marker.range.first > 90_000) return null
    val before = text(html.substring(heading.range.last + 1, marker.range.first))
    if (exceptionText.containsMatchIn(before)) return null
    val section = html.substring(marker.range.first, boundary.range.first)
    if (exceptionText.containsMatchIn(text(section)) ||
        Regex("""(?is)\bclass=["'][^"']*places--schedules-exceptional""").containsMatchIn(section) ||
        Regex("""(?is)\brole=["']alert["']""").containsMatchIn(section)
    ) return null
    val options = option.findAll(section)
        .filter { attr(it.groupValues[1], "data-regular-schedules-target") == "option" }.toList()
    val tabs = tab.findAll(section).toList()
    if (options.size !in 1..12 || options.size != tabs.size ||
        options.map { attr(it.groupValues[1], "data-index")?.toIntOrNull() } != options.indices.toList() ||
        tabs.map { attr(it.groupValues[1], "data-index")?.toIntOrNull() } != tabs.indices.toList()
    ) return null
    val periods = options.map { choice ->
        val period = monceauPeriod.matchEntire(text(choice.groupValues[2])) ?: return null
        val first = runCatching { LocalDate.parse(period.groupValues[1], monceauDate) }.getOrNull() ?: return null
        val last = runCatching { LocalDate.parse(period.groupValues[2], monceauDate) }.getOrNull() ?: return null
        if (last < first) return null
        first..last
    }
    if (periods.zipWithNext().any { (a, b) -> a.endInclusive >= b.start }) return null
    val active = options.indices.filter { attr(options[it].groupValues[1], "aria-selected") == "true" }
        .singleOrNull() ?: return null
    if (date !in periods[active]) return null
    val activeTitle = Regex("""(?is)<div\b[^>]*\bdata-regular-schedules-target=["']mainTitle["'][^>]*>(.*?)</div>""")
        .findAll(section).singleOrNull() ?: return null
    if (text(activeTitle.groupValues[1]) != text(options[active].groupValues[2])) return null
    val tableEnd = tabs.getOrNull(active + 1)?.range?.first
        ?: Regex("""(?is)<a\b[^>]*\bhref=["']/lieux/parcs-jardins-et-bois/tous-les-horaires["'][^>]*>""")
            .find(section, tabs[active].range.last)?.range?.first ?: return null
    val table = section.substring(tabs[active].range.last + 1, tableEnd)
    val rows = markupRow.findAll(table).toList()
    if (rows.size != 7) return null
    val ordinary = rows.mapIndexed { i, row ->
        val value = text(table.substring(row.range.last + 1, rows.getOrNull(i + 1)?.range?.first ?: table.length))
        val name = monceauDays[i]
        if (!value.startsWith("$name ")) return null
        val hours = monceauHours.matchEntire(value.removePrefix("$name ")) ?: return null
        val numbers = hours.groupValues.drop(1).map(String::toInt)
        val start = runCatching { LocalTime.of(numbers[0], numbers[1]) }.getOrNull() ?: return null
        val end = runCatching { LocalTime.of(numbers[2], numbers[3]) }.getOrNull() ?: return null
        if (end <= start) return null
        start to end
    }
    val local = ordinary[date.dayOfWeek.value - 1]
    return PublishedMonceauHours(date, checkedAt, ItineraryTimeWindow(
        date.atTime(local.first).atZone(parisReviewZone).toInstant(),
        date.atTime(local.second).atZone(parisReviewZone).toInstant(),
    ))
}

/** A standalone ordinary walk-in proposal, never a reservation or route. */
internal fun monceauEvidence(
    source: PublishedMonceauHours, scope: DayPreviewContext, now: Instant, title: String,
): ReviewedParisEvidenceBatch? {
    if (scope.zone != parisReviewZone || scope.date != source.date || now < source.checkedAt ||
        now >= source.checkedAt.plusSeconds(600) || now.atZone(parisReviewZone).toLocalDate() != scope.date
    ) return null
    val start = maxOf(now.plusSeconds(359).truncatedTo(ChronoUnit.MINUTES), source.opening.start)
    val end = start.plusSeconds(30 * 60L)
    if (start >= end || end > source.opening.endExclusive) return null
    val evidence = ParisVisitEvidence(scope.date, monceauOccurrence, monceauPlace, source.opening,
        source.opening, parisMonceauSource, source.checkedAt)
    return ReviewedParisEvidenceBatch(scope, ProposalAnchor(monceauPlace, start), ProposalAnchor(monceauPlace, end),
        emptyMap(), listOf(ReviewedParisVisit(evidence, ItineraryTimeWindow(start, end), title)), emptyList())
}
