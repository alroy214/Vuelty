package com.vuelty.travel

/** Source-only decision kernel for an append-only, local checklist edit journal.
 * No persistence, provider call, approval issuance, or user-visible edit is implemented here.
 * The Room adapter must construct Context from one validated exact canonical/base transaction. */
internal object TripChecklistCausalOverlay {
    const val MAX_OPERATIONS=500
    private val hash=Regex("[a-f0-9]{64}")
    data class Context(
        val tripId:String,val incarnation:Long,val canonicalKey:String,val basePayloadHash:String,
        val anchorHash:String,val remoteVersion:String,val selectedFileId:String,val selectionNonce:String,
        val selectedScenario:String,val committedRevision:Long,val currentRevision:Long,
        val baseRows:List<TripSyncExtras.Row>
    )
    data class Operation(
        val tripId:String,val incarnation:Long,val canonicalKey:String,val basePayloadHash:String,
        val anchorHash:String,val remoteVersion:String,val selectedFileId:String,val selectionNonce:String,
        val selectedScenario:String,val revision:Long,val rowUid:String,
        val baseCells:List<String>,val previousCells:List<String>,val editedCells:List<String>,
        val previousOperationKey:String?,val operationKey:String
    )
    data class View(val rows:List<TripSyncExtras.Row>,val pendingIds:Set<String>,val lastOperationKey:String?)
    sealed interface Review {
        data object Held : Review
        data object NoChange : Review
        data class Ready(val approvalKey:String,val operation:Operation):Review
    }
    private fun digest(parts:Iterable<String?>)=TripSyncPersistence.digest(parts)
    private fun valid(context:Context):Boolean =
        context.tripId.isNotBlank()&&context.incarnation>0&&
        listOf(context.canonicalKey,context.basePayloadHash,context.anchorHash).all(hash::matches)&&
        context.remoteVersion.isNotBlank()&&context.selectedFileId.isNotBlank()&&context.selectionNonce.isNotBlank()&&
        context.selectedScenario.isNotBlank()&&context.committedRevision>=0&&
        context.currentRevision>=context.committedRevision&&context.baseRows.size<=TripSyncExtras.MAX_ROWS&&
        context.baseRows.all{it.kind==TripSyncExtras.Kind.CHECK&&it.tripUid==context.tripId}&&
        context.baseRows.map{it.uid}.distinct().size==context.baseRows.size
    private fun cells(row:TripSyncExtras.Row)=TripSyncExtras.encode(row)
    private fun active(context:Context,row:TripSyncExtras.Row)=!row.deleted&&
        row.fields["scenario"] in setOf("ALL",context.selectedScenario)
    private fun change(row:TripSyncExtras.Row,status:String):TripSyncExtras.Row? {
        if(row.deleted||row.fields["status"] !in setOf("OPEN","DONE")||
            status !in setOf("OPEN","DONE")||row.fields["status"]==status||row.revision==Long.MAX_VALUE)return null
        val updated=row.copy(fields=row.fields+("status" to status),revision=row.revision+1)
        cells(updated)
        return updated
    }
    private fun key(o:Operation):String=digest(buildList {
        addAll(listOf("local-checklist-operation/1",o.tripId,o.incarnation.toString(),o.canonicalKey,
            o.basePayloadHash,o.anchorHash,o.remoteVersion,o.selectedFileId,o.selectionNonce,o.selectedScenario,
            o.revision.toString(),o.rowUid,o.previousOperationKey))
        add("BASE");add(o.baseCells.size.toString());addAll(o.baseCells)
        add("PREVIOUS");add(o.previousCells.size.toString());addAll(o.previousCells)
        add("EDITED");add(o.editedCells.size.toString());addAll(o.editedCells)
    })
    private fun operation(context:Context,revision:Long,base:TripSyncExtras.Row,previous:TripSyncExtras.Row,
        edited:TripSyncExtras.Row,prior:String?):Operation {
        val row=Operation(context.tripId,context.incarnation,context.canonicalKey,context.basePayloadHash,
            context.anchorHash,context.remoteVersion,context.selectedFileId,context.selectionNonce,context.selectedScenario,
            revision,base.uid,cells(base),cells(previous),cells(edited),prior,"")
        return row.copy(operationKey=key(row))
    }
    /** Only complete contiguous history under exactly the original base reconstructs local state.
     * A native revision change without the matching operation, or an alternative/base change, holds. */
    fun view(context:Context,operations:List<Operation>):View? = try {
        require(valid(context)&&operations.size<=MAX_OPERATIONS)
        require(context.currentRevision-context.committedRevision==operations.size.toLong())
        val base=context.baseRows.associateBy{it.uid}
        base.values.forEach{cells(it)}
        val current=base.toMutableMap()
        var prior:String?=null
        operations.forEachIndexed{index,supplied->
            val original=checkNotNull(base[supplied.rowUid])
            val before=checkNotNull(current[supplied.rowUid])
            require(active(context,original)&&active(context,before))
            val after=checkNotNull(change(before,if(before.fields["status"]=="OPEN")"DONE" else "OPEN"))
            val revision=context.committedRevision+index+1
            val expected=operation(context,revision,original,before,after,prior)
            require(supplied==expected)
            current[original.uid]=after;prior=expected.operationKey
        }
        View(context.baseRows.map{current.getValue(it.uid)},
            current.filter{(uid,row)->row.fields["status"]!=base.getValue(uid).fields["status"]}.keys.toSet(),prior)
    } catch(_:RuntimeException){null}

    /** A local user action proposes only a status change on an active imported row.
     * Never permits title/notes/scenario edits, insert/delete, a blocked row or provider writes. */
    fun review(context:Context,operations:List<Operation>,uid:String,completed:Boolean):Review {
        val view=view(context,operations)?:return Review.Held
        val original=context.baseRows.singleOrNull{it.uid==uid}?:return Review.Held
        val before=view.rows.singleOrNull{it.uid==uid}?:return Review.Held
        if(!active(context,original)||!active(context,before)||before.fields["status"] !in setOf("OPEN","DONE"))return Review.Held
        val requested=if(completed)"DONE" else "OPEN"
        if(before.fields["status"]==requested)return Review.NoChange
        if(context.currentRevision==Long.MAX_VALUE||operations.size==MAX_OPERATIONS)return Review.Held
        return try {
            val edited=change(before,requested)?:return Review.Held
            val next=operation(context,context.currentRevision+1,original,before,edited,view.lastOperationKey)
            Review.Ready(digest(listOf("local-checklist-approval/1",context.currentRevision.toString(),next.operationKey)),next)
        }catch(_:RuntimeException){Review.Held}
    }

    /** Called ONLY inside the future Room transaction, after fresh exact canonical and incarnation
     * validation. Matches the full plan, not just a user-supplied row ID or approval string. */
    fun authorize(context:Context,operations:List<Operation>,uid:String,completed:Boolean,
        reviewed:Review.Ready,approvalKey:String):Operation? {
        if(approvalKey!=reviewed.approvalKey)return null
        return (review(context,operations,uid,completed) as? Review.Ready)
            ?.takeIf{it==reviewed}?.operation
    }
}
