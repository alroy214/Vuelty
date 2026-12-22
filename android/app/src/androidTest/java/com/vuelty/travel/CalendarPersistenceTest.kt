package com.vuelty.travel

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CalendarPersistenceTest {
    private val context:Context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val name="workspace-test-"+UUID.randomUUID()
    private lateinit var db:TravelDatabase
    private lateinit var repo:TripRepository
    private val day=LocalDate.of(2027,5,1)
    private fun trip()=Trip(title="Barcelona",destinations="Barcelona",start=day,end=day.plusDays(3))
    private fun event()=Event(title="Museum",date=day,start=LocalTime.of(10,0),end=LocalTime.of(11,0),category=Category.SIGHTSEEING)
    private fun open(){
        db=Room.databaseBuilder(context,TravelDatabase::class.java,name).build()
        repo=TripRepository(db.travelDao())
    }
    @Before fun setup(){open()}
    @After fun cleanup(){db.close();context.deleteDatabase(name)}
    @Test fun realTripSurvivesCloseAndReopen(){
        val t=trip();val e=event();val stay=Stay(name="Hotel",checkIn=day,checkOut=day.plusDays(2))
        assertTrue(repo.create(t))
        assertTrue(repo.persist(t.id,CalendarSnapshot(1,listOf(e))))
        assertTrue(repo.saveStay(t.id,stay))
        db.close();open()
        val restored=repo.workspace(t.id)
        assertEquals(t,restored.trip)
        assertEquals(CalendarSnapshot(1,listOf(e)),restored.calendar)
        assertEquals(listOf(stay),restored.stays)
    }
    @Test fun independentTripsAndStaleRevision(){
        val a=trip();val b=trip();val e=event()
        assertTrue(repo.create(a));assertTrue(repo.create(b))
        assertTrue(repo.persist(a.id,CalendarSnapshot(1,listOf(e))))
        assertTrue(repo.persist(b.id,CalendarSnapshot(1,listOf(e.copy(title="Other museum")))))
        assertFalse(repo.persist(a.id,CalendarSnapshot(1,emptyList())))
        assertEquals(listOf(e),repo.workspace(a.id).calendar.events)
        assertEquals("Other museum",repo.workspace(b.id).calendar.events.single().title)
        assertTrue(repo.delete(a.id))
        assertEquals(1,repo.workspace(b.id).calendar.events.size)
    }
    @Test fun invalidChangeDoesNotAdvanceRevisionOrAlterEvents(){
        val t=trip();val e=event()
        assertTrue(repo.create(t))
        assertTrue(repo.persist(t.id,CalendarSnapshot(1,listOf(e))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(e,e))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(e.copy(date=t.end.plusDays(1))))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(e.copy(title="")))))
        assertEquals(CalendarSnapshot(1,listOf(e)),repo.workspace(t.id).calendar)
    }
    @Test fun directWritesCannotAlterOrRemoveProtectedBookingWithoutApproval(){
        val t=trip()
        val booking=event().copy(locked=true)
        val unrelated=event().copy(title="Lunch",start=LocalTime.NOON,end=LocalTime.of(13,0))
        assertTrue(repo.create(t))
        val original=CalendarSnapshot(1,listOf(booking,unrelated))
        assertTrue(repo.persist(t.id,original))
        val changed=booking.copy(locked=false,notes="Changed by planner")
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(changed,unrelated))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(unrelated)),setOf(unrelated.id)))
        assertEquals(original,repo.workspace(t.id).calendar)
        assertTrue(repo.persist(t.id,CalendarSnapshot(2,listOf(booking,unrelated.copy(notes="Updated")))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(2,listOf(changed)),setOf(booking.id)))
        assertTrue(repo.persist(t.id,CalendarSnapshot(3,listOf(unrelated)),setOf(booking.id)))
        db.close();open()
        assertEquals(CalendarSnapshot(3,listOf(unrelated)),repo.workspace(t.id).calendar)
    }
    @Test fun competingWritesFromSameRevisionOnlyOneWins(){
        val t=trip();assertTrue(repo.create(t))
        val pool=Executors.newFixedThreadPool(2)
        val gate=CountDownLatch(1)
        try{
            val jobs=(1..2).map{index->pool.submit<Boolean>{
                check(gate.await(5,TimeUnit.SECONDS))
                repo.persist(t.id,CalendarSnapshot(1,listOf(event().copy(title="Option "+index))))
            }}
            gate.countDown()
            assertEquals(1,jobs.count{it.get(15,TimeUnit.SECONDS)})
            assertEquals(1L,repo.workspace(t.id).calendar.revision)
            assertEquals(1,repo.workspace(t.id).calendar.events.size)
        }finally{pool.shutdownNow()}
    }
    @Test fun changedTripInvalidatesOldCalendarProposal(){
        val t=trip();assertTrue(repo.create(t))
        assertTrue(repo.edit(t.copy(end=t.end.plusDays(1))))
        assertFalse(repo.persist(t.id,CalendarSnapshot(1,listOf(event()))))
        assertEquals(1L,repo.workspace(t.id).calendar.revision)
    }
}
