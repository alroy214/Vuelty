package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime

/** Supplemental local information; presence means the user explicitly marked the plan complete. */
internal data class EventCompletion(
    val scheduledDate: LocalDate, val scheduledStart: LocalTime, val scheduledEnd: LocalTime?,
    val actualStart: LocalTime? = null, val actualEnd: LocalTime? = null,
    val actualStartDate: LocalDate? = null, val actualEndDate: LocalDate? = null,
) {
    fun withoutActual(): EventCompletion = copy(actualStart = null, actualEnd = null, actualStartDate = null, actualEndDate = null)

    fun encode(): String {
        val explicit = actualStartDate != null || actualEndDate != null
        val fields = listOf(if (explicit) "2" else "1", scheduledDate, scheduledStart, scheduledEnd, actualStart, actualEnd)
        return (if (explicit) fields + listOf(actualStartDate, actualEndDate) else fields)
            .joinToString("|") { it?.toString().orEmpty() }
    }

    companion object {
        fun fromPlanned(event: Event): EventCompletion = EventCompletion(event.date, event.start, event.end)

        fun decode(encoded: String): EventCompletion? {
            if (encoded.length !in 1..120) return null
            val fields = encoded.split('|')
            val explicit = fields.size == 8 && fields.first() == "2"
            if (!explicit && (fields.size != 6 || fields.first() != "1")) return null
            return runCatching {
                val date = LocalDate.parse(fields[1])
                val start = LocalTime.parse(fields[2])
                fun optional(index: Int) = fields[index].takeIf(String::isNotEmpty)?.let(LocalTime::parse)
                val first = optional(4)
                val last = optional(5)
                val firstDate = if (explicit) parseActualDate(fields[6]) ?: return null else null
                val lastDate = if (explicit) parseActualDate(fields[7]) ?: return null else null
                if ((first == null) != (last == null) || (explicit && first == null)) return null
                if (first != null && last != null &&
                    !validActualInterval(firstDate ?: date, first, lastDate ?: date, last)) return null
                if (first != null && (first.second != 0 || first.nano != 0 ||
                        last?.second != 0 || last?.nano != 0)) return null
                EventCompletion(date, start, optional(3), first, last, firstDate, lastDate).takeIf { it.encode() == encoded }
            }.getOrNull()
        }
    }
}

internal fun canRecordEventCompletion(event: Event): Boolean =
    !event.locked && event.category !in setOf(Category.STAY, Category.TRANSIT) &&
        !isReviewedParisWalkPairEvent(event.id) && reviewedVenueForEventId(event.id) == null &&
        !isNantesReviewedEvent(event.id) && !event.notes.startsWith("Wikivoyage guide listing.")

internal fun eventCompletionPrefix(tripId: String): String = "event-completion:1:${tripId.length}:$tripId:"
internal fun eventCompletionKey(tripId: String, eventId: String): String = eventCompletionPrefix(tripId) + eventId

internal fun parseActualClock(value: String): LocalTime? =
    value.takeIf { it.matches(Regex("[0-9]{2}:[0-9]{2}")) }
        ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

internal fun originalLocalSchedulePrefix(tripId: String): String = "original-schedule:1:${tripId.length}:$tripId:"
internal fun originalLocalScheduleKey(tripId: String, eventId: String): String = originalLocalSchedulePrefix(tripId) + eventId

internal fun parseActualDate(value: String): LocalDate? =
    value.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { it.year in 1..9999 }

internal fun validActualInterval(startDate: LocalDate, start: LocalTime, endDate: LocalDate, end: LocalTime): Boolean =
    endDate > startDate || (endDate == startDate && end > start)
