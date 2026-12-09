package com.vuelty.travel
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TripTest {
    private val start=LocalDate.of(2027,4,1)
    private val trip=Trip(title="Japan",destinations="Tokyo, Kyoto",start=start,end=start.plusDays(8))
    @Test fun validatesRealTrip(){
        assertNull(validateTrip(trip))
        assertNotNull(validateTrip(trip.copy(end=start.minusDays(1))))
        assertNotNull(validateTrip(trip.copy(destinations="")))
        assertNotNull(validateTrip(trip.copy(budget="-10")))
        assertNotNull(validateTrip(trip.copy(travelers=0)))
        assertNotNull(validateTrip(trip.copy(currency="NOPE")))
    }
    @Test fun allowsAdjacentStaysButRejectsOverlaps(){
        val a=Stay(name="Tokyo hotel",checkIn=start,checkOut=start.plusDays(3))
        val b=Stay(name="Kyoto hotel",checkIn=start.plusDays(3),checkOut=start.plusDays(9))
        assertNull(validateStay(a,trip,emptyList()))
        assertNull(validateStay(b,trip,listOf(a)))
        assertNotNull(validateStay(b.copy(checkIn=start.plusDays(2)),trip,listOf(a)))
        assertNotNull(validateStay(b.copy(checkOut=start.plusDays(10)),trip,listOf(a)))
        assertNull(validateStay(a.copy(address="Updated"),trip,listOf(a)))
    }
}
