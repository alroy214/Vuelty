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
        assertEquals(CalendarSnapshot(2,listOf(e)),restored.calendar)
        assertEquals(listOf(stay),restored.stays)
    }
    @Test fun actualStaySaveAndDeleteAdvanceOnlyRealMutationsAndRetireStaleCalendarProposal(){
        val t=trip();val other=trip()
        assertTrue(repo.create(t));assertTrue(repo.create(other))
        val stay=Stay(name="Original hotel",checkIn=day,checkOut=day.plusDays(2),
            address="Original address",reference="Original reference")
        assertTrue(repo.saveStay(t.id,stay))
        assertEquals(1L,repo.workspace(t.id).calendar.revision)
        assertTrue(repo.saveStay(t.id,stay))
        assertEquals(1L,repo.workspace(t.id).calendar.revision)
        assertFalse(repo.saveStay(t.id,Stay(name="Overlap",checkIn=day,checkOut=day.plusDays(1))))
        assertFalse(repo.saveStay(t.id,stay.copy(checkOut=day)))
        assertFalse(repo.deleteStay(t.id,"missing"))
        assertEquals(1L,repo.workspace(t.id).calendar.revision)
        assertEquals(listOf(stay),repo.stays(t.id))
        val edited=stay.copy(name="Edited hotel",address="Edited address",reference="Edited reference")
        val staleBeforeEdit=CalendarSnapshot(2,listOf(event()))
        assertTrue(repo.saveStay(t.id,edited))
        assertEquals(2L,repo.workspace(t.id).calendar.revision)
        assertFalse(repo.persist(t.id,staleBeforeEdit))
        assertEquals(listOf(edited),repo.stays(t.id))
        val staleBeforeDelete=CalendarSnapshot(3,listOf(event()))
        assertTrue(repo.deleteStay(t.id,stay.id))
        assertEquals(3L,repo.workspace(t.id).calendar.revision)
        assertFalse(repo.persist(t.id,staleBeforeDelete))
        assertFalse(repo.deleteStay(t.id,stay.id))
        assertEquals(3L,repo.workspace(t.id).calendar.revision)
        assertTrue(repo.workspace(t.id).calendar.events.isEmpty())
        assertTrue(repo.stays(t.id).isEmpty())
        assertEquals(0L,repo.workspace(other.id).calendar.revision)

        // An exhausted CAS cannot write or delete any actual lodging record.
        assertTrue(repo.saveStay(other.id,stay))
        assertEquals(1,db.travelDao().advance(other.id,1,Long.MAX_VALUE))
        assertFalse(repo.saveStay(other.id,edited))
        assertFalse(repo.deleteStay(other.id,stay.id))
        assertEquals(listOf(stay),repo.stays(other.id))
        assertEquals(Long.MAX_VALUE,repo.workspace(other.id).calendar.revision)
        db.close();open()
        assertEquals(3L,repo.workspace(t.id).calendar.revision)
        assertTrue(repo.stays(t.id).isEmpty())
        assertEquals(listOf(stay),repo.stays(other.id))
        assertEquals(Long.MAX_VALUE,repo.workspace(other.id).calendar.revision)
    }
    @Test fun ignoredStayWritesRollBackRevisionAndKeepExactLodgingRows(){
        val t=trip();assertTrue(repo.create(t))
        val stay=Stay(name="Hotel",checkIn=day,checkOut=day.plusDays(1),
            address="Original address",reference="Original reference")
        val sql=db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fixture_ignore_stay_insert BEFORE INSERT ON stays BEGIN SELECT RAISE(IGNORE); END")
        try{
            assertTrue(runCatching{repo.saveStay(t.id,stay)}.isFailure)
            assertEquals(0L,repo.workspace(t.id).calendar.revision)
            assertTrue(repo.stays(t.id).isEmpty())
        }finally{sql.execSQL("DROP TRIGGER fixture_ignore_stay_insert")}
        assertTrue(repo.saveStay(t.id,stay))
        assertEquals(1L,repo.workspace(t.id).calendar.revision)
        assertEquals(listOf(stay),repo.stays(t.id))

        val edited=stay.copy(name="Edited",address="Edited address",reference="Edited reference")
        // Cover both insert-side and update-side ORM upsert paths deterministically.
        sql.execSQL("CREATE TRIGGER fixture_ignore_stay_reinsert BEFORE INSERT ON stays BEGIN SELECT RAISE(IGNORE); END")
        sql.execSQL("CREATE TRIGGER fixture_ignore_stay_update BEFORE UPDATE ON stays BEGIN SELECT RAISE(IGNORE); END")
        try{
            assertTrue(runCatching{repo.saveStay(t.id,edited)}.isFailure)
            assertEquals(1L,repo.workspace(t.id).calendar.revision)
            assertEquals(listOf(stay),repo.stays(t.id))
        }finally{
            sql.execSQL("DROP TRIGGER fixture_ignore_stay_update")
            sql.execSQL("DROP TRIGGER fixture_ignore_stay_reinsert")
        }
        assertTrue(repo.saveStay(t.id,edited))
        assertEquals(2L,repo.workspace(t.id).calendar.revision)
        assertEquals(listOf(edited),repo.stays(t.id))

        sql.execSQL("CREATE TRIGGER fixture_ignore_stay_delete BEFORE DELETE ON stays BEGIN SELECT RAISE(IGNORE); END")
        try{
            assertTrue(runCatching{repo.deleteStay(t.id,stay.id)}.isFailure)
            assertEquals(2L,repo.workspace(t.id).calendar.revision)
            assertEquals(listOf(edited),repo.stays(t.id))
        }finally{sql.execSQL("DROP TRIGGER fixture_ignore_stay_delete")}
        assertTrue(repo.deleteStay(t.id,stay.id))
        assertEquals(3L,repo.workspace(t.id).calendar.revision)
        assertTrue(repo.stays(t.id).isEmpty())
        db.close();open()
        assertEquals(3L,repo.workspace(t.id).calendar.revision)
        assertTrue(repo.stays(t.id).isEmpty())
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
