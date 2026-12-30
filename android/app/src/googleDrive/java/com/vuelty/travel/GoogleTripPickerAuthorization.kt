package com.vuelty.travel

import android.accounts.Account
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.common.api.Scope
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Unmounted debug compile slice against the existing pinned play-services-auth:22.0.0.
 * Call begin only after explicit UI source-type + Android Google account selection.
 * The caller owns a single pending request, ActivityResult lifecycle and background executor.
 * No authorize(), launch, consent UI, live registration or persistence here. Draft is unmounted.
 */
internal class GoogleTripPickerAuthorization private constructor(
    private val account:Account,
    private val mime:GoogleTripReadContract.Mime,
    private val prior:GoogleTripReadContract.Binding?,
    private val nonce:String
) {
    private enum class Phase { NEW, REQUESTED, COMPLETING, COMPLETE, CANCELLED }
    private val phase=AtomicReference(Phase.NEW)

    /** Google Picker guide: exact drive.file, consent even if previously granted, same selected account.
     * Never SELECT_ACCOUNT here: Google documents that it overrides setAccount.
     * Optional multiple/folder selection not enabled. Single exact ID checked again at callback.
     */
    fun request():AuthorizationRequest{
        check(phase.compareAndSet(Phase.NEW,Phase.REQUESTED))
        val builder=AuthorizationRequest.builder()
            .setAccount(account)
            .setRequestedScopes(listOf(Scope(GoogleTripReadContract.SCOPE)))
            .setOptOutIncludingGrantedScopes(true)
            .setPrompt(AuthorizationRequest.Prompt.CONSENT)
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER,"true")
            .addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES,mime.value)
        if(prior!=null)builder.addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_FILE_IDS,prior.fileId)
        return builder.build()
    }

    /** Only the successful final result of this exact request, obtained from AuthorizationClient,
     * may be passed here. Activity/client ownership and stale callback suppression are caller duties.
     * Must run off the UI thread. The only HTTP action here is bounded same-scope self identity proof;
     * returned scoped port then checks the actual MIME/identity/version through the existing contract.
     */
    fun complete(result:AuthorizationResult):GoogleTripReadContract.SelectedFilePort{
        check(phase.compareAndSet(Phase.REQUESTED,Phase.COMPLETING))
        require(!result.hasResolution()&&result.serverAuthCode.isNullOrEmpty())
        val scopes=result.grantedScopes.orEmpty()
        require(scopes==listOf(GoogleTripReadContract.SCOPE))
        val id=selectedSingleId(result.tokenResponseParams?.getString("picked_file_ids"),prior)
        val token=checkNotNull(result.accessToken).toCharArray()
        try {
            val key=GoogleTripSelectedFileHttp.verifiedAccountKey(account.name,scopes.toSet(),token)
            check(phase.get()==Phase.COMPLETING)
            require(prior==null||prior.accountKey==key)
            val pick=GoogleTripReadContract.Picked(key,id,mime,nonce)
            val port=GoogleTripSelectedFileHttp.fromProviderSelection(pick,key,scopes.toSet(),token)
            if(!phase.compareAndSet(Phase.COMPLETING,Phase.COMPLETE)){port.close();error("Picker request cancelled")}
            return port
        } finally {
            phase.compareAndSet(Phase.COMPLETING,Phase.CANCELLED)
            token.fill('\u0000')
        }
    }
    fun cancel(){
        phase.updateAndGet { if(it==Phase.COMPLETE)it else Phase.CANCELLED }
    }

    companion object{
        fun begin(account:Account,mime:GoogleTripReadContract.Mime,
            prior:GoogleTripReadContract.Binding?=null):GoogleTripPickerAuthorization{
            require(account.type=="com.google"&&account.name.length in 1..320&&
                account.name.none { it.isWhitespace()||it.isISOControl() })
            require(prior==null||prior.mime==mime)
            return GoogleTripPickerAuthorization(account,mime,prior,prior?.selectionNonce?:UUID.randomUUID().toString())
        }
        internal fun selectedSingleId(value:String?,prior:GoogleTripReadContract.Binding?):String{
            val id=checkNotNull(value)
            require(Regex("[A-Za-z0-9_-]{1,200}").matches(id))
            require(prior==null||prior.fileId==id)
            return id
        }
    }
}
