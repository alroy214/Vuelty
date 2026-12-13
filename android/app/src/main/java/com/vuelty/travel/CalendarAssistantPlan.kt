package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

internal sealed interface CalendarAssistantIntent {
    data object Plan : CalendarAssistantIntent
    data class Add(val title: String, val start: LocalTime, val end: LocalTime?) : CalendarAssistantIntent
    data class Move(val title: String, val start: LocalTime) : CalendarAssistantIntent
}

internal data class AssistantWindow(val from: LocalTime, val until: LocalTime?)
internal data class AssistantChange(val before: Event?, val after: Event, val revision: Long)

internal sealed interface CalendarAssistantDraft {
    data class Ready(val change: AssistantChange) : CalendarAssistantDraft
    enum class Rejected : CalendarAssistantDraft { NotFound, Ambiguous, Protected, NoRoom, UnclearTiming }
}

private const val TITLE_LIMIT = 80
private const val ASK_LIMIT = 180
private const val MINIMUM_GAP = 30L
private val clockPart = "([01]?\\d|2[0-3]):([0-5]\\d)"
private val add = Regex("^(?:add|schedule|תוסיף|הוסף|תקבע)\\s+(.+?)\\s+(?:at\\s+|ב[-־ ]?)($clockPart)(?:\\s*(?:to|until|עד|[-–])\\s*($clockPart))?$", RegexOption.IGNORE_CASE)
private val move = Regex("^(?:move|reschedule|תזיז|הזז|תעביר)\\s+(.+?)\\s+(?:to\\s+|ל[-־ ]?)($clockPart)$", RegexOption.IGNORE_CASE)
private val plan = Regex("^(?:please\\s+)?(?:plan\\s+(?:(?:my|the|this)\\s+)?day|plan today|what should i do(?: today)?|תתכנן(?: לי)? את היום|תכנן(?: לי)? את היום|מה לעשות היום)[.?!]?$", RegexOption.IGNORE_CASE)

internal fun calendarAssistantIntent(raw: String): CalendarAssistantIntent? {
    if (raw.length > ASK_LIMIT || raw.any(Char::isISOControl)) return null
    val request = raw.trim()
    if (plan.matches(request)) return CalendarAssistantIntent.Plan
    fun validTitle(value: String) = value.trim().takeIf { it.isNotBlank() && it.length <= TITLE_LIMIT }
    fun clock(value: String) = value.takeIf(String::isNotEmpty)?.split(':')?.let {
        LocalTime.of(it[0].toInt(), it[1].toInt())
    }
    add.matchEntire(request)?.groupValues?.let {
        val title = validTitle(it[1]) ?: return null
        return CalendarAssistantIntent.Add(title, checkNotNull(clock(it[2])), clock(it[5]))
    }
    move.matchEntire(request)?.groupValues?.let {
        return CalendarAssistantIntent.Move(validTitle(it[1]) ?: return null, checkNotNull(clock(it[2])))
    }
    return null
}

/** Uses visible calendar clock times; does not infer a waking schedule or a time zone. */
internal fun assistantWindows(day: LocalDate, events: List<Event>): List<AssistantWindow> {
    val occupied = events.filter { it.date == day }.sortedBy(Event::start)
    val result = mutableListOf<AssistantWindow>()
    var previous = LocalTime.MIDNIGHT
    occupied.forEach { event ->
        if (ChronoUnit.MINUTES.between(previous, event.start) >= MINIMUM_GAP) {
            result.add(AssistantWindow(previous, event.start))
        }
        val end = event.end?.takeIf { it > event.start } ?: return result.take(3)
        previous = maxOf(previous, end)
    }
    if (ChronoUnit.MINUTES.between(previous, LocalTime.MAX) + 1 >= MINIMUM_GAP) {
        result.add(AssistantWindow(previous, null))
    }
    return result.take(3)
}

internal fun assistantChange(
    intent: CalendarAssistantIntent,
    workspace: CalendarWorkspace,
    day: LocalDate,
): CalendarAssistantDraft {
    if (day !in workspace.trip.start..workspace.trip.end || workspace.trip.demo) {
        return CalendarAssistantDraft.Rejected.NoRoom
    }
    val events = workspace.calendar.events
    val before: Event?
    val after = when (intent) {
        is CalendarAssistantIntent.Add -> {
            before = null
            val end = intent.end ?: intent.start.plusMinutes(MINIMUM_GAP)
            Event(title = intent.title, date = day, start = intent.start, end = end, category = Category.OTHER)
        }
        is CalendarAssistantIntent.Move -> {
            val matches = events.filter { it.date == day && it.title.trim().equals(intent.title, ignoreCase = true) }
            if (matches.isEmpty()) return CalendarAssistantDraft.Rejected.NotFound
            if (matches.size != 1) return CalendarAssistantDraft.Rejected.Ambiguous
            before = matches.single()
            if (before.locked || before.id in workspace.eventsWithTimingRecord) return CalendarAssistantDraft.Rejected.Protected
            val end = before.end?.takeIf { it > before.start } ?: return CalendarAssistantDraft.Rejected.UnclearTiming
            before.copy(start = intent.start, end = intent.start.plusNanos(ChronoUnit.NANOS.between(before.start, end)))
        }
        CalendarAssistantIntent.Plan -> return CalendarAssistantDraft.Rejected.NoRoom
    }
    if (events.any { other ->
        other.id != after.id && other.date == day && (other.end == null || other.end <= other.start) &&
            (after.end == null || after.end > other.start)
    }) return CalendarAssistantDraft.Rejected.UnclearTiming
    if (validate(after, events) != null) return CalendarAssistantDraft.Rejected.NoRoom
    return CalendarAssistantDraft.Ready(AssistantChange(before, after, workspace.calendar.revision))
}

/** The guide supplies a listing name, never a schedule or a verified time zone. */
internal fun guideActivityTimes(start: String, end: String): Pair<LocalTime, LocalTime>? {
    val clock = Regex("""(?:[01]\d|2[0-3]):[0-5]\d""")
    if (!clock.matches(start) || !clock.matches(end)) return null
    val from = LocalTime.parse(start)
    val until = LocalTime.parse(end)
    return if (until > from) from to until else null
}

internal fun assistantGuideActivity(
    page: TravelGuidePage,
    name: String,
    rawStart: String,
    rawEnd: String,
    workspace: CalendarWorkspace,
    day: LocalDate,
): CalendarAssistantDraft {
    val times = guideActivityTimes(rawStart, rawEnd) ?: return CalendarAssistantDraft.Rejected.NoRoom
    if (name.length !in 2..100 || name.any(Char::isISOControl)) return CalendarAssistantDraft.Rejected.NotFound
    // The existing assistant inserts a local wall-clock event, not an absolute travel interval.
    // Do not infer how it maps to a calendar that already contains absolute/uncertain zoned records.
    if (workspace.eventsWithTimingRecord.isNotEmpty()) return CalendarAssistantDraft.Rejected.UnclearTiming
    val draft = assistantChange(CalendarAssistantIntent.Add(name, times.first, times.second), workspace, day)
    if (draft !is CalendarAssistantDraft.Ready) return draft
    return CalendarAssistantDraft.Ready(draft.change.copy(after = draft.change.after.copy(
        category = Category.SIGHTSEEING,
        notes = "Wikivoyage guide listing. Time chosen by user; hours, availability and travel unverified.\nSource: ${page.source}",
    )))
}
