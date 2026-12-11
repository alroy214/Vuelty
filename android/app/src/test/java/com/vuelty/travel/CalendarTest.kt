package com.vuelty.travel
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
class CalendarTest {
 @Test fun fourDayPagingUsesRealTripBlocksAndPreservesSelectionAtEdges() {
    val first = LocalDate.of(2026, 12, 11)
    val last = first.plusDays(5)
    val tail = first.plusDays(4)
    assertEquals((0L..3L).map(first::plusDays), calendarGridDays(first, last, first))
    assertEquals(listOf(tail, last), calendarGridDays(first, last, last))
    assertEquals(tail, stepCalendarGridDate(first, last, first, 1))
    assertEquals(last, stepCalendarGridDate(first, last, last, 1))
    assertEquals(first, stepCalendarGridDate(first, last, last, -1))
    assertEquals(listOf(first), calendarGridDays(first, first, first))
 }
 @Test fun importDoesNotInventArrival(){val e=parseText("Train to Vienna tomorrow at 14:00",LocalDate.of(2026,12,9))!!;assertEquals(LocalDate.of(2026,12,10),e.date);assertEquals(LocalTime.of(14,0),e.start);assertNull(e.end);assertEquals(Category.TRANSIT,e.category);assertEquals("Vienna",e.location)}
 @Test fun rejectsDuplicate(){val events=demoEvents();assertNotNull(validate(events.first().copy(id="new"),events))}
 @Test fun preservesIdentityOnEdit(){val e=demoEvents().first();assertNull(validate(e.copy(notes="test"),demoEvents()))}
}
