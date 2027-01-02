package com.vuelty.travel

import java.nio.charset.CharacterCodingException

/** Pure mixed CHECK/BUDGET local history, not a Room adapter or remote write queue.
 * Future adapter must derive original from the exact verified canonical LOCAL_ONLY baseline. */
internal object TripWorkbookCausalReplay {
    data class Context(val original:TripBudgetActualReview.Context,val canonicalKey:String,val currentRevision:Long)
    data class RowKey(val kind:TripSyncExtras.Kind,val uid:String)
    sealed interface Change {
        data class Checklist(val completed:Boolean):Change
        data class BudgetActual(val amount:String):Change
    }
    data class Operation(val original:TripBudgetActualReview.Evidence,val canonicalKey:String,
        val scenario:String,val revision:Long,val row:RowKey,val change:Change,
        val originalCells:List<String>,val previousCells:List<String>,val editedCells:List<String>,
        val previousWorkbookHash:String,val editedWorkbookHash:String,val previousOperationKey:String?,val operationKey:String)
    data class View(val workbook:TripSyncIntegration.Workbook,val pending:Set<RowKey>,
        val operationCount:Int,val lastOperationKey:String?) {
        val hasUnreconciledHistory get()=operationCount!=0
    }
    sealed interface Review {
        data object Held:Review
        data object NoChange:Review
        data class Ready(val operation:Operation,val approvalKey:String):Review
    }
    private val hash=Regex("[a-f0-9]{64}")
    // Full canonical validation/hash occurs repeatedly while replaying. Cap total replay work
    // in addition to the persistent journal's 500-operation/serialized-byte caps.
    private const val MAX_REPLAY_CANONICAL_BYTES=32_000_000L
    private fun evidence(c:Context)=TripBudgetActualReview.capture(c.original)
    private fun cells(row:TripSyncExtras.Row)=TripSyncExtras.encode(row)
    private fun row(w:TripSyncIntegration.Workbook,key:RowKey)=w.extras.rows(key.kind).single{it.uid==key.uid}
    private fun relevant(kind:TripSyncExtras.Kind)=kind==TripSyncExtras.Kind.CHECK||kind==TripSyncExtras.Kind.BUDGET
    private fun bounded(c:Context,count:Int):Boolean {
        if(count !in 0..TripChecklistCausalOverlay.MAX_OPERATIONS)return false
        val size=TripSyncCsv.encode(c.original.workbook).size.toLong()
        // Each admitted operation changes at most a status, bounded decimal and row revision.
        // Account for cumulative growth of the canonical bytes conservatively.
        return (size+128L*count)*(count+1L)<=MAX_REPLAY_CANONICAL_BYTES
    }
    private fun operationKey(o:Operation):String=TripSyncPersistence.digest(buildList {
        val b=o.original;val binding=b.binding
        addAll(listOf("local-workbook-operation/2",binding.tripUid,binding.selectedFileId,binding.format.name,
            binding.selectionNonce,b.accountKey,b.incarnation.toString(),b.revision.toString(),b.baselinePayloadHash,
            b.anchorHash,b.remoteVersion,b.workbookHash,o.canonicalKey,o.scenario,o.revision.toString(),
            o.row.kind.name,o.row.uid,o.previousWorkbookHash,o.editedWorkbookHash,o.previousOperationKey))
        when(val change=o.change){
            is Change.Checklist->addAll(listOf("CHECK",change.completed.toString()))
            is Change.BudgetActual->addAll(listOf("BUDGET_ACTUAL",change.amount))
        }
        add("BASE");add(o.originalCells.size.toString());addAll(o.originalCells)
        add("PREVIOUS");add(o.previousCells.size.toString());addAll(o.previousCells)
        add("EDITED");add(o.editedCells.size.toString());addAll(o.editedCells)
    })
    private sealed interface Step {
        data object Held:Step
        data object NoChange:Step
        data class Applied(val operation:Operation,val workbook:TripSyncIntegration.Workbook):Step
    }
    private fun step(c:Context,base:TripBudgetActualReview.Evidence,current:TripSyncIntegration.Workbook,
        revision:Long,previousKey:String?,key:RowKey,change:Change):Step {
        if(!relevant(key.kind)||revision==Long.MAX_VALUE)return Step.Held
        val original=row(c.original.workbook,key)
        val before=row(current,key)
        val now=c.original.copy(revision=revision,workbook=current)
        val beforeProof=TripBudgetActualReview.capture(now)?:return Step.Held
        val after:TripSyncExtras.Row
        val replacement:TripSyncIntegration.Workbook
        val canonicalChange:Change
        when(change){
            is Change.Checklist->{
                if(key.kind!=TripSyncExtras.Kind.CHECK)return Step.Held
                // Use the original validated checklist transition kernel on the current row,
                // with a one-step context. Its single-kind journal cannot replay mixed revisions;
                // the shared envelope below binds the real full baseline and predecessor.
                val cb=TripChecklistCausalOverlay.Context(base.binding.tripUid,base.incarnation,c.canonicalKey,
                    base.baselinePayloadHash,base.anchorHash,base.remoteVersion,base.binding.selectedFileId,
                    base.binding.selectionNonce,current.core.trip.selectedScenario,revision,revision,listOf(before))
                when(val result=TripChecklistCausalOverlay.review(cb,emptyList(),key.uid,change.completed)){
                    TripChecklistCausalOverlay.Review.Held->return Step.Held
                    TripChecklistCausalOverlay.Review.NoChange->return Step.NoChange
                    is TripChecklistCausalOverlay.Review.Ready->{
                        after=TripSyncExtras.decodeStored(TripSyncExtras.Kind.CHECK,listOf(result.operation.editedCells)).single()
                        replacement=current.copy(extras=current.extras.copy(checklist=current.extras.checklist.map{
                            if(it.uid==key.uid)after else it}))
                        canonicalChange=change
                    }
                }
            }
            is Change.BudgetActual->{
                if(key.kind!=TripSyncExtras.Kind.BUDGET)return Step.Held
                when(val result=TripBudgetActualReview.review(now,beforeProof,key.uid,change.amount)){
                    TripBudgetActualReview.Review.Held->return Step.Held
                    TripBudgetActualReview.Review.NoChange->return Step.NoChange
                    is TripBudgetActualReview.Review.Ready->{
                        after=result.plan.after;replacement=result.plan.replacement
                        canonicalChange=Change.BudgetActual(after.fields.getValue("actual_amount"))
                    }
                }
            }
        }
        val afterProof=TripBudgetActualReview.capture(now.copy(revision=revision+1,workbook=replacement))?:return Step.Held
        val operation=Operation(base,c.canonicalKey,current.core.trip.selectedScenario,revision+1,key,canonicalChange,
            cells(original),cells(before),cells(after),beforeProof.workbookHash,afterProof.workbookHash,previousKey,"")
        return Step.Applied(operation.copy(operationKey=operationKey(operation)),replacement)
    }
    private fun replay(c:Context,history:List<Operation>):View? {
        val base=evidence(c)?:return null
        require(hash.matches(c.canonicalKey)&&c.currentRevision>=base.revision&&
            c.currentRevision-base.revision==history.size.toLong()&&bounded(c,history.size))
        var book=c.original.workbook;var last:String?=null
        history.forEachIndexed{index,supplied->
            val actual=step(c,base,book,base.revision+index,last,supplied.row,supplied.change) as? Step.Applied?:return null
            require(actual.operation==supplied)
            book=actual.workbook;last=actual.operation.operationKey
        }
        val pending=buildSet {
            listOf(TripSyncExtras.Kind.CHECK,TripSyncExtras.Kind.BUDGET).forEach{kind->
                c.original.workbook.extras.rows(kind).forEach{original->
                    val key=RowKey(kind,original.uid)
                    if(row(book,key).copy(revision=0)!=original.copy(revision=0))add(key)
                }
            }
        }
        return View(book,pending,history.size,last)
    }
    /** Translate a verified v1 CHECK-only prefix exactly once, without changing stored rows.
     * Linear replay uses the same private step as all mixed operations, not repeated O(n²) reviews. */
    fun fromLegacyPrefix(c:Context,legacy:List<TripChecklistCausalOverlay.Operation>):List<Operation>?=try {
        val b=evidence(c)?:error("Missing base")
        require(hash.matches(c.canonicalKey)&&c.currentRevision>=b.revision&&
            c.currentRevision-b.revision==legacy.size.toLong()&&bounded(c,legacy.size))
        val oldContext=TripChecklistCausalOverlay.Context(b.binding.tripUid,b.incarnation,c.canonicalKey,b.baselinePayloadHash,
            b.anchorHash,b.remoteVersion,b.binding.selectedFileId,b.binding.selectionNonce,c.original.workbook.core.trip.selectedScenario,
            b.revision,c.currentRevision,c.original.workbook.extras.checklist)
        require(TripChecklistCausalOverlay.view(oldContext,legacy)!=null)
        var book=c.original.workbook;var last:String?=null
        legacy.mapIndexed{idx,old->
            val key=RowKey(TripSyncExtras.Kind.CHECK,old.rowUid)
            val after=TripSyncExtras.decodeStored(TripSyncExtras.Kind.CHECK,listOf(old.editedCells)).single()
            val result=step(c,b,book,b.revision+idx,last,key,Change.Checklist(after.fields["status"]=="DONE")) as? Step.Applied
                ?:error("Legacy transition held")
            val converted=result.operation
            require(converted.revision==old.revision&&converted.originalCells==old.baseCells&&
                converted.previousCells==old.previousCells&&converted.editedCells==old.editedCells)
            book=result.workbook;last=converted.operationKey;converted
        }
    }catch(_:RuntimeException){null}catch(_:CharacterCodingException){null}

