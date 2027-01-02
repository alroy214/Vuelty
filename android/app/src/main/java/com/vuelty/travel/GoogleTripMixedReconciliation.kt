package com.vuelty.travel

import kotlinx.coroutines.CancellationException

/**
 * Read-only planning adapter. No picker launch, OAuth invocation, commit or binding advance.
 * The eventual caller must obtain a fresh exact selected-file snapshot after explicit consent;
 * neither this local ticket nor a caller-constructed snapshot establishes provider authority.
 * An ordinary linked refresh cannot consume this plan or its approval key.
 */
internal class GoogleTripMixedReconciliation(
    private val repo:TripRepository,private val store:GoogleTripBindingStore
) {
    data class Ticket internal constructor(
        val prior:GoogleTripReadContract.Binding,
        val incarnation:Long,val revision:Long,val canonicalKey:String,
        val baselinePayloadHash:String,val anchorHash:String,val lastOperationKey:String
    )

    private fun ticket(prior:GoogleTripReadContract.Binding,
        snapshot:TripMixedWorkbookLocalStorage.Snapshot):Ticket? {
        val base=snapshot.base;val original=base.context.original
        val last=snapshot.view.lastOperationKey?:return null
        if(snapshot.operations.isEmpty()||base.binding!=prior.canonicalBinding()||
            base.accountKey!=prior.accountKey||original.remoteVersion!=prior.observedVersion())return null
        return Ticket(prior,base.incarnation,base.revision,base.context.canonicalKey,
            original.baselinePayloadHash,original.anchorHash,last)
    }

    /** Reconstruct the actual mixed Room history while the retained private binding is locked.
     * This is a local observation only, not an alternative ordinary connection or write grant. */
    /** Home exposes this only for an actual retained, valid nonempty mixed history. */
    fun prepareForTrip(tripUid:String):Ticket?=
        store.withChecklistBinding<Ticket?>(tripUid,{null}){retained->
            if(retained==null)return@withChecklistBinding null
            prepare(retained)
        }

    fun prepare(expected:GoogleTripReadContract.Binding):Ticket?=
        store.withChecklistBinding<Ticket?>(expected.tripUid,{null}){retained->
            if(retained!=expected)return@withChecklistBinding null
            val actual=(repo.mixedWorkbookState(expected.tripUid,expected)
                as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot?:return@withChecklistBinding null
            ticket(expected,actual)
        }

    /** Re-read the same actual binding/history, reject drift, then produce a pure comparison.
     * A stale/corrupt local ticket yields null; exact canonical conflicts are typed by the kernel.
     * Do not persist the result, advance either baseline, or clear any operation from this method. */
    private fun comparison(expected:Ticket,fresh:GoogleTripReadContract.Snapshot):SelectedRead.Compared?=
        store.withChecklistBinding<SelectedRead.Compared?>(expected.prior.tripUid,{null}){retained->
            if(retained!=expected.prior)return@withChecklistBinding null
            val actual=(repo.mixedWorkbookState(expected.prior.tripUid,expected.prior)
                as? TripMixedWorkbookLocalStorage.State.Ready)?.snapshot?:return@withChecklistBinding null
            if(ticket(expected.prior,actual)!=expected)return@withChecklistBinding null
            val result=TripWorkbookReconciliation.review(actual.base.context,actual.operations,expected.prior,fresh)
            SelectedRead.Compared(result,actual.base.current.workbook,fresh.workbook)
        }

    fun plan(expected:Ticket,fresh:GoogleTripReadContract.Snapshot):TripWorkbookReconciliation.Review?=
        comparison(expected,fresh)?.review

    sealed interface SelectedRead {
        data object Blocked:SelectedRead
        data object Unavailable:SelectedRead
        data class Compared(val review:TripWorkbookReconciliation.Review,
            val baseline:TripSyncIntegration.Workbook,val incoming:TripSyncIntegration.Workbook):SelectedRead
    }

    /**
     * Actual read seam: an existing successful explicit Picker callback supplies its already
     * authorized port (GoogleTripPickerAuthorization.complete). No retained-account background
     * route, no token, no networking implementation and no permission change in this adapter.
     * The caller owns callback/cancellation lifecycle and must run this off the UI thread.
     * Never hold either the store lock or a Room transaction during provider IO.
     */
    fun readAfterExplicitAuthorization(expected:Ticket,port:GoogleTripReadContract.SelectedFilePort,
        active:()->Boolean):SelectedRead {
        // This method takes sole ownership of the port even on rejection.
        return try {
            port.use {
                if(!active()||prepare(expected.prior)!=expected)return SelectedRead.Blocked
                val prior=expected.prior
                val pick=port.picked
                if(pick.evidence!=GoogleTripReadContract.SelectionEvidence.PICKER||
                    port.grantedScopes!=setOf(GoogleTripReadContract.SCOPE)||port.accountKey!=prior.accountKey||
                    pick.accountKey!=prior.accountKey||pick.fileId!=prior.fileId||pick.mime!=prior.mime||
                    pick.selectionNonce!=prior.selectionNonce)return SelectedRead.Blocked
                // The outer use owns closure. The contract's nested use may close its view only.
                val guarded=object:GoogleTripReadContract.SelectedFilePort {
                    override val accountKey=port.accountKey
                    override val grantedScopes=port.grantedScopes
                    override val picked=port.picked
                    private fun requireActive(){check(active())}
                    override fun metadata():GoogleTripReadContract.Metadata {
                        requireActive();return port.metadata().also{requireActive()}
                    }
                    override fun openBlob():java.io.InputStream {
                        requireActive();return port.openBlob().also{stream->
                            if(!active()){stream.close();error("Selected read cancelled")}
                        }
                    }
                    override fun readOwnedGrid():List<GoogleTripReadContract.Grid>{
                        requireActive();return port.readOwnedGrid().also{requireActive()}
                    }
                    override fun close()=Unit
                }
                val fresh=GoogleTripReadContract.read(guarded,prior)
                if(!active())return SelectedRead.Blocked
                val compared=comparison(expected,fresh)?:return SelectedRead.Blocked
                if(!active())return SelectedRead.Blocked
                compared
            }
        }catch(c:CancellationException){throw c}
         catch(_:Exception){if(active())SelectedRead.Unavailable else SelectedRead.Blocked}
    }
}
