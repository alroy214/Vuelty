package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Local form data only. No provider calls, device-zone inference or booking writes. */
internal data class TransportClockInput(val local: LocalDateTime?, val explicitOffset: ZoneOffset? = null)

/** A picker seed is not a selection; changing a clock invalidates its prior offset. */
internal data class ManualClockDraft(
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val offset: ZoneOffset? = null,
) {
    fun withDate(value: LocalDate) = if (date == value) this else copy(date = value, offset = null)
    fun withTime(value: LocalTime) = if (time == value) this else copy(time = value, offset = null)
    fun resolvedInput(): TransportClockInput =
        TransportClockInput(if (date == null || time == null) null else date.atTime(time), offset)
}

internal data class TransportOptionInput(val departure: TransportClockInput, val arrival: TransportClockInput)

internal enum class TransportClockField { FirstDeparture, FirstArrival, SecondDeparture, SecondArrival }

internal sealed interface TransportComparisonReview {
    data object Incomplete : TransportComparisonReview
    data object NotComparable : TransportComparisonReview
    data class OffsetRequired(val field: TransportClockField, val offsets: List<ZoneOffset>) : TransportComparisonReview
    data class InvalidClock(val field: TransportClockField) : TransportComparisonReview
    data class Ready(val comparison: ManualTransportDurationComparison) : TransportComparisonReview
}

/** The first invalid or unresolved clock is exposed to the UI, not silently normalized. */
internal fun reviewTransportInputs(
    origin: String, destination: String, originZone: ZoneId?, destinationZone: ZoneId?,
    date: LocalDate, first: TransportOptionInput, second: TransportOptionInput,
): TransportComparisonReview {
    val from = origin.trim()
    val to = destination.trim()
    if (from.isEmpty() || to.isEmpty() || originZone == null || destinationZone == null)
        return TransportComparisonReview.Incomplete
    if (from.equals(to, ignoreCase = true)) return TransportComparisonReview.NotComparable
    val inputs = listOf(first.departure, first.arrival, second.departure, second.arrival)
    if (inputs.any { it.local == null }) return TransportComparisonReview.Incomplete
    val clocks = inputs.mapIndexed { index, input ->
        val zone = if (index % 2 == 0) originZone else destinationZone
        val local = requireNotNull(input.local)
        val field = TransportClockField.entries[index]
        val offsets = zone.rules.getValidOffsets(local)
        if (offsets.size > 1 && input.explicitOffset == null)
            return TransportComparisonReview.OffsetRequired(field, offsets)
        resolveTransportClock(local, zone, input.explicitOffset) ?: return TransportComparisonReview.InvalidClock(field)
    }
    val firstSchedule = ManualTransportSchedule(from, to, clocks[0], clocks[1])
    val secondSchedule = ManualTransportSchedule(from, to, clocks[2], clocks[3])
    return compareTransportSchedule(firstSchedule, secondSchedule, date)?.let(TransportComparisonReview::Ready)
        ?: TransportComparisonReview.NotComparable
}
