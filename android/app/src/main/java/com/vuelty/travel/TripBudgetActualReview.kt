package com.vuelty.travel

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest

/** Pure local budget review. Caller-supplied context is not authority, persistence or a provider grant.
 * A future transactional adapter must derive it from an exact canonical baseline and current native identity. */
internal object TripBudgetActualReview {
    data class Context(val binding:TripSyncIntegration.Binding,val incarnation:Long,val revision:Long,
        val baselinePayloadHash:String,val anchorHash:String,val remoteVersion:String,val accountKey:String?,
        val workbook:TripSyncIntegration.Workbook)
    data class Evidence(val binding:TripSyncIntegration.Binding,val incarnation:Long,val revision:Long,
        val baselinePayloadHash:String,val anchorHash:String,val remoteVersion:String,val accountKey:String?,val workbookHash:String)
    data class Plan(val evidence:Evidence,val uid:String,val before:TripSyncExtras.Row,val after:TripSyncExtras.Row,
        val replacement:TripSyncIntegration.Workbook,val approvalKey:String)
    sealed interface Review {
        data object Held:Review
        data object NoChange:Review
        data class Ready(val plan:Plan):Review
    }
    data class CurrencyTotals(val openEstimate:BigDecimal,val recordedActual:BigDecimal,val needsReview:Int)
    private val hash=Regex("[a-f0-9]{64}")
    private val id=Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
    private val file=Regex("[A-Za-z0-9_-]{1,200}")
    private val amount=Regex("[0-9]{1,12}(\\.[0-9]{1,6})?")
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt() and 255)}
    private fun digest(parts:List<String>):String {
        val md=MessageDigest.getInstance("SHA-256")
        parts.forEach { part->val bytes=part.toByteArray(Charsets.UTF_8)
            md.update(ByteBuffer.allocate(4).putInt(bytes.size).array());md.update(bytes) }
        return hex(md.digest())
    }
    private fun canonicalHash(w:TripSyncIntegration.Workbook):String {
        // Exact typed canonical cells, independent of input row order and source format. Reject
        // noncanonical data rather than quietly rewriting unrelated cells during an amount edit.
        val bytes=TripSyncCsv.encode(w)
        val sorted=w.copy(core=w.core.copy(events=w.core.events.sortedBy{it.eventUid}),extras=w.extras.copy(
            stays=w.extras.stays.sortedBy{it.uid},budget=w.extras.budget.sortedBy{it.uid},
            checklist=w.extras.checklist.sortedBy{it.uid}))
        require(TripSyncCsv.decode(bytes)==sorted)
        return hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
    fun capture(c:Context):Evidence? = try {
        require(id.matches(c.binding.tripUid)&&file.matches(c.binding.selectedFileId)&&id.matches(c.binding.selectionNonce))
        require(c.incarnation>0&&c.revision>=0&&hash.matches(c.baselinePayloadHash)&&hash.matches(c.anchorHash))
        require(c.remoteVersion.isNotBlank()&&c.remoteVersion.length<=512&&c.remoteVersion.none(Char::isISOControl))
        require(c.accountKey==null||hash.matches(c.accountKey))
        // The canonical gdrive- namespace is provider-linked for every MIME, including CSV/XLSX.
        val drive=c.binding.selectedFileId.startsWith("gdrive-")
        require(!drive||Regex("gdrive-[a-f0-9]{64}").matches(c.binding.selectedFileId))
        require(!(drive||c.binding.format==TripSyncIntegration.Format.GOOGLE_SHEETS)||c.accountKey!=null)
        require(c.workbook.core.trip.tripUid==c.binding.tripUid)
        Evidence(c.binding,c.incarnation,c.revision,c.baselinePayloadHash,c.anchorHash,c.remoteVersion,c.accountKey,canonicalHash(c.workbook))
    }catch(_:RuntimeException){null}catch(_:CharacterCodingException){null}
    /** Only exact existing ESTIMATE/ACTUAL rows; no new row, delete, rate change or REVIEW override. */
    fun review(c:Context,expected:Evidence,uid:String,actual:String):Review = try {
        require(capture(c)==expected&&c.revision<Long.MAX_VALUE)
        val before=c.workbook.extras.budget.single{it.uid==uid}
        require(!before.deleted&&before.fields.getValue("status") in setOf("ESTIMATE","ACTUAL"))
        require(amount.matches(actual))
        val normalized=BigDecimal(actual).stripTrailingZeros().toPlainString()
        if(before.fields.getValue("status")=="ACTUAL"&&before.fields.getValue("actual_amount")==normalized) {
            Review.NoChange
        }else{
            require(before.revision<Long.MAX_VALUE)
            val after=before.copy(fields=before.fields+mapOf("actual_amount" to normalized,"status" to "ACTUAL"),revision=before.revision+1)
            val changed=c.workbook.copy(extras=c.workbook.extras.copy(budget=c.workbook.extras.budget.map{if(it.uid==uid)after else it}))
            val afterHash=canonicalHash(changed)
            val key=digest(buildList {
                addAll(listOf("local-budget-actual/1",expected.binding.tripUid,expected.binding.selectedFileId,
                    expected.binding.format.name,expected.binding.selectionNonce,expected.incarnation.toString(),
                    expected.revision.toString(),expected.baselinePayloadHash,expected.anchorHash,expected.remoteVersion,expected.accountKey.orEmpty(),
                    expected.workbookHash,uid,afterHash))
                addAll(TripSyncExtras.encode(before));addAll(TripSyncExtras.encode(after))
            })
            Review.Ready(Plan(expected,uid,before,after,changed,key))
        }
    }catch(_:RuntimeException){Review.Held}catch(_:CharacterCodingException){Review.Held}
    /** Recompute from current exact evidence; never trust a caller-provided replacement workbook. */
    fun confirm(c:Context,expected:Evidence,uid:String,actual:String,approvedKey:String):Plan? =
        (review(c,expected,uid,actual) as? Review.Ready)?.plan?.takeIf{it.approvalKey==approvedKey}

    /** Disjoint status totals in original currencies: estimates not yet recorded, actuals recorded,
     * REVIEW rows counted separately rather than guessed. No exchange-rate or rounding inference. */
    fun totals(w:TripSyncIntegration.Workbook):Map<String,CurrencyTotals>? = try {
        canonicalHash(w)
        w.extras.budget.filterNot{it.deleted}.groupBy{it.fields.getValue("currency")}.toSortedMap().mapValues{(_,rows)->
            var estimate=BigDecimal.ZERO;var actual=BigDecimal.ZERO;var review=0
            rows.forEach{row->val f=row.fields
                when(f.getValue("status")){
                    "ESTIMATE"->estimate=estimate.add(BigDecimal(f.getValue("quantity")).multiply(BigDecimal(f.getValue("unit_price"))))
                    "ACTUAL"->actual=actual.add(BigDecimal(f.getValue("actual_amount")))
                    "REVIEW"->review++
                }
            }
            CurrencyTotals(estimate.stripTrailingZeros(),actual.stripTrailingZeros(),review)
        }
    }catch(_:RuntimeException){null}catch(_:CharacterCodingException){null}
}
