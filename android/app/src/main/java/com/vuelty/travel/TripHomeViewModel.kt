package com.vuelty.travel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.DateTimeException
import org.json.JSONException

internal class LegacyTripRecordUnreadable(cause: Exception) : Exception(cause)

interface TripHomeRepository {
    fun load():List<Trip>
    fun loadExistingWithoutCleanup():List<Trip> = emptyList()
    fun create(trip:Trip):Boolean
    fun edit(trip:Trip):Boolean
    fun delete(id:String):Boolean
    fun demo():Trip
}
interface TripSelection {
    fun read():String?
    fun write(id:String?)
}
data class TripHomeState(
    val trips:List<Trip>?=null,
    val activeId:String?=null,
    val draft:Trip?=null,
    val deleting:Trip?=null,
    val error:String="",
    val busy:Boolean=false
){
    val active:Trip? get()=trips?.firstOrNull{it.id==activeId}
}

class TripHomeViewModel(
    private val repository:TripHomeRepository,
    private val selection:TripSelection,
    private val io:CoroutineDispatcher=Dispatchers.IO
):ViewModel(){
    private val mutableState=MutableStateFlow(TripHomeState())
    val state=mutableState.asStateFlow()

    fun load(){
        if(state.value.trips!=null||state.value.busy)return
        refresh()
    }
    fun refresh()=runOperation("Could not open saved trips. Your original data has not been deleted."){
        val (list, id, warning) = withContext(io) {
            var startupWarning = ""
            val trips = try {
                repository.load()
            } catch (error: LegacyTripRecordUnreadable) {
                repository.loadExistingWithoutCleanup().also {
                    if (it.isEmpty()) throw error
                    startupWarning = "An older preview backup could not be read. It was not changed."
                }
            }
            val selected = try {
                selection.read()
            } catch (_: ClassCastException) {
                // A stale preference is not a failure to open the trip database.
                null
            }
            Triple(trips, selected, startupWarning)
        }
        mutableState.value = state.value.copy(
            trips = list, activeId = list.firstOrNull { it.id == id }?.id, error = warning,
        )
    }
    fun select(trip:Trip?){
        if(state.value.busy)return
        setSelection(trip?.id)
    }
    /** The importer has already committed; reload stored rows without creating or migrating again. */
    internal fun openImportedTrip(tripId:String)=runOperation("Could not verify the trip save. Refresh before retrying."){
        val list=withContext(io){repository.loadExistingWithoutCleanup()}
        val imported=list.singleOrNull { it.id==tripId && !it.demo }
        mutableState.value=state.value.copy(trips=list)
        if(imported!=null){
            setSelection(imported.id)
        }else mutableState.value=state.value.copy(error="Could not verify the trip save. Refresh before retrying.")
    }

    private fun setSelection(id:String?){
        selection.write(id)
        mutableState.value=state.value.copy(activeId=id)
    }
    fun newTrip(today:LocalDate=LocalDate.now()){
        if(state.value.busy||state.value.trips==null)return
        mutableState.value=state.value.copy(draft=Trip(title="",destinations="",start=today,end=today.plusDays(3)),error="")
    }
    fun editDraft(trip:Trip){
        if(!state.value.busy)mutableState.value=state.value.copy(draft=trip,error="")
    }
    fun dismissDraft(){
        if(!state.value.busy)mutableState.value=state.value.copy(draft=null,error="")
    }
    fun requestDelete(trip:Trip){
        if(!state.value.busy)mutableState.value=state.value.copy(deleting=trip,error="")
    }
    fun dismissDelete(){
        if(!state.value.busy)mutableState.value=state.value.copy(deleting=null,error="")
    }
    fun save(changed:Trip){
        val draft=state.value.draft?:return
        if(changed.id!=draft.id)return
        val existing=state.value.trips.orEmpty().any{it.id==changed.id}
        runOperation("Could not verify the trip save. Refresh before retrying."){
            val (saved,list)=withContext(io){
                (if(existing)repository.edit(changed)else repository.create(changed)) to repository.load()
            }
            mutableState.value=state.value.copy(trips=list)
            if(saved){
                setSelection(changed.id)
                mutableState.value=state.value.copy(draft=null)
            }else mutableState.value=state.value.copy(error="Could not save trip. Check dates against existing events and stays.")
        }
    }
    fun deleteConfirmed(){
        val target=state.value.deleting?:return
        runOperation("Could not verify trip deletion. Refresh before retrying."){
            val (deleted,list)=withContext(io){repository.delete(target.id) to repository.load()}
            mutableState.value=state.value.copy(trips=list)
            if(deleted){
                if(state.value.activeId==target.id)setSelection(null)
                mutableState.value=state.value.copy(deleting=null)
            }else mutableState.value=state.value.copy(error="Could not delete trip.")
        }
    }
    fun createSample()=runOperation("Could not verify sample trip creation. Refresh before retrying."){
        val (sample,list)=withContext(io){repository.demo() to repository.load()}
        mutableState.value=state.value.copy(trips=list)
        setSelection(sample.id)
    }
    private fun runOperation(error:String,block:suspend ()->Unit){
        if(state.value.busy)return
        mutableState.value=state.value.copy(busy=true,error="")
        viewModelScope.launch{
            try{block()}
            catch(e:CancellationException){throw e}
            catch(e:LegacyTripRecordUnreadable){
                mutableState.value=state.value.copy(
                    error="Could not read an older preview backup. It has not been changed."
                )
            }
            catch(e:Exception){mutableState.value=state.value.copy(error=error)}
            finally{mutableState.value=state.value.copy(busy=false)}
        }
    }

    companion object{
        fun factory(context:Context,repository:TripRepository):ViewModelProvider.Factory{
            val app=context.applicationContext
            val prefs=app.getSharedPreferences("trip_selection",Context.MODE_PRIVATE)
            val source=object:TripHomeRepository{
                override fun load():List<Trip>{
                    repository.migrateLegacyIfNeeded {
                        try {
                            loadLegacy(app)
                        } catch (error: JSONException) {
                            throw LegacyTripRecordUnreadable(error)
                        } catch (error: DateTimeException) {
                            throw LegacyTripRecordUnreadable(error)
                        } catch (error: IllegalArgumentException) {
                            throw LegacyTripRecordUnreadable(error)
                        } catch (error: ClassCastException) {
                            throw LegacyTripRecordUnreadable(error)
                        }
                    }
                    return repository.trips()
                }
                override fun loadExistingWithoutCleanup() = repository.storedTripsWithoutCleanup()
                override fun create(trip:Trip)=repository.create(trip)
                override fun edit(trip:Trip)=repository.edit(trip)
                override fun delete(id:String)=repository.delete(id)
                override fun demo()=repository.demo()
            }
            val selected=object:TripSelection{
                override fun read()=prefs.getString("active",null)
                override fun write(id:String?){prefs.edit().putString("active",id).apply()}
            }
            return object:ViewModelProvider.Factory{
                @Suppress("UNCHECKED_CAST")
                override fun <T:ViewModel> create(modelClass:Class<T>):T{
                    require(modelClass==TripHomeViewModel::class.java)
                    return TripHomeViewModel(source,selected) as T
                }
            }
        }
    }
}
