package com.vuelty.travel

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class TripBudgetActualReviewTest {
    private val kind=TripSyncExtras.Kind.BUDGET
    private val bytes=XlsxLiteralWorkbookFixture.syntheticFormulaFreeWorkbook()
    private val base=TripWorkbookXlsx.decodeUnbound(bytes)
    private val row=base.extras.budget.single()
    private fun context(w:TripSyncIntegration.Workbook=base,format:TripSyncIntegration.Format=TripSyncIntegration.Format.CSV)=
        TripBudgetActualReview.Context(TripSyncIntegration.Binding(w.core.trip.tripUid,"fixture-file",format,"selection"),
            17,5,"a".repeat(64),"b".repeat(64),"source-version-1",if(format==TripSyncIntegration.Format.GOOGLE_SHEETS)"d".repeat(64)else null,w)
    private fun key(c:TripBudgetActualReview.Context)=checkNotNull(TripBudgetActualReview.capture(c))
    private fun ready(c:TripBudgetActualReview.Context,amount:String="12.340000")=
        (TripBudgetActualReview.review(c,key(c),row.uid,amount) as TripBudgetActualReview.Review.Ready).plan
    private fun withRows(vararg rows:TripSyncExtras.Row)=base.copy(extras=base.extras.copy(budget=rows.toList()))
    private fun assertExactChanged(before:TripSyncIntegration.Workbook,p:TripBudgetActualReview.Plan,amount:String){
        val old=before.extras.budget.single{it.uid==row.uid}
        assertEquals(old,p.before)
        assertEquals(old.copy(fields=old.fields+mapOf("actual_amount" to amount,"status" to "ACTUAL"),revision=old.revision+1),p.after)
        assertEquals(before.copy(extras=before.extras.copy(budget=before.extras.budget.map{if(it.uid==row.uid)p.after else it})),p.replacement)
        val changed=TripSyncExtras.encode(old).zip(TripSyncExtras.encode(p.after)).mapIndexedNotNull{i,(a,b)->
            kind.headers[i].takeIf{a!=b}}.toSet()
        val expected=setOf("actual_amount","revision")+(if(old.fields["status"]!="ACTUAL")setOf("status")else emptySet())
        assertEquals(expected,changed)
    }
    @Test fun sameExactBudgetReviewFromCSVXLSXAndTypedSheetsPreservesAllOtherCells(){
        val csv=TripSyncCsv.decode(TripSyncCsv.encode(base))
        val sheet=readSheet(base)
        assertEquals(base,csv);assertEquals(base,sheet)
        val inputs=listOf(TripSyncIntegration.Format.CSV to csv,TripSyncIntegration.Format.XLSX to base,
            TripSyncIntegration.Format.GOOGLE_SHEETS to sheet)
        val plans=inputs.map{(format,book)->
            val c=context(book,format);val p=ready(c)
            assertExactChanged(book,p,"12.34")
            assertEquals(p,TripBudgetActualReview.confirm(c,key(c),row.uid,"12.34",p.approvalKey))
            p
        }
        assertEquals(1,plans.map{it.evidence.workbookHash}.distinct().size)
        assertEquals(1,plans.map{it.replacement}.distinct().size)
        assertEquals(3,plans.map{it.approvalKey}.distinct().size) // exact format remains bound
        val changed=plans.first().replacement
        assertEquals(changed,TripSyncCsv.decode(TripSyncCsv.encode(changed)))
        assertEquals(changed,readSheet(changed))
        val xb=context(base,TripSyncIntegration.Format.XLSX).binding
        val read=TripWorkbookXlsx.read(xb,"source-version-1",bytes)
        val exported=TripWorkbookXlsx.export(read.identity,xb,"source-version-1",bytes,changed)
        assertEquals(changed,TripWorkbookXlsx.read(xb,"source-version-1",exported.content).workbook)
        assertEquals(base,TripWorkbookXlsx.decodeUnbound(bytes)) // original immutable fixture unchanged
        val c=context(changed).copy(revision=6)
        assertEquals(TripBudgetActualReview.Review.NoChange,TripBudgetActualReview.review(c,key(c),row.uid,"12.3400"))
        assertExactChanged(changed,ready(c,"0"),"0") // explicit correction; zero is a real amount
    }
    @Test fun staleApprovalForeignIdentityAndInvalidOrProtectedRowsFailClosed(){
        val c=context();val evidence=key(c);val p=ready(c)
        val other=base.copy(extras=base.extras.copy(checklist=base.extras.checklist.map{it.copy(fields=it.fields+("notes" to "changed unrelated cell"))}))
        val stale=listOf(c.copy(revision=6),c.copy(incarnation=18),c.copy(anchorHash="c".repeat(64)),
            c.copy(baselinePayloadHash="c".repeat(64)),c.copy(remoteVersion="v2"),c.copy(accountKey="e".repeat(64)),
            c.copy(binding=c.binding.copy(selectedFileId="other-file")),c.copy(binding=c.binding.copy(selectionNonce="other")),
            c.copy(binding=c.binding.copy(tripUid="foreign-trip")),c.copy(binding=c.binding.copy(format=TripSyncIntegration.Format.XLSX)),
            c.copy(workbook=other))
        stale.forEach { assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(it,evidence,row.uid,"12.34"))
            assertNull(TripBudgetActualReview.confirm(it,evidence,row.uid,"12.34",p.approvalKey)) }
        val sheets=context(base,TripSyncIntegration.Format.GOOGLE_SHEETS)
        assertNull(TripBudgetActualReview.capture(sheets.copy(accountKey=null)))
        assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(sheets.copy(accountKey="e".repeat(64)),key(sheets),row.uid,"12.34"))
        // Provider canonical file ID is the same across accounts for every MIME. Capture cannot
        // establish account authority, but a prior exact review cannot transfer to another account.
        listOf(GoogleTripReadContract.Mime.CSV,GoogleTripReadContract.Mime.XLSX).forEach{mime->
            val binding=GoogleTripReadContract.Binding("d".repeat(64),"fixture-file",mime,"selection",
                base.core.trip.tripUid,"7",null,"f".repeat(64))
            val linked=context(base,mime.format).copy(binding=binding.canonicalBinding(),
                remoteVersion=binding.observedVersion(),accountKey=binding.accountKey)
            val linkedKey=key(linked);val approved=ready(linked)
            assertTrue(linked.binding.selectedFileId.startsWith("gdrive-"))
            assertNull(TripBudgetActualReview.capture(linked.copy(accountKey=null)))
            assertNull(TripBudgetActualReview.capture(linked.copy(binding=linked.binding.copy(selectedFileId="gdrive-invalid"))))
            val wrong=binding.copy(accountKey="e".repeat(64))
            assertEquals(linked.binding,wrong.canonicalBinding())
            listOf(linked.copy(accountKey=wrong.accountKey),
                linked.copy(accountKey=wrong.accountKey,remoteVersion=wrong.observedVersion())).forEach{otherAccount->
                assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(otherAccount,linkedKey,row.uid,"12.34"))
                assertNull(TripBudgetActualReview.confirm(otherAccount,linkedKey,row.uid,"12.34",approved.approvalKey))
            }
            assertEquals(approved,TripBudgetActualReview.confirm(linked,linkedKey,row.uid,"12.34",approved.approvalKey))
        }
        assertNull(TripBudgetActualReview.confirm(c,evidence,row.uid,"13",p.approvalKey))
        assertNull(TripBudgetActualReview.confirm(c,evidence,row.uid,"12.34","0".repeat(64)))
        listOf("","-1","1e2"," 1","1,23","0.1234567","1000000000000","=1").forEach{
            assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(c,evidence,row.uid,it))}
        assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(c,evidence,"missing","12"))
        listOf(row.copy(deleted=true),row.copy(fields=row.fields+("status" to "REVIEW")),row.copy(revision=Long.MAX_VALUE)).forEach{
            val v=context(withRows(it));assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(v,key(v),row.uid,"12"))}
        val exhausted=c.copy(revision=Long.MAX_VALUE)
        assertEquals(TripBudgetActualReview.Review.Held,TripBudgetActualReview.review(exhausted,key(exhausted),row.uid,"12"))
        assertNull(TripBudgetActualReview.capture(context(withRows(row,row))))
        assertNull(TripBudgetActualReview.capture(context(withRows(row.copy(tripUid="foreign-trip")))))
        assertNull(TripBudgetActualReview.capture(context(withRows(row.copy(fields=row.fields+("quantity" to "2.00"))))))
    }
    @Test fun totalsSeparateOpenAndRecordedAmountsByCurrencyWithoutGuessingReviewOrRates(){
        fun item(uid:String,currency:String,status:String,quantity:String,price:String,actual:String="",deleted:Boolean=false)=
            row.copy(uid=uid,fields=row.fields+mapOf("currency" to currency,"status" to status,"quantity" to quantity,
                "unit_price" to price,"actual_amount" to actual,"exchange_rate_ils" to ""),deleted=deleted)
        val book=withRows(row,item("b2","EUR","ACTUAL","3","5","12.34"),
            item("b3","USD","ESTIMATE","2.5","4.2"),item("b4","USD","ACTUAL","1","2","0"),
            item("b5","EUR","REVIEW","9","9","99"),item("b6","USD","ESTIMATE","10","10",deleted=true))
        val totals=checkNotNull(TripBudgetActualReview.totals(book))
        assertEquals(setOf("EUR","USD"),totals.keys)
        assertEquals(TripBudgetActualReview.CurrencyTotals(BigDecimal("9"),BigDecimal("12.34"),1),totals.getValue("EUR"))
        assertEquals(TripBudgetActualReview.CurrencyTotals(BigDecimal("10.5"),BigDecimal.ZERO,0),totals.getValue("USD"))
        assertNull(TripBudgetActualReview.totals(withRows(row.copy(fields=row.fields+("currency" to "BAD!")))))
    }

    private fun readSheet(book:TripSyncIntegration.Workbook):TripSyncIntegration.Workbook {
        fun text(v:String)=GoogleTripReadContract.Cell.Text(v)
        val numeric=setOf("traveler_count","budget_amount","quantity","unit_price","exchange_rate_ils","actual_amount","revision")
        val boolean=setOf("include_default","locked","deleted")
        fun grid(name:String,headers:List<String>,rows:List<List<String>>)=GoogleTripReadContract.Grid(name,headers.map(::text),
            rows.map{row->row.mapIndexed{i,v->when{
                headers[i] in numeric && v.isNotEmpty()->GoogleTripReadContract.Cell.Number(v)
                headers[i] in boolean->GoogleTripReadContract.Cell.BooleanValue(v=="true")
                else->text(v)
            }}})
        val stayHeaders=TripSyncExtras.tableHeaders(TripSyncExtras.Kind.STAY,book.extras.stays)
        val tables=listOf(grid("Trip",DriveTripSyncSchema.tripHeaders,listOf(DriveTripSyncSchema.encodeTrip(book.core.trip))),
            grid("Vuelty Sync",DriveTripSyncSchema.eventHeaders,book.core.events.map(DriveTripSyncSchema::encodeEvent)),
            grid("Stays",stayHeaders,book.extras.stays.map{TripSyncExtras.encodeTableRow(it,stayHeaders)}),
            grid("Budget",kind.headers,book.extras.budget.map(TripSyncExtras::encode)),
            grid("Checklist",TripSyncExtras.Kind.CHECK.headers,book.extras.checklist.map(TripSyncExtras::encode)))
        val account="a".repeat(64)
        return GoogleTripReadContract.read(object:GoogleTripReadContract.SelectedFilePort{
            override val accountKey=account
            override val picked=GoogleTripReadContract.Picked(account,"fixture-file",GoogleTripReadContract.Mime.SHEET,"selection")
            override val grantedScopes=setOf(GoogleTripReadContract.SCOPE)
            override fun metadata()=GoogleTripReadContract.Metadata("fixture-file",GoogleTripReadContract.Mime.SHEET,"7",null,true,false,null)
            override fun openBlob()=error("No blob read")
            override fun readOwnedGrid()=tables
            override fun close()=Unit
        }).workbook
    }
}
