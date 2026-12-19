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

@OptIn(ExperimentalCoroutinesApi::class)
class TripHomeViewModelTest {
    private val dispatcher=StandardTestDispatcher()
    private val date=LocalDate.of(2027,5,1)
    private val trip=Trip(title="Barcelona",destinations="Barcelona",start=date,end=date.plusDays(3))
    private class Repo:TripHomeRepository{
        val items=mutableListOf<Trip>()
        var fail=false
        var creates=0
        var invalidLegacy = false
        var recoveryReads = 0
        override fun load(): List<Trip> {
            if (invalidLegacy) throw LegacyTripRecordUnreadable(IllegalArgumentException())
            return items.toList()
        }
        override fun loadExistingWithoutCleanup(): List<Trip> {
            recoveryReads++
            return items.toList()
        }
        override fun create(trip:Trip):Boolean{
            creates++
            if(fail)return false
            items.add(trip);return true
        }
        override fun edit(trip:Trip):Boolean{
            if(fail)return false
            val index=items.indexOfFirst{it.id==trip.id}
            if(index<0)return false
            items[index]=trip;return true
        }
        override fun delete(id:String)=!fail&&items.removeAll{it.id==id}
        override fun demo():Trip=error("Sample must be explicitly requested")
    }
    private class Selection(var id:String?=null):TripSelection{
        override fun read()=id
        override fun write(id:String?){this.id=id}
    }
    @Before fun setup(){Dispatchers.setMain(dispatcher)}
    @After fun cleanup(){Dispatchers.resetMain()}
    @Test fun reopensActualSelectedTrip()=runTest(dispatcher){
        val repo=Repo().apply{items.add(trip)}
        val model=TripHomeViewModel(repo,Selection(trip.id),dispatcher)
        model.load();advanceUntilIdle()
        assertEquals(trip,model.state.value.active)
        assertEquals(listOf(trip),model.state.value.trips)
    }
    @Test fun malformedLegacyBackupDoesNotHideTripsAlreadyInRoom()=runTest(dispatcher){
        val repo=Repo().apply{items.add(trip);invalidLegacy=true}
        val selection=Selection(trip.id)
        val model=TripHomeViewModel(repo,selection,dispatcher)
        model.load();advanceUntilIdle()
        assertEquals(listOf(trip),model.state.value.trips)
        assertEquals(trip,model.state.value.active)
        assertEquals(1,repo.recoveryReads)
        assertEquals(0,repo.creates)
        assertTrue(model.state.value.error.contains("has not") || model.state.value.error.contains("not changed"))
    }
    @Test fun malformedLegacyBackupDoesNotPretendEmptyDatabaseIsRecovery()=runTest(dispatcher){
        val repo=Repo().apply{invalidLegacy=true}
        val model=TripHomeViewModel(repo,Selection(),dispatcher)
        model.load();advanceUntilIdle()
        assertNull(model.state.value.trips)
        assertTrue(model.state.value.error.contains("older preview backup"))
        assertEquals(0,repo.creates)
    }
    @Test fun malformedSelectionDoesNotHideSavedTripsOrRewritePreference()=runTest(dispatcher){
        val repo=Repo().apply{items.add(trip)}
        val selection=object:TripSelection {
            override fun read():String?=throw ClassCastException()
            override fun write(id:String?)=error("Recovery must not change the preference")
        }
        val model=TripHomeViewModel(repo,selection,dispatcher)
        model.load();advanceUntilIdle()
        assertEquals(listOf(trip),model.state.value.trips)
        assertNull(model.state.value.active)
        assertEquals(0,repo.creates)
    }
    @Test fun createsOneTripDespiteRapidSecondTap()=runTest(dispatcher){
        val repo=Repo();val selection=Selection();val model=TripHomeViewModel(repo,selection,dispatcher)
        model.load();advanceUntilIdle()
        model.newTrip(date)
        val candidate=model.state.value.draft!!.copy(title="Barcelona",destinations="Barcelona")
        model.save(candidate);model.save(candidate);advanceUntilIdle()
        assertEquals(1,repo.creates)
        assertEquals(candidate,model.state.value.active)
        assertEquals(candidate.id,selection.id)
        assertNull(model.state.value.draft)
    }
    @Test fun failedSaveRetainsDraftAndDoesNotSelect()=runTest(dispatcher){
        val repo=Repo().apply{fail=true};val model=TripHomeViewModel(repo,Selection(),dispatcher)
        model.load();advanceUntilIdle()
        model.newTrip(date)
        val candidate=model.state.value.draft!!.copy(title="Barcelona",destinations="Barcelona")
        model.save(candidate);advanceUntilIdle()
        assertNotNull(model.state.value.draft)
        assertNull(model.state.value.active)
        assertTrue(model.state.value.error.isNotBlank())
        assertFalse(model.state.value.busy)
    }
    @Test fun editsAndDeletesOnlyRequestedTrip()=runTest(dispatcher){
        val other=trip.copy(id="other",title="Lisbon")
        val repo=Repo().apply{items.add(trip);items.add(other)}
        val selection=Selection()
        val model=TripHomeViewModel(repo,selection,dispatcher)
        model.load();advanceUntilIdle()
        model.editDraft(trip)
        val changed=trip.copy(title="Barcelona edited")
        model.save(changed);advanceUntilIdle()
        assertEquals(changed,model.state.value.active)
        model.select(null)
        model.requestDelete(changed);model.deleteConfirmed();advanceUntilIdle()
        assertEquals(listOf(other),model.state.value.trips)
        assertNull(model.state.value.deleting)
        assertNull(selection.id)
    }
}
