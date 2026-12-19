package com.vuelty.travel

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

internal const val MAX_BOOKING_TEXT_LENGTH = 900
internal const val MAX_BOOKING_TITLE_LENGTH = 100

internal data class BookingTextFields(
    val title: String,
    val date: String,
    val start: String,
    val end: String,
    val zone: String,
)

internal data class BookingTextDraft(val title: String, val date: LocalDate, val timing: TravelInterval) {
    fun possibleDuplicate(events: List<Event>): Boolean = events.any {
        it.date == date && it.start == timing.start.localTime.toLocalTime() &&
            comparableTitle(it.title) == comparableTitle(title)
    }
}

internal enum class BookingScheduleConflict { OVERLAP, UNKNOWN_TIMING }

/** Timing facts from the same Room snapshot as the calendar displayed in Import. */
class BookingScheduleRead internal constructor(
    private val facts: List<Pair<LocalDate, TravelInterval?>>,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is BookingScheduleRead && facts == other.facts)

    override fun hashCode(): Int = facts.hashCode()

    internal fun conflict(draft: BookingTextDraft): BookingScheduleConflict? = when {
        facts.any { (_, timing) -> timing?.overlaps(draft.timing) == true } -> BookingScheduleConflict.OVERLAP
        // Preserve the writer's conservative bounds for legacy or malformed timing.
        facts.any { (date, timing) -> timing == null && date <= draft.date.plusDays(2) } ->
            BookingScheduleConflict.UNKNOWN_TIMING
        else -> null
    }
}

internal fun isCanonicalBookingId(value: String): Boolean =
    runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal const val PASTED_BOOKING_NOTES = "Source: user-pasted text (unverified)."
internal const val ICS_BOOKING_NOTES = "Source: user-selected local calendar file (unverified)."

enum class UnverifiedBookingSource(internal val notes: String) {
    PASTED_TEXT(PASTED_BOOKING_NOTES),
    LOCAL_ICS(ICS_BOOKING_NOTES),
}

internal class ApprovedBookingImport private constructor(
    val trip: Trip, val revision: Long, val draft: BookingTextDraft, val eventId: String,
    val source: UnverifiedBookingSource,
) {
    companion object {
        fun freeze(workspace: CalendarWorkspace, draft: BookingTextDraft,
            source: UnverifiedBookingSource): ApprovedBookingImport =
            ApprovedBookingImport(workspace.trip, workspace.calendar.revision, draft, UUID.randomUUID().toString(), source)
    }
}

private val bookingTitleSpaces = Regex("""[\s\p{Zs}]+""")

private fun comparableTitle(title: String): String =
    Normalizer.normalize(title, Normalizer.Form.NFC)
        .replace(bookingTitleSpaces, " ").trim().lowercase(Locale.ROOT)

private val fieldNames = setOf("title", "date", "start", "end", "zone")
private val dateSyntax = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}""")
private val clockSyntax = Regex("""(?:[01][0-9]|2[0-3]):[0-5][0-9]""")

/** Accept exactly one block of known, explicit fields. Never infer a date, clock, duration or zone. */
internal fun parseBookingTextFields(text: String): BookingTextFields? {
    if (text.length !in 1..MAX_BOOKING_TEXT_LENGTH) return null
    val rows = text.lines().filterNot(String::isBlank)
    if (rows.size != fieldNames.size) return null
    val fields = mutableMapOf<String, String>()
    for (row in rows) {
        val colon = row.indexOf(':')
        if (colon <= 0) return null
        val name = row.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = row.substring(colon + 1).trim()
        if (name !in fieldNames || value.isEmpty() || fields.put(name, value) != null) return null
    }
    return BookingTextFields(fields.getValue("title"), fields.getValue("date"), fields.getValue("start"),
        fields.getValue("end"), fields.getValue("zone"))
}

internal enum class BookingTextIssue { TITLE, DATE, OUTSIDE_TRIP, CLOCKS, ZONE, DST }

internal sealed interface BookingTextValidation {
    data class Invalid(val issue: BookingTextIssue) : BookingTextValidation
    data class Ready(val draft: BookingTextDraft) : BookingTextValidation
}

internal fun validateBookingTextFields(fields: BookingTextFields, trip: Trip): BookingTextValidation {
    fun invalid(issue: BookingTextIssue) = BookingTextValidation.Invalid(issue)
    val title = fields.title.trim()
    if (title.length !in 1..MAX_BOOKING_TITLE_LENGTH || title.any { it.isISOControl() }) {
        return invalid(BookingTextIssue.TITLE)
    }
    val date = fields.date.trim().takeIf(dateSyntax::matches)?.let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    } ?: return invalid(BookingTextIssue.DATE)
    if (trip.demo || date !in trip.start..trip.end) return invalid(BookingTextIssue.OUTSIDE_TRIP)
    val start = fields.start.trim().takeIf(clockSyntax::matches)?.let(LocalTime::parse)
        ?: return invalid(BookingTextIssue.CLOCKS)
    val end = fields.end.trim().takeIf(clockSyntax::matches)?.let(LocalTime::parse)
        ?: return invalid(BookingTextIssue.CLOCKS)
    if (end <= start) return invalid(BookingTextIssue.CLOCKS)
    val zoneName = fields.zone.trim()
    if (zoneName != "UTC" && ('/' !in zoneName || zoneName !in ZoneId.getAvailableZoneIds())) {
        return invalid(BookingTextIssue.ZONE)
    }
    val zone = ZoneId.of(zoneName)
    val localStart = date.atTime(start)
    val localEnd = date.atTime(end)
    val startOffset = zone.rules.getValidOffsets(localStart).singleOrNull() ?: return invalid(BookingTextIssue.DST)
    val endOffset = zone.rules.getValidOffsets(localEnd).singleOrNull() ?: return invalid(BookingTextIssue.DST)
    if (localEnd.toInstant(endOffset) <= localStart.toInstant(startOffset)) return invalid(BookingTextIssue.DST)
    return BookingTextValidation.Ready(BookingTextDraft(title, date, TravelInterval(
        TravelEndpoint.resolve(localStart, zone, startOffset), TravelEndpoint.resolve(localEnd, zone, endOffset),
    )))
}
