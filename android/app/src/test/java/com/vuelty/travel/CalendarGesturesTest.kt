package com.vuelty.travel
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class CalendarGesturesTest {
    private val start=LocalDate.of(2027,5,1)
    private val trip=Trip(title="Test trip",destinations="Barcelona",start=start,end=start.plusDays(2))
    private val dates=(0L..3L).map{start.plusDays(it)}
    private val event=Event(title="Museum",date=start,start=LocalTime.of(10,0),end=LocalTime.of(11,30),category=Category.SIGHTSEEING)
    @Test fun countsInclusivePages(){
        assertEquals(1,tripPageCount(start,start))
        assertEquals(1,tripPageCount(start,start.plusDays(3)))
        assertEquals(2,tripPageCount(start,start.plusDays(4)))
    }
    @Test fun dragSnapsAndPreservesDurationAndIdentity(){
        val moved=proposedDrag(event,dates,0,98f,28f,100f,60f,trip)!!
        assertEquals(start.plusDays(1),moved.date)
        assertEquals(LocalTime.of(10,30),moved.start)
        assertEquals(LocalTime.of(12,0),moved.end)
        assertEquals(event.id,moved.id)
    }
    @Test fun protectedAndOutsideTripCannotMove(){
        assertNull(proposedDrag(event.copy(locked=true),dates,0,100f,0f,100f,60f,trip))
        assertNull(proposedDrag(event,dates,0,300f,0f,100f,60f,trip))
    }
    @Test fun dragClampsAtEndOfDayWithoutCrossingMidnight(){
        val moved=proposedDrag(event,dates,0,0f,2000f,100f,60f,trip)!!
        assertEquals(LocalTime.of(22,29),moved.start)
        assertEquals(LocalTime.of(23,59),moved.end)
    }
}
