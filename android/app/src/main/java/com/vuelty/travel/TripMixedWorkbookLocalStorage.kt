package com.vuelty.travel

import org.json.JSONArray
import org.json.JSONObject

/** One append-only local workbook history, using the existing v11 table and trip revision.
 * A legacy CHECK prefix is revalidated and deterministically translated into the mixed chain;
 * the stored legacy rows are not rewritten. No provider write or migration is implied. */
internal object TripMixedWorkbookLocalStorage {
    private const val TAG="LOCAL_WORKBOOK/2"
    data class Base(val current:TripSyncCanonicalRead.Current,val incarnation:Long,val revision:Long,
        val binding:TripSyncIntegration.Binding,val accountKey:String?) {
        val context get()=TripWorkbookCausalReplay.Context(
            TripBudgetActualReview.Context(binding,incarnation,current.state.committedRevision,current.state.payloadHash,
                current.state.anchorHash,current.state.remoteVersion,accountKey,current.workbook),
            TripSyncCanonical.priorKey(current.state),revision)
        fun legacy(revision:Long)=TripChecklistCausalOverlay.Context(binding.tripUid,incarnation,context.canonicalKey,
            current.state.payloadHash,current.state.anchorHash,current.state.remoteVersion,binding.selectedFileId,
            binding.selectionNonce,current.workbook.core.trip.selectedScenario,current.state.committedRevision,revision,
            current.workbook.extras.checklist)
    }
    data class Snapshot(val base:Base,val operations:List<TripWorkbookCausalReplay.Operation>,
        val view:TripWorkbookCausalReplay.View)
    sealed interface State {
        data object Unavailable:State
        data object Held:State
        data class Ready(val snapshot:Snapshot):State
    }
    private fun checkedArray(row:TripChecklistOperationRow):JSONArray {
        require(row.payload.toByteArray(Charsets.UTF_8).size<=TripChecklistLocalStorage.MAX_ROW_BYTES)
        return JSONArray(row.payload)
    }
    fun encode(o:TripWorkbookCausalReplay.Operation):TripChecklistOperationRow {
        val a=JSONArray();val b=o.original;val f=b.binding
        fun value(s:String?){a.put(s?:JSONObject.NULL)}
        fun cells(v:List<String>){a.put(JSONArray().also{arr->v.forEach{arr.put(it)}})}
        listOf(TAG,f.tripUid,f.selectedFileId,f.format.name,f.selectionNonce,b.incarnation.toString(),b.revision.toString(),
            b.baselinePayloadHash,b.anchorHash,b.remoteVersion,b.accountKey,b.workbookHash,o.canonicalKey,o.scenario,
            o.revision.toString(),o.row.kind.name,o.row.uid).forEach(::value)
        when(val change=o.change){
            is TripWorkbookCausalReplay.Change.Checklist->{value("CHECK");value(change.completed.toString())}
            is TripWorkbookCausalReplay.Change.BudgetActual->{value("BUDGET_ACTUAL");value(change.amount)}
        }
        cells(o.originalCells);cells(o.previousCells);cells(o.editedCells)
        listOf(o.previousWorkbookHash,o.editedWorkbookHash,o.previousOperationKey,o.operationKey).forEach(::value)
        val raw=a.toString();require(raw.toByteArray(Charsets.UTF_8).size<=TripChecklistLocalStorage.MAX_ROW_BYTES)
        return TripChecklistOperationRow(f.tripUid,o.revision,raw)
    }
    fun decode(row:TripChecklistOperationRow):TripWorkbookCausalReplay.Operation {
        val a=checkedArray(row);require(a.length()==26&&a.get(0)==TAG)
        fun s(i:Int)=a.get(i) as? String?:error("Invalid mixed operation")
        fun opt(i:Int)=if(a.isNull(i))null else s(i)
        fun cells(i:Int)=a.getJSONArray(i).let{v->List(v.length()){v.get(it) as? String?:error("Invalid cell")}}
        val binding=TripSyncIntegration.Binding(s(1),s(2),TripSyncIntegration.Format.valueOf(s(3)),s(4))
        val evidence=TripBudgetActualReview.Evidence(binding,s(5).toLong(),s(6).toLong(),s(7),s(8),s(9),opt(10),s(11))
        val kind=TripSyncExtras.Kind.valueOf(s(15));val change=when(s(17)){
            "CHECK"->TripWorkbookCausalReplay.Change.Checklist(s(18).toBooleanStrict())
            "BUDGET_ACTUAL"->TripWorkbookCausalReplay.Change.BudgetActual(s(18))
            else->error("Unknown mixed operation")
        }
        val o=TripWorkbookCausalReplay.Operation(evidence,s(12),s(13),s(14).toLong(),
            TripWorkbookCausalReplay.RowKey(kind,s(16)),change,cells(19),cells(20),cells(21),s(22),s(23),opt(24),s(25))
        require(encode(o)==row)
        return o
    }
    private fun active(base:Base,key:TripWorkbookCausalReplay.RowKey):Boolean =
        base.current.workbook.extras.rows(key.kind).singleOrNull{it.uid==key.uid}?.let{row->
            !row.deleted&&(row.kind==TripSyncExtras.Kind.BUDGET||
                row.fields["scenario"] in setOf("ALL",base.current.workbook.core.trip.selectedScenario))
        }==true
    /** The old and new histories share the actual base and trip revision; no conversion writes. */
    fun reconstruct(base:Base,rows:List<TripChecklistOperationRow>):Snapshot?=try {
        require(rows.size<=TripChecklistCausalOverlay.MAX_OPERATIONS)
        val firstMixed=rows.indexOfFirst{checkedArray(it).optString(0)==TAG}.let{if(it<0)rows.size else it}
        val legacy=rows.take(firstMixed).map(TripChecklistLocalStorage::decode)
        val c=base.context;val start=c.original.revision
        require(base.revision>=start&&base.revision-start==rows.size.toLong())
        val history=TripWorkbookCausalReplay.fromLegacyPrefix(c.copy(currentRevision=start+legacy.size),legacy)
            ?.toMutableList()?:error("Legacy prefix held")
        rows.drop(firstMixed).forEach{row->
            // A legacy row after mixed history is neither a supported migration nor a valid append.
            val o=decode(row);require(active(base,o.row));history.add(o)
        }
        val view=TripWorkbookCausalReplay.view(c,history)?:error("Mixed history held")
        Snapshot(base,history.toList(),view)
    }catch(c:kotlinx.coroutines.CancellationException){throw c}
    catch(_:Exception){null}
    fun review(snapshot:Snapshot,row:TripWorkbookCausalReplay.RowKey,change:TripWorkbookCausalReplay.Change):TripWorkbookCausalReplay.Review =
        if(!active(snapshot.base,row))TripWorkbookCausalReplay.Review.Held
        else TripWorkbookCausalReplay.review(snapshot.base.context,snapshot.operations,row,change)
    fun authorize(snapshot:Snapshot,reviewed:TripWorkbookCausalReplay.Review.Ready):TripWorkbookCausalReplay.Operation? {
        val o=reviewed.operation
        if(!active(snapshot.base,o.row))return null
        return TripWorkbookCausalReplay.authorize(snapshot.base.context,snapshot.operations,o.row,o.change,reviewed,reviewed.approvalKey)
    }
}

internal class TripMixedWorkbookLocal(private val repo:TripRepository,private val bindings:GoogleTripBindingStore) {
    fun read(tripId:String):TripMixedWorkbookLocalStorage.State=bindings.withChecklistBinding(tripId,{TripMixedWorkbookLocalStorage.State.Held}){binding->repo.mixedWorkbookState(tripId,binding)}
    fun commit(tripId:String,review:TripWorkbookCausalReplay.Review.Ready,active:()->Boolean)=
        bindings.withChecklistBinding(tripId,{TripChecklistLocalStorage.Commit.STALE}){binding->repo.commitMixedWorkbook(tripId,binding,review,active)}
    fun rememberedRoute(tripId:String):GoogleRememberedRoute?=
        bindings.withChecklistBinding(tripId,{null}){binding->binding?.let{GoogleRememberedRoute.drive(it)}}
}
