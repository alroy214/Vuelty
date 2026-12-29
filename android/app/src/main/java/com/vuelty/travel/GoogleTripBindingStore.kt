package com.vuelty.travel

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** Private durable selected-file link. No raw account name, token, cell data, URI grant or remote write.
 * One existing canonical committed local trip must prove the exact source before this link advances.
 * The UI must have independently reviewed that commit; this store is not a substitute for consent. */
internal class GoogleTripBindingStore(directory:File) {
    private val file=AtomicFile(File(directory,"google-trip-bindings-v1.json"))
    internal enum class Save { SAVED, ALREADY_SAVED, STALE, CONFLICT, WAITING_REMOTE }

    private fun decode(row:JSONObject)=GoogleTripReadContract.Binding(
        row.getString("accountKey"),row.getString("fileId"),GoogleTripReadContract.Mime.valueOf(row.getString("mime")),
        row.getString("selectionNonce"),row.getString("tripUid"),row.getString("version"),
        if(row.isNull("headRevision"))null else row.getString("headRevision"),row.getString("contentSha256"))
    private fun encode(row:GoogleTripReadContract.Binding)=JSONObject()
        .put("accountKey",row.accountKey).put("fileId",row.fileId).put("mime",row.mime.name)
        .put("selectionNonce",row.selectionNonce).put("tripUid",row.tripUid).put("version",row.version)
        .put("headRevision",row.headRevision?:JSONObject.NULL).put("contentSha256",row.contentSha256)
    private fun loadAll():List<GoogleTripReadContract.Binding>{
        val raw=try{
            file.openRead().use { input ->
                val data=ByteArray(MAX_BYTES+1);var total=0
                while(total<data.size){
                    val n=input.read(data,total,data.size-total)
                    if(n<0)break
                    if(n==0)throw IOException("Invalid binding read")
                    total+=n
                }
                require(total<=MAX_BYTES)
                data.decodeToString(0,total,throwOnInvalidSequence=true)
            }
        }catch(e:FileNotFoundException){
            if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists())throw e
            return emptyList()
        }
        val json=JSONObject(raw)
        require(json.keys().asSequence().toSet()==setOf("schema","bindings")&&json.getInt("schema")==1)
        val rows=json.getJSONArray("bindings")
        require(rows.length()<=MAX_BINDINGS)
        return List(rows.length()){idx->
            val row=rows.getJSONObject(idx)
            require(row.keys().asSequence().toSet()==FIELDS)
            decode(row)
        }.also { list ->
            require(list.map { it.tripUid }.distinct().size==list.size&&list.map { it.fileId }.distinct().size==list.size)
        }
    }
    fun lookup(tripUid:String):GoogleTripReadContract.Binding?=synchronized(lock){
        loadAll().singleOrNull{it.tripUid==tripUid}
    }
    private fun store(rows:List<GoogleTripReadContract.Binding>){
        require(rows.size<=MAX_BINDINGS)
        val array=JSONArray(); rows.sortedBy { it.tripUid }.forEach { array.put(encode(it)) }
        val bytes=JSONObject().put("schema",1).put("bindings",array).toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_BYTES)
        val out=file.startWrite()
        try{out.write(bytes);file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
    }

    /** Snapshot result is tied to the exact prior binding and actual committed Room state.
     * Never claim remote convergence when journal is WAITING_REMOTE, and never replace a different
     * account/file/type/selection or silently adopt a file bound to another trip. */
    fun recordAfterLocalCommit(expected:GoogleTripReadContract.Binding?,snapshot:GoogleTripReadContract.Snapshot,
        repo:TripRepository):Save=synchronized(lock){
        val next=snapshot.binding
        val current=repo.canonicalSync(next.tripUid) as? TripSyncCanonicalRead.Current ?:return@synchronized Save.STALE
        if(current.state.state==TripSyncCanonical.WAITING_REMOTE||current.state.needsRemoteWrite)
            return@synchronized Save.WAITING_REMOTE
        val identity=next.canonicalBinding()
        if(current.state.state!=TripSyncCanonical.LOCAL_ONLY||current.state.tripId!=next.tripUid||
            current.state.selectedFileId!=identity.selectedFileId||current.state.format!=identity.format.name||
            current.state.selectionNonce!=identity.selectionNonce||current.state.remoteVersion!=next.observedVersion()||
            current.state.payloadHash!=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(snapshot.workbook)))
            return@synchronized Save.STALE
        val all=loadAll()
        val prior=all.singleOrNull { it.tripUid==next.tripUid }
        if(prior==next)return@synchronized Save.ALREADY_SAVED
        if(prior!=expected)return@synchronized Save.STALE
        if(all.any { it.fileId==next.fileId&&it.tripUid!=next.tripUid })return@synchronized Save.CONFLICT
        if(prior!=null&&(prior.accountKey!=next.accountKey||prior.fileId!=next.fileId||prior.mime!=next.mime||
            prior.selectionNonce!=next.selectionNonce||next.version.toLong()<=prior.version.toLong()))
            return@synchronized Save.CONFLICT
        val target=all.filterNot{it.tripUid==next.tripUid}+next
        store(target)
        check(loadAll().single { it.tripUid==next.tripUid }==next)
        Save.SAVED
    }
    companion object{
        private val lock=Any()
        private const val MAX_BYTES=256_000
        private const val MAX_BINDINGS=256
        private val FIELDS=setOf("accountKey","fileId","mime","selectionNonce","tripUid","version","headRevision","contentSha256")
    }
}
