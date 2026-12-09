package com.vuelty.travel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModelTest {
    private val dispatcher=StandardTestDispatcher()
    private val day=LocalDate.of(2027,5,1)
    private val trip=Trip(title="Barcelona",destinations="Barcelona",start=day,end=day.plusDays(3))
    private val event=Event(title="Museum",date=day,start=LocalTime.of(10,0),end=LocalTime.of(11,0),category=Category.SIGHTSEEING)
    private class Fake(private val trip:Trip):CalendarWorkspaceRepository{
        var snapshot=CalendarSnapshot(0,emptyList())
        var fail=false
        var writes=0
        var authorizedIds=emptySet<String>()
        override fun workspace(id:String)=CalendarWorkspace(trip,snapshot,emptyList())
        override fun stays(id:String)=emptyList<Stay>()
        override fun persist(id:String,snapshot:CalendarSnapshot,authorizedProtectedIds:Set<String>):Boolean{
            writes++
            authorizedIds=authorizedProtectedIds
            if(fail||snapshot.revision!=this.snapshot.revision+1)return false
            this.snapshot=snapshot
            return true
        }
        override fun saveStay(id:String,stay:Stay)=false
        override fun deleteStay(id:String,stayId:String)=false
    }
    @Before fun setup(){Dispatchers.setMain(dispatcher)}
    @After fun cleanup(){Dispatchers.resetMain()}

    @Test fun persistedChangePublishesStateAndHistory()=runTest(dispatcher){
        val repo=Fake(trip);val model=CalendarViewModel(trip.id,repo,dispatcher)
        model.load();advanceUntilIdle()
        model.apply(CalendarChangeSet(0,upserts=listOf(event)),CalendarAction.EDIT,day)
        advanceUntilIdle()
        assertEquals(repo.snapshot,model.state.value.workspace!!.calendar)
        assertEquals(CalendarCompletion(CalendarAction.EDIT,day),model.state.value.completion)
        assertTrue(model.state.value.canUndo)
        model.consumeFeedback()
        model.history(1,true);advanceUntilIdle()
        assertTrue(model.state.value.workspace!!.calendar.events.isEmpty())
        assertTrue(model.state.value.canRedo)
    }
    @Test fun explicitProtectionApprovalReachesRepository()=runTest(dispatcher){
        val booking=event.copy(locked=true)
        val repo=Fake(trip).apply{snapshot=CalendarSnapshot(1,listOf(booking))}
        val model=CalendarViewModel(trip.id,repo,dispatcher)
        model.load();advanceUntilIdle()
        model.apply(CalendarChangeSet(1,deletes=setOf(booking.id)),CalendarAction.DELETE)
        advanceUntilIdle()
        assertEquals(0,repo.writes)
        model.apply(CalendarChangeSet(1,deletes=setOf(booking.id),authorizedProtectedIds=setOf(booking.id)),CalendarAction.DELETE)
        advanceUntilIdle()
        assertEquals(1,repo.writes)
        assertEquals(setOf(booking.id),repo.authorizedIds)
        assertEquals(CalendarSnapshot(2,emptyList()),repo.snapshot)
    }
    @Test fun failedWriteNeverPublishesSuccess()=runTest(dispatcher){
        val repo=Fake(trip);val model=CalendarViewModel(trip.id,repo,dispatcher)
        model.load();advanceUntilIdle()
        repo.fail=true
        model.apply(CalendarChangeSet(0,upserts=listOf(event)),CalendarAction.EDIT)
        advanceUntilIdle()
        assertEquals(0L,model.state.value.workspace!!.calendar.revision)
        assertNull(model.state.value.completion)
        assertFalse(model.state.value.canUndo)
        assertFalse(model.state.value.busy)
        assertNotNull(model.state.value.notice)
    }
    @Test fun externalRevisionRefreshesWithoutRetryingStaleProposal()=runTest(dispatcher){
        val repo=Fake(trip);val model=CalendarViewModel(trip.id,repo,dispatcher)
        model.load();advanceUntilIdle()
        repo.snapshot=CalendarSnapshot(1,listOf(event.copy(title="External")))
        model.apply(CalendarChangeSet(0,upserts=listOf(event)),CalendarAction.EDIT)
        advanceUntilIdle()
        assertEquals(1,repo.writes)
        assertEquals("External",model.state.value.workspace!!.calendar.events.single().title)
        assertNull(model.state.value.completion)
    }
    @Test fun rapidSecondMutationDoesNotRaceFirst()=runTest(dispatcher){
        val repo=Fake(trip);val model=CalendarViewModel(trip.id,repo,dispatcher)
        model.load();advanceUntilIdle()
        model.apply(CalendarChangeSet(0,upserts=listOf(event)),CalendarAction.EDIT)
        model.apply(CalendarChangeSet(0,upserts=listOf(event.copy(title="Second"))),CalendarAction.EDIT)
        advanceUntilIdle()
        assertEquals(1,repo.writes)
        assertEquals("Museum",model.state.value.workspace!!.calendar.events.single().title)
    }
}
