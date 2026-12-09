package com.vuelty.travel

import java.time.LocalDate
import java.math.BigDecimal
import java.util.Currency
import java.util.UUID

data class Trip(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val destinations: String,
    val start: LocalDate,
    val end: LocalDate,
    val travelers: Int = 1,
    val budget: String = "",
    val currency: String = "EUR",
    val interests: String = "",
    val pace: String = "Balanced",
    val demo: Boolean = false
)
data class Stay(val id: String = UUID.randomUUID().toString(), val name: String, val checkIn: LocalDate, val checkOut: LocalDate, val address: String = "", val reference: String = "")

fun validateTrip(trip: Trip): String? = when {
    trip.title.isBlank() -> "Enter a trip name."
    trip.destinations.isBlank() -> "Enter at least one destination."
    trip.end < trip.start -> "End date must not precede the start."
    trip.travelers !in 1..99 -> "Enter 1–99 travelers."
    trip.budget.isNotBlank() && (trip.budget.toBigDecimalOrNull()?.let { it >= BigDecimal.ZERO } != true) -> "Enter a nonnegative budget."
    runCatching { Currency.getInstance(trip.currency) }.isFailure -> "Enter a valid three-letter currency."
    trip.pace !in listOf("Relaxed","Balanced","Intensive","Social","Custom") -> "Choose a travel pace."
    else -> null
}
fun validateStay(stay: Stay, trip: Trip, stays: List<Stay>): String? = when {
    stay.name.isBlank() -> "Enter accommodation name."
    stay.checkOut <= stay.checkIn -> "Checkout must follow check-in."
    stay.checkIn < trip.start || stay.checkOut > trip.end.plusDays(1) -> "Stay must be within the trip."
    stays.any { it.id != stay.id && stay.checkIn < it.checkOut && it.checkIn < stay.checkOut } -> "This stay overlaps an existing stay."
    else -> null
}
