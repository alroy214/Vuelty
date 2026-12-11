package com.vuelty.travel

import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import javax.net.ssl.HttpsURLConnection
import kotlin.math.ceil

internal val tuileriesSeasonalSource = URI("https://www.louvre.fr/decouvrir/les-jardins")

internal data class TuileriesSeasonalHours(
    val date: LocalDate,
    val checkedAt: Instant,
    val groundsWindow: ItineraryTimeWindow,
)

internal data class ParisTwoStopFeasibility(
    val firstVisit: ItineraryTimeWindow,
    val walk: ItineraryTimeWindow,
    val secondVisit: ItineraryTimeWindow,
    val expiresAt: Instant,
)

/** Do not interpret a seasonal rule as verified gate access or add anything to the calendar. */
internal fun provisionalTwoStopFeasibility(
    selected: DayPreviewContext,
    timeline: TripTimelineSnapshot,
    first: ReviewedGardenVisit,
    route: ParisDirectedWalkReview,
    hours: TuileriesSeasonalHours,
    now: Instant,
): ParisTwoStopFeasibility? =
    if (selected != first.day || first.venue != ReviewedParisVenue.NELSON || !first.isFresh(now)) null
    else fitDirectedTwoStop(selected, timeline, first.timing.start.instant, first.timing.duration, first.checkedAt,
        route, ParisWalkTarget.TUILERIES, hours.date, hours.checkedAt, hours.groundsWindow, now)

/** City published closing is the last gate. Require the visit to end before possible evacuation. */
internal fun monceauTwoStopFeasibility(
    selected: DayPreviewContext,
    timeline: TripTimelineSnapshot,
    nelson: PublishedParisGardenHours,
    length: ParisGardenVisitLength,
    route: ParisDirectedWalkReview,
    hours: PublishedMonceauHours,
    now: Instant,
): ParisTwoStopFeasibility? {
    val cutoff = hours.opening.endExclusive.minusSeconds(15 * 60L)
    if (cutoff <= hours.opening.start || !nelson.isFreshForPair(selected, now)) return null
    val anchor = maxOf(nelson.checkedAt, nelson.opening.start).plusSeconds(359)
        .truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
    return fitDirectedTwoStop(selected, timeline, maxOf(now.plusNanos(1), anchor), length.duration, nelson.checkedAt,
        route, ParisWalkTarget.MONCEAU, hours.date, hours.checkedAt,
        ItineraryTimeWindow(hours.opening.start, cutoff), now, nelson.opening)
}

internal fun PublishedParisGardenHours.isFreshForPair(selected: DayPreviewContext, now: Instant): Boolean =
    selected.zone == parisReviewZone && date == selected.date &&
        checkedAt.atZone(selected.zone).toLocalDate() == date && checkedAt <= now &&
        now < checkedAt.plusSeconds(600)

private fun fitDirectedTwoStop(
    selected: DayPreviewContext, timeline: TripTimelineSnapshot,
    earliestStart: Instant, firstDuration: Duration, firstCheckedAt: Instant,
    route: ParisDirectedWalkReview, target: ParisWalkTarget, hoursDate: LocalDate, checkedAt: Instant,
    permittedWindow: ItineraryTimeWindow, now: Instant,
    nelsonOpening: ItineraryTimeWindow? = null,
): ParisTwoStopFeasibility? {
    if (selected.zone != parisReviewZone || timeline.trip.demo || route.target != target ||
        selected.tripId != timeline.trip.id || selected.revision != timeline.revision ||
        selected.date !in timeline.trip.start..timeline.trip.end ||
        selected.date != hoursDate || checkedAt.atZone(selected.zone).toLocalDate() != selected.date ||
        checkedAt > now || now >= checkedAt.plusSeconds(600) ||
        !route.visibleAt(selected, now) ||
        route.durationSeconds !in 1.0..target.maxSeconds
    ) return null
    val walkDuration = Duration.ofMinutes(ceil(route.durationSeconds / 60).toLong())
    val secondDuration = Duration.ofMinutes(30)
    val beforeSecond = firstDuration.plus(walkDuration)
    val total = beforeSecond.plus(secondDuration)
    val dayStart = selected.date.atStartOfDay(selected.zone).toInstant()
    val dayEnd = selected.date.plusDays(1).atStartOfDay(selected.zone).toInstant()
    val occupied = mutableListOf<ItineraryTimeWindow>()
    for ((event, timing) in timeline.entries) {
        when (timing) {
            is TravelIntervalStorage.Read.Resolved -> occupied += ItineraryTimeWindow(
                timing.interval.start.instant, timing.interval.end.instant,
            )
            // An unresolved earlier event may run overnight; no local-time guess.
            else -> if (event.date <= selected.date.plusDays(2)) return null
        }
    }

    val start = if (nelsonOpening == null) {
        if (occupied.any { it.overlaps(ItineraryTimeWindow(earliestStart, earliestStart.plus(total))) }) return null
        earliestStart
    } else {
        if (!ItineraryTimeWindow(dayStart, dayEnd).contains(nelsonOpening)) return null
        val earliest = maxOf(earliestStart, nelsonOpening.start, permittedWindow.start.minus(beforeSecond))
        nextContiguousWalkStart(earliest, total, occupied)
    }
    val leave = start.plus(firstDuration)
    val arrive = leave.plus(walkDuration)
    val departSecond = arrive.plus(secondDuration)
    val second = ItineraryTimeWindow(arrive, departSecond)
    if (departSecond >= dayEnd || !permittedWindow.contains(second) ||
        (nelsonOpening != null && !nelsonOpening.contains(ItineraryTimeWindow(start, leave)))
    ) return null
    return ParisTwoStopFeasibility(
        ItineraryTimeWindow(start, leave), ItineraryTimeWindow(leave, arrive), second,
        minOf(firstCheckedAt.plusSeconds(600), route.checkedAt.plusSeconds(600),
            checkedAt.plusSeconds(600), start, dayEnd),
    )
}

