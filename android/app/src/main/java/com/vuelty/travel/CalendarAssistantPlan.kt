package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

internal sealed interface CalendarAssistantIntent {
    data object Plan : CalendarAssistantIntent
    data class Add(val title: String, val start: LocalTime, val end: LocalTime?) : CalendarAssistantIntent
    data class Move(
        val title: String, val start: LocalTime, val destination: MoveDestination = MoveDestination.Selected,
    ) : CalendarAssistantIntent
}

internal sealed interface MoveDestination {
    data object Selected : MoveDestination
    data object Today : MoveDestination
    data class Date(val value: LocalDate) : MoveDestination
}

internal sealed interface GuideDayWindowRequest {
    data class Window(val notBefore: LocalTime, val minutesPerActivity: Long?) : GuideDayWindowRequest
    data object Invalid : GuideDayWindowRequest
}

private val guideDayWindow = Regex(
    """^(?:please )?(?:plan (?:my |the |this |the selected )?day after |(?:תכנן|תתכנן|תכנני|תתכנני)(?: לי)? את היום אחרי )(.+)$""",
    RegexOption.IGNORE_CASE,
)
private val guideDayWindowDetails = Regex(
    """^((?:[01]?[0-9]|2[0-3]):[0-5][0-9])(?:(?: for | with | למשך )([0-9]{1,3}) (?:minutes? per activity|mins? per activity|דקות לפעילות))?$""",
    RegexOption.IGNORE_CASE,
)

internal fun guideDayWindowRequest(raw: String): GuideDayWindowRequest? {
    if (raw.length > 180 || raw.any(Char::isISOControl)) return null
    val request = guideDayWindow.matchEntire(raw.trim().trimEnd('?', '!', '.')
        .replace(Regex("""\s+"""), " ")) ?: return null
    val details = guideDayWindowDetails.matchEntire(request.groupValues[1]) ?: return GuideDayWindowRequest.Invalid
    val start = LocalTime.parse(details.groupValues[1].padStart(5, '0'))
    val requestedDuration = details.groupValues[2]
    val minutes = requestedDuration.toLongOrNull()?.takeIf { it in 1..180 }
    if (requestedDuration.isNotEmpty() && minutes == null) return GuideDayWindowRequest.Invalid
    return GuideDayWindowRequest.Window(start, minutes)
}

internal sealed interface GuideDayBreakRequest {
    data class Plan(val window: GuideDayWindowRequest.Window?, val minutes: Long) : GuideDayBreakRequest
    data object Clarify : GuideDayBreakRequest
}

private val potentialGuideDayBreak = Regex(
    """^(?:please )?(?:plan (?:(?:my |the |this |the selected )?day\b|tomorrow\b|today\b|(?:on )?[0-9]{4}-)|(?:תכנן|תתכנן|תכנני|תתכנני)(?: לי)? (?:את היום|מחר|בתאריך|[0-9]{4}-)).*(?:\bbreak\b|הפסקה)""",
    RegexOption.IGNORE_CASE,
)
private val guideDayBreakTail = Regex(
    """(?: with (?:a )?([0-9]{1,3})[- ]minutes? break(?: after the activities)?| עם הפסקה(?: של)? ([0-9]{1,3}) דקות(?: אחרי הפעילויות)?)$""",
    RegexOption.IGNORE_CASE,
)
private val selectedDayWords = Regex(
    """^(?:please )?(?:plan (?:my |the |this |the selected )?day|(?:תכנן|תתכנן|תכנני|תתכנני)(?: לי)? את היום)$""",
    RegexOption.IGNORE_CASE,
)

internal fun guideDayBreakRequest(raw: String): GuideDayBreakRequest? {
    if (raw.length > 180 || raw.any(Char::isISOControl)) return null
    val prompt = raw.trim().trimEnd('?', '!', '.').replace(Regex("""\s+"""), " ")
    if (!potentialGuideDayBreak.containsMatchIn(prompt)) return null
    val tail = guideDayBreakTail.find(prompt) ?: return GuideDayBreakRequest.Clarify
    val minutes = (tail.groupValues[1].ifEmpty { tail.groupValues[2] }).toLongOrNull()
        ?.takeIf { it in 5..180 } ?: return GuideDayBreakRequest.Clarify
    val day = prompt.substring(0, tail.range.first)
    if (selectedDayWords.matches(day)) return GuideDayBreakRequest.Plan(null, minutes)
    val window = guideDayWindowRequest(day) as? GuideDayWindowRequest.Window ?: return GuideDayBreakRequest.Clarify
    return GuideDayBreakRequest.Plan(window, minutes)
}