    /** Rebind every already-validated old intent to a freshly committed exact baseline.
     * Literal predecessor/edited row equality proves the remote did not change a touched row.
     * Linear and bounded; no operation is skipped, including a reversed intermediate edit. */
    fun rebase(c:Context,old:List<Operation>):List<Operation>?=try {
        val b=evidence(c)?:error("Missing rebase")
        require(c.currentRevision==b.revision&&old.isNotEmpty()&&bounded(c,old.size))
        require(b.revision<=Long.MAX_VALUE-old.size)
        var book=c.original.workbook
        var last:String?=null
        old.mapIndexed{index,prior->
            val applied=step(c,b,book,b.revision+index,last,prior.row,prior.change) as? Step.Applied
                ?:error("Rebase transition rejected")
            require(applied.operation.originalCells==prior.originalCells&&
                applied.operation.previousCells==prior.previousCells&&applied.operation.editedCells==prior.editedCells)
            book=applied.workbook
            last=applied.operation.operationKey
            applied.operation
        }
    }catch(_:RuntimeException){null}catch(_:CharacterCodingException){null}

    fun view(c:Context,history:List<Operation>):View?=try{replay(c,history)}
        catch(_:RuntimeException){null}catch(_:CharacterCodingException){null}
    fun review(c:Context,history:List<Operation>,key:RowKey,change:Change):Review {
        return try {
            val base=evidence(c)?:return Review.Held
            val view=replay(c,history)?:return Review.Held
            if(!bounded(c,history.size+1))return Review.Held
            when(val result=step(c,base,view.workbook,c.currentRevision,view.lastOperationKey,key,change)){
                Step.Held->Review.Held
                Step.NoChange->Review.NoChange
                is Step.Applied->Review.Ready(result.operation,TripSyncPersistence.digest(listOf(
                    "local-workbook-approval/2",c.currentRevision.toString(),result.operation.operationKey)))
            }
        }catch(_:RuntimeException){Review.Held}catch(_:CharacterCodingException){Review.Held}
    }
    /** Fresh exact mixed replay is required at the eventual local Room CAS boundary. */
    fun authorize(c:Context,history:List<Operation>,key:RowKey,change:Change,
        reviewed:Review.Ready,approvalKey:String):Operation? {
        if(approvalKey!=reviewed.approvalKey)return null
        return (review(c,history,key,change) as? Review.Ready)?.takeIf{it==reviewed}?.operation
    }
}
