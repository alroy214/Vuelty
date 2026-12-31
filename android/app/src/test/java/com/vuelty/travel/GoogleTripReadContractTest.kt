package com.vuelty.travel

import java.io.ByteArrayInputStream
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class GoogleTripReadContractTest {
    private val g=GoogleTripReadContract
    private val account="a".repeat(64)
    private val file="fixture-file"
    private val trip=DriveSyncTrip("fixture-trip","Synthetic",LocalDate.of(2031,6,1),LocalDate.of(2031,6,2),"City",1,null,"EUR","ALL")
    private val workbook=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
        TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,emptyList(),emptyList(),emptyList()))
    private class Port(override val accountKey:String,override val picked:GoogleTripReadContract.Picked,
        val before:GoogleTripReadContract.Metadata,var after:GoogleTripReadContract.Metadata=before,
        override val grantedScopes:Set<String> = setOf(GoogleTripReadContract.SCOPE),
        val payload:ByteArray=byteArrayOf(),val tables:List<GoogleTripReadContract.Grid> = emptyList()
    ):GoogleTripReadContract.SelectedFilePort{
        var metadataReads=0;var dataReads=0;var closed=false
        override fun metadata()=if(metadataReads++==0)before else after
        override fun openBlob()=ByteArrayInputStream(payload).also{dataReads++}
        override fun readOwnedGrid()=tables.also{dataReads++}
        override fun close(){closed=true}
    }
    private fun csv(version:String="1",acct:String=account,scopes:Set<String> = setOf(g.SCOPE),
        authorized:Boolean=true,trashed:Boolean=false,book:TripSyncIntegration.Workbook=workbook):Port{
        val raw=TripSyncCsv.encode(book)
        val pick=GoogleTripReadContract.Picked(acct,file,GoogleTripReadContract.Mime.CSV,"fixture-nonce")
        return Port(acct,pick,GoogleTripReadContract.Metadata(file,GoogleTripReadContract.Mime.CSV,version,"revision-"+version,authorized,trashed,raw.size.toLong()),
            grantedScopes=scopes,payload=raw)
    }
    private fun denied(port:Port,prior:GoogleTripReadContract.Binding?=null){
        assertTrue(runCatching { g.read(port,prior) }.isFailure);assertTrue(port.closed)
    }
    @Test fun exactSelectedCsvAndReopenWithVersionInterlock(){
        val port=csv();val snap=g.read(port)
        assertEquals(workbook,snap.workbook);assertEquals(2,port.metadataReads);assertEquals(1,port.dataReads);assertTrue(port.closed)
        assertEquals(trip.tripUid,snap.binding.tripUid)
        val other=g.read(csv(acct="b".repeat(64)))
        assertEquals(snap.binding.canonicalBinding().selectedFileId,other.binding.canonicalBinding().selectedFileId)
        assertNotEquals(snap.binding.observedVersion(),other.binding.observedVersion())
        assertEquals(snap.binding.contentSha256,other.binding.contentSha256)
        val next=g.read(csv("2"),snap.binding);assertEquals("2",next.binding.version)
        denied(csv("1"),next.binding)
        denied(csv(acct="b".repeat(64)),snap.binding)
        denied(csv(book=workbook.copy(core=workbook.core.copy(trip=trip.copy(title="Changed")))),snap.binding)
    }
    @Test fun remotePermissionAndRevisionRacesFailClosed(){
        val wrong=csv(scopes=setOf(g.SCOPE,"https://www.googleapis.com/auth/drive"))
        denied(wrong);assertEquals(0,wrong.dataReads)
        denied(csv(authorized=false));denied(csv(trashed=true))
        val moving=csv();moving.after=moving.before.copy(version="2",headRevision="revision-2")
        denied(moving);assertEquals(1,moving.dataReads)
        val wrongId=csv();wrongId.after=wrongId.before.copy(id="different")
        denied(wrongId)
    }
    private fun text(value:String)=GoogleTripReadContract.Cell.Text(value)
    private fun grid(name:String,header:List<String>,rows:List<List<String>>)=GoogleTripReadContract.Grid(name,header.map(::text),rows.map{it.map(::text)})
    private fun sheet(tables:List<GoogleTripReadContract.Grid>):Port{
        val pick=GoogleTripReadContract.Picked(account,file,GoogleTripReadContract.Mime.SHEET,"fixture-nonce")
        return Port(account,pick,GoogleTripReadContract.Metadata(file,GoogleTripReadContract.Mime.SHEET,"7",null,true,false,null),tables=tables)
    }
    @Test fun selectedNativeSheetUsesExactLiteralCanonicalRowsAndRejectsFormula(){
        val tables=listOf(grid("Trip",DriveTripSyncSchema.tripHeaders,listOf(DriveTripSyncSchema.encodeTrip(trip))),
            grid("Vuelty Sync",DriveTripSyncSchema.eventHeaders,emptyList()),
            grid("Stays",TripSyncExtras.Kind.STAY.headers,emptyList()),
            grid("Budget",TripSyncExtras.Kind.BUDGET.headers,emptyList()),
            grid("Checklist",TripSyncExtras.Kind.CHECK.headers,emptyList()))
        val snap=g.read(sheet(tables));assertEquals(workbook,snap.workbook)
        assertEquals(TripSyncIntegration.Format.GOOGLE_SHEETS,snap.remote().format)
        val first=tables.first()
        val malformed=first.copy(rows=listOf(first.rows.single().toMutableList().also { it[1]=GoogleTripReadContract.Cell.Formula }))
        denied(sheet(listOf(malformed)+tables.drop(1)))
        val numericIdentity=first.copy(rows=listOf(first.rows.single().toMutableList().also {
            it[first.header.indexOf(text("trip_uid"))]=GoogleTripReadContract.Cell.Number("123")
        }))
        denied(sheet(listOf(numericIdentity)+tables.drop(1)))
        denied(sheet(tables+tables.first()))
        denied(sheet(tables.dropLast(1)))
    }

    @Test fun sheetRevisionMustUseTextOutsideSafeDoubleIntegerRange(){
        val checklist=TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,trip.tripUid,"fixture-check",mapOf(
            "title" to "Check","status" to "OPEN","scenario" to "ALL","due_date" to "","notes" to ""),0,false)
        val header=TripSyncExtras.Kind.CHECK.headers
        val row:List<GoogleTripReadContract.Cell> = TripSyncExtras.encode(checklist).map(::text)
        val idx=header.indexOf("revision")
        fun rows(cell:GoogleTripReadContract.Cell)=listOf(
            grid("Trip",DriveTripSyncSchema.tripHeaders,listOf(DriveTripSyncSchema.encodeTrip(trip))),
            grid("Vuelty Sync",DriveTripSyncSchema.eventHeaders,emptyList()),
            grid("Stays",TripSyncExtras.Kind.STAY.headers,emptyList()),
            grid("Budget",TripSyncExtras.Kind.BUDGET.headers,emptyList()),
            GoogleTripReadContract.Grid("Checklist",header.map(::text),listOf(row.toMutableList().also{it[idx]=cell})))
        val max=g.read(sheet(rows(GoogleTripReadContract.Cell.Number("9007199254740991"))))
        assertEquals(9007199254740991L,max.workbook.extras.checklist.single().revision)
        denied(sheet(rows(GoogleTripReadContract.Cell.Number("9007199254740992"))))
        val exactText=g.read(sheet(rows(text("9007199254740992"))))
        assertEquals(9007199254740992L,exactText.workbook.extras.checklist.single().revision)
    }
    @Test fun retainedSelectionRequiresExactPriorAndCurrentProviderAuthorization(){
        val prior=g.read(csv()).binding
        fun retained(acct:String=account,id:String=file,allowed:Boolean=true):Port {
            val normal=csv("2",acct,authorized=allowed)
            val pick=normal.picked.copy(fileId=id,evidence=GoogleTripReadContract.SelectionEvidence.RETAINED_BOUND)
            return Port(acct,pick,normal.before,payload=normal.payload)
        }
        val initial=retained();denied(initial);assertEquals(0,initial.metadataReads)
        val other=retained("b".repeat(64));denied(other,prior);assertEquals(0,other.metadataReads)
        val wrongFile=retained(id="different-file");denied(wrongFile,prior);assertEquals(0,wrongFile.metadataReads)
        val revoked=retained(allowed=false);denied(revoked,prior);assertEquals(0,revoked.dataReads)
        val exact=retained();assertEquals("2",g.read(exact,prior).binding.version)
        assertEquals(2,exact.metadataReads);assertEquals(1,exact.dataReads)
    }
}