private val timedGuideWeek = Regex(
    """^(?:please )?(?:plan (?:my |the |this )?week after|(?:תכנן|תתכנן|תכנני|תתכנני)(?: לי)? את השבוע אחרי)\s+(.+)$""",
    RegexOption.IGNORE_CASE,
)
internal fun guideWeekWindowRequest(raw: String): GuideDayWindowRequest? {
    if (raw.length > 180 || raw.any(Char::isISOControl)) return null
    val prompt = raw.trim().trimEnd('?', '!', '.').replace(Regex("""\s+"""), " ")
    val details = timedGuideWeek.matchEntire(prompt)?.groupValues?.get(1) ?: return null
    return guideDayWindowRequest("Plan my day after $details") ?: GuideDayWindowRequest.Invalid
}

internal data class DatedGuideDayRequest(val target: String, val time: String?)
private val datedGuideDayPattern = Regex(
    """^(?:(?:please )?plan (?:(?:my |the )?day )?(?:on )?|(?:תכנן|תתכנן|תכנני|תתכנני)(?: לי)? (?:את היום )?(?:בתאריך )?)(tomorrow|מחר|[0-9]{4}-[0-9]{2}-[0-9]{2})(?: (?:after|אחרי) (.+))?$""",
    RegexOption.IGNORE_CASE,
)
internal fun datedGuideDayRequest(raw: String): DatedGuideDayRequest? {
    if (raw.length > 180 || raw.any(Char::isISOControl)) return null
    val match = datedGuideDayPattern.matchEntire(raw.trim().trimEnd('?', '!', '.')
        .replace(Regex("""\s+"""), " ")) ?: return null
    return DatedGuideDayRequest(match.groupValues[1], match.groupValues[2].takeIf(String::isNotEmpty))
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
private val move = Regex(
    """^(?:move|reschedule|תזיז|הזז|תעביר)\s+(.+?)\s+(?:to\s+|ל[-־ ]?)($clockPart)(?:\s+(?:(?:on|בתאריך)\s+(\d{4}-\d{2}-\d{2})|(today|היום)))?[.?!]?$""",
    RegexOption.IGNORE_CASE,
)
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
        val destination = when {
            it[5].isNotEmpty() -> MoveDestination.Date(runCatching { LocalDate.parse(it[5]) }.getOrNull() ?: return null)
            it[6].isNotEmpty() -> MoveDestination.Today
            else -> MoveDestination.Selected
        }
        return CalendarAssistantIntent.Move(validTitle(it[1]) ?: return null, checkNotNull(clock(it[2])), destination)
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
    moveTo: LocalDate = day,
): CalendarAssistantDraft {
    if (day !in workspace.trip.start..workspace.trip.end ||
        moveTo !in workspace.trip.start..workspace.trip.end || workspace.trip.demo) {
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
            if (before.locked || before.id in workspace.eventsWithTimingRecord ||
                before.category in setOf(Category.TRANSIT, Category.STAY)
            ) return CalendarAssistantDraft.Rejected.Protected
            val end = before.end?.takeIf { it > before.start } ?: return CalendarAssistantDraft.Rejected.UnclearTiming
            before.copy(date = moveTo, start = intent.start, end = intent.start.plusNanos(ChronoUnit.NANOS.between(before.start, end)))
        }
        CalendarAssistantIntent.Plan -> return CalendarAssistantDraft.Rejected.NoRoom
    }
    if (events.any { other ->
        other.id != after.id && other.date == after.date && (other.end == null || other.end <= other.start) &&
            (after.end == null || after.end > other.start)
    }) return CalendarAssistantDraft.Rejected.UnclearTiming
    if (validate(after, events) != null) return CalendarAssistantDraft.Rejected.NoRoom
    return CalendarAssistantDraft.Ready(AssistantChange(before, after, workspace.calendar.revision))
}

private val guideClock = Regex("""(?:[01]\d|2[0-3]):[0-5]\d""")
private val guideMinuteCount = Regex("""[0-9]{1,4}""")

internal sealed interface GuideActivityTiming {
    data class Exact(val start: LocalTime, val end: LocalTime) : GuideActivityTiming
    data class FreeSlot(val notBefore: LocalTime, val minutes: Long) : GuideActivityTiming
}

internal fun guideActivityTiming(start: String, endOrDuration: String, findFreeSlot: Boolean): GuideActivityTiming? {
    if (!guideClock.matches(start)) return null
    val from = LocalTime.parse(start)
    if (findFreeSlot) {
        if (!guideMinuteCount.matches(endOrDuration)) return null
        val minutes = endOrDuration.toLong().takeIf { it in 1..1439 } ?: return null
        return GuideActivityTiming.FreeSlot(from, minutes)
    }
    if (!guideClock.matches(endOrDuration)) return null
    val until = LocalTime.parse(endOrDuration)
    return GuideActivityTiming.Exact(from, until).takeIf { until > from }
}

