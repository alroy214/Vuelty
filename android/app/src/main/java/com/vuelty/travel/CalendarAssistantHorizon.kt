package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.Locale

internal sealed interface AssistantHorizonRequest {
    data object ClarifyDate : AssistantHorizonRequest
    data class Day(val date: LocalDate) : AssistantHorizonRequest
    data class Stay(val night: LocalDate) : AssistantHorizonRequest
    data class Week(val first: LocalDate, val activities: Boolean = true) : AssistantHorizonRequest
    data class Break(val date: LocalDate, val minutes: Long, val after: LocalTime?) : AssistantHorizonRequest
    data class Replan(val date: LocalDate, val route: Boolean) : AssistantHorizonRequest
}

internal data class AssistantDayGrid(
    val day: LocalDate, val events: List<Event>, val choices: List<AssistantWindow>,
)

private val isoDay = Regex("""(?<![\d-])\d{4}-\d{2}-\d{2}(?![\d-])""")
private val inDays = Regex("""(?:\bin\s+|בעוד\s+)(\d{1,3})\s*(?:days?|ימים|יום)""")
private val inMonths = Regex("""(?:\bin\s+|בעוד\s+)(\d{1,2})\s*(?:months?|חודשים|חודש)""")
private val month = Regex("""\bin (?:a|one) month\b|בעוד חודש(?!\p{L})""")
private val nextWeek = Regex("""\bnext week\b|בשבוע הבא|את השבוע הבא""")
private val thisWeek = Regex("""\bthis week\b|השבוע הזה""")
private val todayWord = Regex("""\btoday\b|היום""")
private val tomorrowWord = Regex("""\btomorrow\b|מחר""")
private val minutes = Regex("""(\d{1,3})\s*[-־]?\s*(?:minutes?|mins?|דקות|דקה)(?!\p{L})""")
private val explicitTime = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?!\d)""")
private val activityWeek = Regex("""\bfill\s+(?:(?:my|the|this|next)\s+)?week\s+with\s+activities\b|\b(?:find|suggest)\s+activities\s+(?:for|this|next)\b.*\bweek\b|מלא.{0,32}שבוע.{0,20}פעילויות|פעילויות.{0,22}שבוע""")
private val weekOverview = Regex("""^(?:show|view|review)\s+(?:(?:me|my|this|next|the)\s+){0,3}week\b|(?:תראה(?: לי)?|הצג(?: לי)?).{0,28}שבוע""")
private val whatToDoThisWeek = Regex("""\bwhat (?:should|can) (?:i|we) do\b.*\bweek\b|מה (?:אפשר )?לעשות.{0,16}שבוע""")
private val forWeek = Regex("""\bweek\b|שבוע""")
private val breaks = Regex("""\bbreak\b|הפסקה""")
private val plans = Regex("""\bplan\b|תכנ|תכנון|לתכנן""")
private val replans = Regex("""\bre[ -]?plan\b|\brearrange\b|\breschedule\b|מחדש|סדר מחדש""")
private val routeWords = Regex("""\broute\b|מסלול""")

private val stays = Regex("""^(?:where\s+(?:can|should|do)\s+(?:i|we)\s+(?:sleep|stay)\b|(?:find|suggest)\s+(?:me\s+)?(?:a\s+)?(?:hotel|lodging|place to stay)\b|(?:איפה|היכן)\s+(?:אפשר\s+)?(?:לישון|נישן)|(?:תמצא(?:י)?|חפש(?:י)?|תציע(?:י)?)\s+(?:לי\s+)?(?:מלון|מקום לישון))""")
private val tonight = Regex("""\btonight\b|הלילה""")

internal fun assistantHorizonRequest(
    prompt: String, selected: LocalDate, today: LocalDate, stayToday: LocalDate = today,
): AssistantHorizonRequest? {
    if (prompt.length > 180 || prompt.any(Char::isISOControl)) return null
    val s = prompt.trim().lowercase(Locale.ROOT)
    val wantsBreak = breaks.containsMatchIn(s)
    val wantsReplan = replans.containsMatchIn(s)
    val wantsActivities = activityWeek.containsMatchIn(s) || whatToDoThisWeek.containsMatchIn(s)
    val wantsOverview = weekOverview.containsMatchIn(s)
    val wantsPlan = plans.containsMatchIn(s) || wantsReplan || wantsActivities
    val wantsStay = stays.containsMatchIn(s)
    if (!wantsBreak && !wantsPlan && !wantsStay && !wantsOverview) return null
    val dateBase = if (wantsStay) stayToday else today
    val dates = mutableSetOf<LocalDate>()
    isoDay.findAll(s).forEach { match ->
        dates.add(runCatching { LocalDate.parse(match.value) }.getOrNull() ?: return AssistantHorizonRequest.ClarifyDate)
    }
    inDays.findAll(s).forEach { dates.add(dateBase.plusDays(it.groupValues[1].toLong())) }
    inMonths.findAll(s).forEach { dates.add(dateBase.plusMonths(it.groupValues[1].toLong())) }
    if (month.containsMatchIn(s)) dates.add(dateBase.plusMonths(1))
    if (todayWord.containsMatchIn(s)) dates.add(dateBase)
    if (tomorrowWord.containsMatchIn(s)) dates.add(dateBase.plusDays(1))
    if (nextWeek.containsMatchIn(s)) dates.add(dateBase.plusWeeks(1))
    if (thisWeek.containsMatchIn(s)) dates.add(dateBase)
    if (wantsStay && tonight.containsMatchIn(s)) dates.add(dateBase)
    if (dates.size > 1) return AssistantHorizonRequest.ClarifyDate
    val date = dates.singleOrNull() ?: selected
    if (wantsStay) {
        if (forWeek.containsMatchIn(s) || wantsBreak || wantsPlan) return AssistantHorizonRequest.ClarifyDate
        return AssistantHorizonRequest.Stay(date)
    }
    if (wantsBreak) {
        val specified = minutes.findAll(s).map { it.groupValues[1].toLong() }.toList()
        val times = explicitTime.findAll(s).map { LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }.toList()
        if (specified.size > 1 || times.size > 1 || (':' in prompt && times.isEmpty())) return AssistantHorizonRequest.ClarifyDate
        val duration = specified.singleOrNull() ?: 30
        if (duration !in 5..180) return null
        return AssistantHorizonRequest.Break(date, duration, times.singleOrNull())
    }
    if (wantsReplan) return AssistantHorizonRequest.Replan(date, routeWords.containsMatchIn(s))
    if (wantsOverview) return AssistantHorizonRequest.Week(date, activities = false)
    if (wantsActivities || forWeek.containsMatchIn(s)) {
        return AssistantHorizonRequest.Week(dates.singleOrNull() ?: maxOf(selected, today))
    }
    return AssistantHorizonRequest.Day(date).takeIf { dates.isNotEmpty() }
}

internal fun assistantWeek(workspace: CalendarWorkspace, first: LocalDate): List<AssistantDayGrid> =
    (0L..6L).map(first::plusDays).filter { it in workspace.trip.start..workspace.trip.end }.map { day ->
        val events = workspace.calendar.events.filter { it.date == day }.sortedBy(Event::start)
        AssistantDayGrid(day, events, if (workspace.eventsWithTimingRecord.isEmpty()) assistantWindows(day, events) else emptyList())
    }

internal fun assistantBreak(
    request: AssistantHorizonRequest.Break, workspace: CalendarWorkspace, title: String,
    earliest: LocalTime,
): CalendarAssistantDraft {
    if (request.date !in workspace.trip.start..workspace.trip.end || workspace.trip.demo) {
        return CalendarAssistantDraft.Rejected.NoRoom
    }
    val events = workspace.calendar.events.filter { it.date == request.date }.sortedBy(Event::start)
    var cursor = maxOf(request.after ?: earliest, earliest)
    for (event in events) {
        val candidate = cursor.plusMinutes(request.minutes)
        if (candidate > cursor && candidate <= event.start) break
        val end = event.end?.takeIf { it > event.start } ?: return CalendarAssistantDraft.Rejected.UnclearTiming
        cursor = maxOf(cursor, end)
    }
    val end = cursor.plusMinutes(request.minutes)
    if (end <= cursor) return CalendarAssistantDraft.Rejected.NoRoom
    return assistantChange(CalendarAssistantIntent.Add(title, cursor, end), workspace, request.date)
}

/** Calendar events use saved civil clocks; resolved travel also blocks its real elapsed interval. */
internal fun assistantBreakFitsClock(
    event: Event,
    snapshot: SavedDayQuestionSnapshot,
    zone: java.time.ZoneId,
    now: java.time.Instant,
    minutes: Long,
): Boolean = assistantSlotFitsClock(event, snapshot, zone, now, java.time.Duration.ofMinutes(minutes))

internal fun assistantSlotFitsClock(
    event: Event,
    snapshot: SavedDayQuestionSnapshot,
    zone: java.time.ZoneId,
    now: java.time.Instant,
    duration: java.time.Duration,
): Boolean {
    val localStart = event.date.atTime(event.start)
    val localEnd = event.date.atTime(event.end ?: return false)
    val start = localStart.toInstant(zone.rules.getValidOffsets(localStart).singleOrNull() ?: return false)
    val end = localEnd.toInstant(zone.rules.getValidOffsets(localEnd).singleOrNull() ?: return false)
    if (start < now || end != start.plus(duration)) return false
    return snapshot.timeline.entries.none { (saved, timing) ->
        if (saved.id == event.id) return@none false
        when (timing) {
            is TravelIntervalStorage.Read.Resolved ->
                timing.interval.start.instant < end && start < timing.interval.end.instant
            TravelIntervalStorage.Read.Invalid -> saved.date <= event.date.plusDays(2)
            TravelIntervalStorage.Read.Legacy ->
                saved.date < event.date && (saved.end == null || saved.end <= saved.start)
        }
    }
}

/** Reorganizes only ordinary same-day items; never computes or claims a travel route. */
internal fun assistantReplan(
    workspace: CalendarWorkspace, date: LocalDate, notBefore: LocalTime,
): List<AssistantChange> {
    if (date !in workspace.trip.start..workspace.trip.end || workspace.trip.demo) return emptyList()
    val events = workspace.calendar.events.filter { it.date == date }.sortedBy(Event::start)
    if (events.isEmpty() || events.any { it.end == null || it.end <= it.start }) return emptyList()
    val flexible = events.filter { !it.locked && it.id !in workspace.eventsWithTimingRecord &&
        it.category !in setOf(Category.TRANSIT, Category.STAY) && it.start >= notBefore }
    if (flexible.isEmpty()) return emptyList()
    var next = maxOf(notBefore, events.first().start)
    val occupied = events.toMutableList()
    val changes = mutableListOf<AssistantChange>()
    for (event in flexible) {
        val duration = ChronoUnit.NANOS.between(event.start, checkNotNull(event.end))
        // The first fitting earlier position wins; other original events are treated as occupied.
        var start = next
        val others = occupied.filter { it.id != event.id }.sortedBy(Event::start)
        for (other in others) {
            if (start.plusNanos(duration) > start && start.plusNanos(duration) <= other.start) break
            start = maxOf(start, checkNotNull(other.end))
        }
        val end = start.plusNanos(duration)
        val updated = event.copy(start = start, end = end)
        if (start < event.start && end > start && validate(updated, others) == null) {
            changes.add(AssistantChange(event, updated, workspace.calendar.revision))
            occupied.removeAll { it.id == event.id }
            occupied.add(updated)
            next = end
        } else {
            next = maxOf(next, checkNotNull(event.end))
        }
    }
    return changes
}
