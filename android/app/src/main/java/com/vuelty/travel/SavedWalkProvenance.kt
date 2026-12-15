package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal data class HistoricalSavedWalk(val checkedAt: Instant, val graphDate: LocalDate)

private val header = "Reviewed walking plan (Paris time). No booking or live access guarantee."
private val walkCheck = Regex(
    """IGN pedestrian estimate checked (\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z)\. Graph: (\d{4}-\d{2}-\d{2})\. ([0-9]{1,4}(?:\.[0-9]{1,16})?) m, ([0-9]{1,4}(?:\.[0-9]{1,16})?) s\.""",
)

/** Only the immutable, direction-specific saved block can contribute a historical label. */
internal fun historicalSavedWalk(
    date: LocalDate, from: Event, walk: Event, to: Event, withTiming: Set<String>,
): HistoricalSavedWalk? {
    val canonical = reviewedParisWalkPairIds(date)
    if (setOf(from.id, walk.id, to.id) != canonical || !withTiming.containsAll(canonical) ||
        !from.id.endsWith(":NELSON") || !walk.id.endsWith(":WALK") || !to.id.endsWith(":MONCEAU") ||
        from.date != date || walk.date != date || to.date != date || walk.category != Category.TRANSIT ||
        from.category != Category.SIGHTSEEING || to.category != Category.SIGHTSEEING ||
        from.end != walk.start || walk.end != to.start || from.start >= walk.start || walk.start >= to.start ||
        to.end?.let { it > to.start } != true || walk.notes.length !in 1..1024
    ) return null
    val lines = walk.notes.split('\n', limit = 4)
    if (lines.size != 3 || lines[0] != header || lines[2] != "Source: ${pinnedMonceauWalkRequest()}") return null
    val check = walkCheck.matchEntire(lines[1]) ?: return null
    val meters = check.groupValues[3].toDoubleOrNull() ?: return null
    val seconds = check.groupValues[4].toDoubleOrNull() ?: return null
    if (meters !in 1.0..ParisWalkTarget.MONCEAU.maxMeters || seconds !in 1.0..ParisWalkTarget.MONCEAU.maxSeconds) return null
    val instant = runCatching { Instant.parse(check.groupValues[1]) }.getOrNull() ?: return null
    val graph = runCatching { LocalDate.parse(check.groupValues[2]) }.getOrNull() ?: return null
    val paris = instant.atZone(parisReviewZone)
    if (paris.toLocalDate() != date || paris.toLocalTime() >= walk.start ||
        ChronoUnit.DAYS.between(graph, date) !in 0..7
    ) return null
    return HistoricalSavedWalk(instant, graph)
}
