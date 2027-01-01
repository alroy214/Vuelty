package com.vuelty.travel

import androidx.room.Entity
import androidx.room.ForeignKey
import org.json.JSONArray

/** Local-only edit history. Neither a remote write queue nor a new canonical baseline. */
@Entity(tableName="trip_checklist_operation",primaryKeys=["tripId","revision"],
    foreignKeys=[ForeignKey(entity=TripRow::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)])
internal data class TripChecklistOperationRow(val tripId:String,val revision:Long,val payload:String)

internal object TripChecklistLocalStorage {
    const val MAX_ROW_BYTES=100_000
    fun encode(o:TripChecklistCausalOverlay.Operation):TripChecklistOperationRow {
        fun cells(values:List<String>)=JSONArray().also{a->values.forEach{a.put(it)}}
        val a=JSONArray()
        listOf(o.tripId,o.incarnation.toString(),o.canonicalKey,o.basePayloadHash,o.anchorHash,o.remoteVersion,
            o.selectedFileId,o.selectionNonce,o.selectedScenario,o.revision.toString(),o.rowUid).forEach{a.put(it)}
        a.put(cells(o.baseCells));a.put(cells(o.previousCells));a.put(cells(o.editedCells))
        a.put(o.previousOperationKey?:org.json.JSONObject.NULL);a.put(o.operationKey)
        val raw=a.toString()
        require(raw.toByteArray(Charsets.UTF_8).size<=MAX_ROW_BYTES)
        return TripChecklistOperationRow(o.tripId,o.revision,raw)
    }
    fun decode(row:TripChecklistOperationRow):TripChecklistCausalOverlay.Operation {
        require(row.payload.toByteArray(Charsets.UTF_8).size<=MAX_ROW_BYTES)
        val a=JSONArray(row.payload);require(a.length()==16)
        fun s(i:Int)=a.get(i) as? String?:error("Invalid checklist operation")
        fun cells(i:Int)=a.getJSONArray(i).let{v->List(v.length()){v.get(it) as? String?:error("Invalid cell")}}
        val o=TripChecklistCausalOverlay.Operation(s(0),s(1).toLong(),s(2),s(3),s(4),s(5),s(6),s(7),s(8),
            s(9).toLong(),s(10),cells(11),cells(12),cells(13),if(a.isNull(14))null else s(14),s(15))
        require(encode(o)==row)
        return o
    }
    data class Snapshot(val context:TripChecklistCausalOverlay.Context,
        val operations:List<TripChecklistCausalOverlay.Operation>,val view:TripChecklistCausalOverlay.View)
    sealed interface State {
        data object Unavailable:State
        data object Held:State
        data class Ready(val snapshot:Snapshot):State
    }
    enum class Commit { SAVED, STALE, CANCELED }
}

/** Store lock covers binding lookup and the entire local Room transaction, never provider IO. */
internal class TripChecklistLocal(private val repo:TripRepository,private val bindings:GoogleTripBindingStore) {
    fun read(tripId:String):TripChecklistLocalStorage.State=try{
        bindings.withChecklistBinding(tripId,{TripChecklistLocalStorage.State.Held}){binding->repo.checklistState(tripId,binding)}
    }catch(c:kotlinx.coroutines.CancellationException){throw c}
    catch(_:Exception){TripChecklistLocalStorage.State.Held}
    fun commit(tripId:String,review:TripChecklistCausalOverlay.Review.Ready,active:()->Boolean)=
        bindings.withChecklistBinding(tripId,{TripChecklistLocalStorage.Commit.STALE}){binding->repo.commitChecklist(tripId,binding,review,active)}
    /** Forget remains a separate user action, even when canonical continuation is held.
     * Derive only from the actual private binding, release the binding lock before route access.
     * Corrupt/missing identity cannot authorize guessing a route. */
    fun rememberedRoute(tripId:String):GoogleRememberedRoute?=
        bindings.withChecklistBinding(tripId,{null}){binding->binding?.let{GoogleRememberedRoute.drive(it)}}
}