// Advance only past overlapping known intervals; preserve existing bookings and avoid minute-by-minute scans.
private fun nextContiguousWalkStart(
    earliest: Instant, duration: Duration, occupied: List<ItineraryTimeWindow>,
): Instant {
    fun ceilMinute(at: Instant): Instant {
        val minute = at.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        return if (at == minute) at else minute.plusSeconds(60)
    }
    var cursor = ceilMinute(earliest)
    for (event in occupied.sortedBy { it.start }) {
        if (event.endExclusive <= cursor) continue
        if (cursor.plus(duration) <= event.start) break
        cursor = ceilMinute(event.endExclusive)
    }
    return cursor
}

private val louvreTags = Regex(
    """(?is)<!--.*?-->|<(script|style)\b[^>]*>.*?</\1\s*>|<(?:[^"'<>]++|"[^"]*"|'[^']*')*+>"""
)
private const val maxLouvrePageBytes = 900_000
private val seasonalRows = listOf(
    Triple("janvier, février, mars, novembre, décembre", setOf(1, 2, 3, 11, 12), "07:30" to "19:30"),
    Triple("avril, mai, septembre, octobre", setOf(4, 5, 9, 10), "07:00" to "21:00"),
    Triple("juin, juillet, août", setOf(6, 7, 8), "07:00" to "23:00"),
)

internal fun parseTuileriesSeasonalHours(
    html: String, date: LocalDate, checkedAt: Instant,
): TuileriesSeasonalHours? {
    if (html.length !in 1..maxLouvrePageBytes ||
        date != checkedAt.atZone(parisReviewZone).toLocalDate()
    ) return null
    val text = louvreTags.replace(html, " ").replace("&nbsp;", " ").replace("&#160;", " ")
        .replace("&eacute;", "é").replace("&ucirc;", "û").replace("&Eacute;", "É")
        .replace(Regex("[\\s\\p{Z}]+"), " ").lowercase(java.util.Locale.ROOT).trim()
    val start = text.indexOf("informations pratiques")
    val end = text.indexOf("activités pour les enfants", start.coerceAtLeast(0))
    if (start < 0 || end < start || end - start > 3_000) return null
    val section = text.substring(start, end)
    if (!section.contains("jardin des tuileries") ||
        !section.contains("évacuation du jardin : 30 min avant la fermeture") ||
        !section.contains("face à la rue du 29 juillet")
    ) return null
    val table = section.substringBefore("tarifs d'entrée").substringAfterLast("jardin des tuileries")
    val tablePattern = seasonalRows.joinToString(" ") { (months, _, range) ->
        fun time(hhmm: String) = hhmm.trimStart('0').replace(":", "\\s*h\\s*")
        "0?${time(range.first)}\\s*(?:-|–|à|to)\\s*0?${time(range.second)} ${Regex.escape(months)}"
    }
    if (!Regex(tablePattern).matches(table.trim())) return null
    val (_, _, seasonal) = seasonalRows.single { date.monthValue in it.second }
    val opening = date.atTime(LocalTime.parse(seasonal.first)).atZone(parisReviewZone).toInstant()
    val evacuation = date.atTime(LocalTime.parse(seasonal.second)).atZone(parisReviewZone)
        .minusMinutes(30).toInstant()
    return TuileriesSeasonalHours(date, checkedAt, ItineraryTimeWindow(opening, evacuation))
}

internal fun readTuileriesSeasonalHours(date: LocalDate, now: () -> Instant): TuileriesSeasonalHours? {
    if (date != now().atZone(parisReviewZone).toLocalDate()) return null
    val connection = tuileriesSeasonalSource.toURL().openConnection() as HttpsURLConnection
    return try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 7_000
        connection.readTimeout = 7_000
        connection.setRequestProperty("Accept", "text/html")
        if (connection.responseCode != 200 ||
            connection.contentType?.substringBefore(';')?.trim() != "text/html" ||
            connection.contentLength > maxLouvrePageBytes
        ) return null
        val bytes = connection.inputStream.use { input ->
            val buffer = ByteArray(8_192)
            val output = java.io.ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count + output.size() > maxLouvrePageBytes) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        parseTuileriesSeasonalHours(bytes.toString(Charsets.UTF_8), date, now())
    } catch (_: java.io.IOException) {
        null
    } finally {
        connection.disconnect()
    }
}
