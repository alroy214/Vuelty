package com.vuelty.travel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime

enum class CalendarAction { MOVE, RESIZE, EDIT, DELETE, HISTORY, SAVE_STAY, DELETE_STAY, REVIEWED_VISIT, REVIEWED_VISIT_EDIT, REVIEWED_WALK_ADD, REVIEWED_WALK_REMOVE, BOOKING_TEXT_ADD, OVERNIGHT, GUIDE_WEEK }
data class CalendarCompletion(val action:CalendarAction,val date:LocalDate?=null)
data class CalendarUiState(
    val workspace:CalendarWorkspace?=null,
    val busy:Boolean=false,
    val loadError:Boolean=false,
    val canUndo:Boolean=false,
    val canRedo:Boolean=false,
    val notice:String?=null,
    val completion:CalendarCompletion?=null
)

/** Lifecycle-owned calendar state. Only this owner may mutate its transaction store. */
class CalendarViewModel(
    private val tripId:String,
    private val repository:CalendarWorkspaceRepository,
    private val io:CoroutineDispatcher=Dispatchers.IO
):ViewModel(){
    private val mutableState=MutableStateFlow(CalendarUiState())
    val state:StateFlow<CalendarUiState> = mutableState.asStateFlow()
    private var store:CalendarStore?=null

    fun load(){
        if(state.value.busy)return
        mutableState.value=state.value.copy(busy=true,loadError=false)
        viewModelScope.launch {
            try {
                val fresh=withContext(io){repository.workspace(tripId)}
                if(store?.snapshot!=fresh.calendar)store=newStore(fresh.calendar)
                mutableState.value=state.value.copy(workspace=fresh,canUndo=store?.canUndo==true,canRedo=store?.canRedo==true)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){mutableState.value=state.value.copy(loadError=true,notice="Could not open this trip.")}
            finally{mutableState.value=state.value.copy(busy=false)}
        }
    }
    private fun newStore(snapshot:CalendarSnapshot)=CalendarStore(snapshot,{next,protectedIds->
        repository.persist(tripId,next,protectedIds)
    })
    fun consumeFeedback(){mutableState.value=state.value.copy(notice=null,completion=null)}

    fun apply(change:CalendarChangeSet,action:CalendarAction,date:LocalDate?=null){
        transact(action,date){current->current.apply(change)}
    }
    internal fun applyManualClockEdit(
        change: CalendarChangeSet, action: CalendarAction, date: LocalDate?,
        write: (CalendarSnapshot, Set<String>) -> Boolean,
    ) {
        transact(action, date) { current -> current.apply(change, write) }
    }

    internal fun applyGoogleCalendarInbound(
        approval: GoogleCalendarInboundApproval, write: (CalendarSnapshot) -> Boolean,
    ) {
        val active = state.value.workspace ?: return
        if (active.trip != approval.trip || active.calendar.revision != approval.revision) return
        val change = CalendarChangeSet(approval.revision, upserts = approval.events)
        transact(CalendarAction.EDIT, approval.events.minOfOrNull { it.date }) { current ->
            current.apply(change) { next, protectedIds -> protectedIds.isEmpty() && write(next) }
        }
    }
    internal fun applyLocalResize(change: CalendarChangeSet, write: (CalendarSnapshot) -> Boolean) {
        transact(CalendarAction.RESIZE, null) { current ->
            current.apply(change) { next, protectedIds -> protectedIds.isEmpty() && write(next) }
        }
    }

    internal fun applyOvernightTiming(change: OvernightTimingChange, realRepository: TripRepository) {
        if (change.trip.id != tripId || realRepository !== repository) return
        transact(CalendarAction.OVERNIGHT, null) { current ->
            realRepository.applyOvernightTiming(current, change)
        }
    }

    fun history(revision:Long,undo:Boolean){
        transact(CalendarAction.HISTORY,null){current->if(undo)current.undo(revision,true)else current.redo(revision,true)}
    }
    private fun transact(action:CalendarAction,date:LocalDate?,operation:(CalendarStore)->CalendarResult){
        val current=store?:return
        val workspace=state.value.workspace?:return
        if(state.value.busy||state.value.loadError)return
        mutableState.value=state.value.copy(busy=true,notice=null,completion=null)
        viewModelScope.launch {
            try{
                when(val result=withContext(io){operation(current)}){
                    is CalendarResult.Applied->{
                        val updated = if (action == CalendarAction.OVERNIGHT || action == CalendarAction.HISTORY) {
                            val fresh = withContext(io) { repository.workspace(tripId) }
                            val same = fresh.calendar.revision == current.snapshot.revision &&
                                fresh.calendar.events.toSet() == current.snapshot.events.toSet()
                            if (!same) store = newStore(fresh.calendar)
                            if (same) fresh.copy(calendar = current.snapshot) else fresh
                        } else workspace.copy(calendar = result.snapshot)
                        mutableState.value=state.value.copy(workspace=updated,canUndo=store?.canUndo==true,
                            canRedo=store?.canRedo==true,notice="Saved on this device",
                            completion=CalendarCompletion(action,date))
                    }
                    is CalendarResult.Rejected->{
                        // An external writer may have advanced the revision. Never retry a stale proposal automatically.
                        val fresh=withContext(io){repository.workspace(tripId)}
                        if(fresh.calendar!=current.snapshot)store=newStore(fresh.calendar)
                        mutableState.value=state.value.copy(workspace=fresh,canUndo=store?.canUndo==true,canRedo=store?.canRedo==true,notice=result.reason)
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){mutableState.value=state.value.copy(notice="Could not save the change. Reload the trip before retrying.",loadError=true)}
            finally{mutableState.value=state.value.copy(busy=false)}
        }
    }

    /** Runs after the user confirms the one frozen visit in Preview. Never retries a stale review. */
    internal fun applyReviewedGardenVisit(
        approval: ReviewedGardenVisit,
        persist: (ReviewedGardenVisit) -> ReviewedVisitWrite,
    ) {
        if (approval.day.tripId != tripId) return
        reviewedVisitChange(CalendarAction.REVIEWED_VISIT, approval.day.date, approval.day.revision) { persist(approval) }
    }

    internal fun applyReviewedNantesGardenSlot(approval: ReviewedNantesGardenSlot, persist: () -> ReviewedVisitWrite) {
        if (approval.day.tripId != tripId) return
        reviewedVisitChange(CalendarAction.REVIEWED_VISIT, approval.day.date, approval.day.revision, persist)
    }

    internal fun applyImportedBooking(
        approval: ApprovedBookingImport, persist: (ApprovedBookingImport) -> ReviewedVisitWrite,
    ) {
        if (approval.trip.id != tripId) return
        reviewedVisitChange(CalendarAction.BOOKING_TEXT_ADD, approval.draft.date, approval.revision) { persist(approval) }
    }

    internal fun applyReviewedWalkPair(approval: ReviewedParisWalkPair, persist: () -> ReviewedVisitWrite) {
        if (approval.day.tripId != tripId) return
        reviewedVisitChange(CalendarAction.REVIEWED_WALK_ADD, approval.day.date, approval.day.revision, persist)
    }

    internal fun removeReviewedWalkPair(date: LocalDate, revision: Long, persist: () -> ReviewedVisitWrite) =
        reviewedVisitChange(CalendarAction.REVIEWED_WALK_REMOVE, date, revision, persist)

    internal fun applyReviewedGardenEdit(
        date: LocalDate,
        revision: Long,
        start: LocalTime,
        end: LocalTime,
        persist: (LocalTime, LocalTime) -> ReviewedVisitWrite,
    ) = reviewedVisitChange(CalendarAction.REVIEWED_VISIT_EDIT, date, revision) { persist(start, end) }

    private fun reviewedVisitChange(
        action: CalendarAction,
        date: LocalDate,
        revision: Long,
        persist: () -> ReviewedVisitWrite,
    ) {
        val previous = state.value
        if (previous.busy || previous.loadError || previous.workspace?.calendar?.revision != revision) return
        val editing = action == CalendarAction.REVIEWED_VISIT_EDIT
        mutableState.value = previous.copy(busy = true, notice = null, completion = null)
        viewModelScope.launch {
            try {
                val (result, fresh) = withContext(io) {
                    persist() to repository.workspace(tripId)
                }
                if (store?.snapshot != fresh.calendar) store = newStore(fresh.calendar)
                val saved = result == ReviewedVisitWrite.SAVED || result == ReviewedVisitWrite.ALREADY_SAVED
                mutableState.value = state.value.copy(
                    workspace = fresh,
                    canUndo = store?.canUndo == true,
                    canRedo = store?.canRedo == true,
                    notice = when (result) {
                        ReviewedVisitWrite.SAVED -> when (action) {
                            CalendarAction.REVIEWED_WALK_ADD -> "Both visits and the walk were added to this trip."
                            CalendarAction.REVIEWED_WALK_REMOVE -> "Both visits and the walk were removed from this trip."
                            CalendarAction.REVIEWED_VISIT_EDIT -> "Visit time changed. The original source remains as history."
                            CalendarAction.BOOKING_TEXT_ADD -> "Added as an unverified plan on this device."
                            else -> "Visit added to this trip on this device."
                        }
                        ReviewedVisitWrite.ALREADY_SAVED -> if (editing) "This visit already has those times."
                            else if (action == CalendarAction.REVIEWED_WALK_ADD) "This walking plan is already in your schedule."
                            else "This visit is already in your schedule."
                        ReviewedVisitWrite.CONFLICT -> when (action) {
                            CalendarAction.REVIEWED_WALK_ADD, CalendarAction.REVIEWED_WALK_REMOVE ->
                                "The walking plan could not be changed. Nothing else changed."
                            CalendarAction.BOOKING_TEXT_ADD ->
                                "Possible duplicate or a conflicting or unresolved time. Nothing was added."
                            else -> "Could not save this visit without a conflict. Nothing else changed."
                        }
                        ReviewedVisitWrite.STALE -> if (action == CalendarAction.BOOKING_TEXT_ADD)
                            "The trip changed. Review the imported plan again." else
                            "The review expired or the trip changed. Reopen the visit before retrying."
                    },
                    completion = if (saved) CalendarCompletion(action, date) else null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = state.value.copy(loadError = true, notice = "Could not verify the save. Reopen the trip before retrying.")
            } finally {
                mutableState.value = state.value.copy(busy = false)
            }
        }
    }

    /** Runs only after an explicit choice of the selected day's local time. */
    internal fun confirmPlannerZone(date: LocalDate, revision: Long, failure: String, persist: () -> Boolean) {
        val previous = state.value
        val workspace = previous.workspace ?: return
        if (previous.busy || previous.loadError || workspace.calendar.revision != revision ||
            date !in workspace.trip.start..workspace.trip.end
        ) return
        mutableState.value = previous.copy(busy = true, notice = null, completion = null)
        viewModelScope.launch {
            try {
                val (saved, fresh) = withContext(io) { persist() to repository.workspace(tripId) }
                if (store?.snapshot != fresh.calendar &&
                    (!saved || store?.acceptMetadataRevision(fresh.calendar) != true)
                ) store = newStore(fresh.calendar)
                mutableState.value = state.value.copy(
                    workspace = fresh,
                    canUndo = store?.canUndo == true,
                    canRedo = store?.canRedo == true,
                    notice = if (saved) null else failure,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = state.value.copy(notice = failure)
            } finally {
                mutableState.value = state.value.copy(busy = false)
            }
        }
    }

    fun saveStay(stay:Stay)=changeStay(CalendarAction.SAVE_STAY){repository.saveStay(tripId,stay)}
    fun deleteStay(id:String)=changeStay(CalendarAction.DELETE_STAY){repository.deleteStay(tripId,id)}
    private fun changeStay(action:CalendarAction,operation:()->Boolean){
        if(state.value.busy||state.value.workspace==null||state.value.loadError)return
        mutableState.value=state.value.copy(busy=true,notice=null,completion=null)
        viewModelScope.launch{
            try{
                val (saved,fresh)=withContext(io){operation() to repository.workspace(tripId)}
                if(store?.snapshot!=fresh.calendar)store=newStore(fresh.calendar)
                mutableState.value=state.value.copy(workspace=fresh,canUndo=store?.canUndo==true,canRedo=store?.canRedo==true,notice=if(saved)"Stay saved" else "Could not change stay. Review trip dates and existing stays.",completion=if(saved)CalendarCompletion(action)else null)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){mutableState.value=state.value.copy(notice="Could not verify the stay change. Reload the trip before retrying.",loadError=true)}
            finally{mutableState.value=state.value.copy(busy=false)}
        }
    }

    companion object{
        fun factory(tripId:String,repository:CalendarWorkspaceRepository):ViewModelProvider.Factory=object:ViewModelProvider.Factory{
            @Suppress("UNCHECKED_CAST")
            override fun <T:ViewModel> create(modelClass:Class<T>):T{
                require(modelClass==CalendarViewModel::class.java)
                return CalendarViewModel(tripId,repository) as T
            }
        }
    }
}