/** The guide supplies only a listing; calendar fitting does not check hours or travel. */
internal fun assistantGuideActivity(
    page: TravelGuidePage,
    name: String,
    timing: GuideActivityTiming,
    workspace: CalendarWorkspace,
    day: LocalDate,
): CalendarAssistantDraft {
    if (name.length !in 2..100 || name.any(Char::isISOControl)) return CalendarAssistantDraft.Rejected.NotFound
    // Ordinary local drafts cannot model absolute travel intervals. Never infer their availability.
    if (workspace.eventsWithTimingRecord.isNotEmpty()) return CalendarAssistantDraft.Rejected.UnclearTiming
    val draft = when (timing) {
        is GuideActivityTiming.Exact ->
            assistantChange(CalendarAssistantIntent.Add(name, timing.start, timing.end), workspace, day)
        is GuideActivityTiming.FreeSlot -> {
            if (timing.minutes !in 1..1439) return CalendarAssistantDraft.Rejected.NoRoom
            if (workspace.calendar.events.any {
                    it.date < day && (it.end == null || it.end <= it.start)
                }
            ) return CalendarAssistantDraft.Rejected.UnclearTiming
            assistantBreak(AssistantHorizonRequest.Break(day, timing.minutes, timing.notBefore),
                workspace, name, timing.notBefore)
        }
    }
    if (draft !is CalendarAssistantDraft.Ready) return draft
    guideOvernightRejection(draft.change.after, workspace)?.let { return it }
    return CalendarAssistantDraft.Ready(draft.change.copy(after = draft.change.after.copy(
        category = Category.SIGHTSEEING,
        notes = "Wikivoyage guide listing. Tentative calendar slot; hours, availability and travel unverified.\nSource: ${page.source}",
    )))
}

private fun guideOvernightRejection(event: Event, workspace: CalendarWorkspace): CalendarAssistantDraft.Rejected? {
    val occupancy = workspace.plannedOvernight ?: return null
    val revision = workspace.calendar.revision
    if (occupancy.revision != revision) return CalendarAssistantDraft.Rejected.UnclearTiming
    // An unreadable marker on a prior saved event can spill into this day. Do not treat it as free time.
    if (workspace.calendar.events.any { saved ->
            saved.date < event.date && occupancy.markedEvents[saved.id] == PlannedOvernightRead.Unsupported
        }
    ) return CalendarAssistantDraft.Rejected.UnclearTiming
    val end = event.end ?: return CalendarAssistantDraft.Rejected.UnclearTiming
    val startAt = event.date.atTime(event.start)
    val endAt = event.date.atTime(end)
    return CalendarAssistantDraft.Rejected.NoRoom.takeIf {
        occupancy.markedEvents.keys.any { id ->
            val slice = occupancy.continuationOn(id, event.date, revision)
            slice != null && slice.start < endAt && startAt < slice.endExclusive
        }
    }
}

/** Both listings fit in chosen order or nothing is offered for approval. */
internal fun assistantGuidePair(
    page: TravelGuidePage,
    first: String,
    second: String,
    from: LocalTime,
    firstMinutes: Long,
    secondMinutes: Long,
    workspace: CalendarWorkspace,
    day: LocalDate,
    travelBufferMinutes: Long = 0,
    restMinutes: Long = 0,
): List<AssistantChange> {
    if (first.equals(second, ignoreCase = true) || travelBufferMinutes !in 0..180 || restMinutes !in 0..180 ||
        secondMinutes !in 1..1439 || secondMinutes + travelBufferMinutes + restMinutes > 1439
    ) return emptyList()
    val one = (assistantGuideActivity(page, first, GuideActivityTiming.FreeSlot(from, firstMinutes),
        workspace, day) as? CalendarAssistantDraft.Ready)?.change ?: return emptyList()
    val occupied = workspace.copy(calendar = workspace.calendar.copy(events = workspace.calendar.events + one.after))
    val reserved = travelBufferMinutes + restMinutes
    val two = (assistantGuideActivity(page, second,
        GuideActivityTiming.FreeSlot(checkNotNull(one.after.end), secondMinutes + reserved),
        occupied, day) as? CalendarAssistantDraft.Ready)?.change ?: return emptyList()
    return listOf(one, two.copy(after = two.after.copy(start = two.after.start.plusMinutes(reserved))))
}
