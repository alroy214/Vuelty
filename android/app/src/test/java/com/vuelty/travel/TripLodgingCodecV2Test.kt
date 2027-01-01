package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class TripLodgingCodecV2Test {
    private val kind=TripSyncExtras.Kind.STAY
    private val id="synthetic-trip"
    private val first=LocalDate.of(2031,6,1)
    private val stay=Stay("z-native","@Hotel \"שלום\" 🌍",first.plusDays(1),first.plusDays(2),
        "Street, 4\r\nSecond floor","=literal booking ref")
    private val tombstone=stay.copy(id="z-tombstone",name="Removed")
    private val native=TripSyncExtras.fromNativeStay(id,stay,3)
    private val deleted=TripSyncExtras.fromNativeStay(id,tombstone,4,deleted=true)
    private val legacyBytes=XlsxLiteralWorkbookFixture.syntheticWorkbook()
    private val legacy=TripWorkbookXlsx.decodeUnbound(legacyBytes)
    private val mixed=legacy.copy(extras=legacy.extras.copy(stays=legacy.extras.stays+listOf(native,deleted)))
    private fun fail(block:()->Any?)=assertTrue(runCatching(block).isFailure)
    private fun assertMixed(book:TripSyncIntegration.Workbook){
        assertEquals(mixed,book)
        assertNull(TripSyncExtras.nativeStay(book.extras.stays[0]))
        assertEquals(stay,TripSyncExtras.nativeStay(book.extras.stays[1]))
        assertNull(TripSyncExtras.nativeStay(book.extras.stays[2]))
        assertEquals(TripSyncExtras.NativeLodging(tombstone.name,tombstone.address,tombstone.reference),
            book.extras.stays[2].nativeLodging)
        assertTrue(book.extras.stays[2].deleted)
        assertEquals(listOf("","","",""),listOf("city","area","scenario","status").map(native.fields::getValue))
        assertEquals(listOf("s1"),book.extras.activeStays("ALL").map{it.uid})
    }

    @Test fun legacyCSVBytesAndV1StayCellsAreExactAndNativeDetailsRemainUnknown(){
        val trip=DriveSyncTrip("legacy-trip","Legacy",first,first.plusDays(2),"City",1,null,"EUR","ALL")
        val row=TripSyncExtras.Row(kind,trip.tripUid,"s1",mapOf(
            "check_in" to first.toString(),"check_out" to first.plusDays(1).toString(),"city" to "City",
            "area" to "Area","scenario" to "ALL","status" to "PLAN"),1,false)
        val book=TripSyncIntegration.Workbook(DriveSyncSnapshot(trip,emptyList()),
            TripSyncExtras.Snapshot(trip.tripUid,trip.startDate,trip.endDate,listOf(row),emptyList(),emptyList()))
        assertEquals(listOf("vuelty-sync-proposal/1","legacy-trip","s1","2031-06-01","2031-06-02",
            "City","Area","ALL","PLAN","1","false"),TripSyncExtras.encode(row))
        val bytes=TripSyncCsv.encode(book)
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        assertEquals("72b189ebf3609c78d15642c6ffb4527eb0ad96681a7f238624a0f071d2fb8e43",hash)
        assertArrayEquals(bytes,TripSyncCsv.encode(TripSyncCsv.decode(bytes)))
        assertEquals(book,TripSyncCsv.decode(bytes))
        assertNull(TripSyncExtras.nativeStay(row))
    }

    @Test fun nativeLodgingRoundTripsMixedCSVXLSXAndTypedSheetsWithoutInventingMetadata(){
        val csv=TripSyncCsv.encode(mixed)
        assertMixed(TripSyncCsv.decode(csv))
        assertArrayEquals(csv,TripSyncCsv.encode(TripSyncCsv.decode(csv)))
        assertTrue(csv.toString(Charsets.UTF_8).contains("VUELTY_TEXT:@Hotel"))
        assertTrue(csv.toString(Charsets.UTF_8).contains("VUELTY_TEXT:=literal booking ref"))

        val bytes=xlsx(mixed.extras.stays)
        val binding=TripSyncIntegration.Binding(id,"fixture-file",TripSyncIntegration.Format.XLSX,"fixture-nonce")
        val read=TripWorkbookXlsx.read(binding,"v2",bytes)
        assertMixed(read.workbook)
        assertArrayEquals(bytes,TripWorkbookXlsx.export(read.identity,binding,"v2",bytes,read.workbook).content)
        val changedNative=native.copy(nativeLodging=checkNotNull(native.nativeLodging).copy(name="Changed hotel"))
        val changed=mixed.copy(extras=mixed.extras.copy(stays=listOf(mixed.extras.stays.first(),changedNative,deleted)))
        val updated=TripWorkbookXlsx.export(read.identity,binding,"v2",bytes,changed)
        assertEquals(changed,TripWorkbookXlsx.read(binding,"v2",updated.content).workbook)
        // Schema changes may not be smuggled through a normal replacement export.
        val oldRead=TripWorkbookXlsx.read(binding,"v1",legacyBytes)
        fail{TripWorkbookXlsx.export(oldRead.identity,binding,"v1",legacyBytes,mixed)}
        fail{TripWorkbookXlsx.export(read.identity,binding,"v2",bytes,legacy)}
        assertMixed(readSheet(grids(mixed)))
        assertEquals(mixed.extras.stays,TripSyncExtras.decodeStored(kind,mixed.extras.stays.map(TripSyncExtras::encode)))
    }

    @Test fun malformedExtensionsAndUnsafeTypedCellsFailClosedAndV2NeverEntersV1Merge(){
        val header=TripSyncExtras.lodgingHeaders
        val v1=mixed.extras.stays.first()
        val oldPadded=TripSyncExtras.encodeTableRow(v1,header)
        val fresh=TripSyncExtras.encode(native)
        val f=header.indexOf("lodging_name")
        fail{TripSyncExtras.decode(kind,header,listOf(oldPadded))} // ambiguous V2 header, no V2 row
        fail{TripSyncExtras.decode(kind,header,listOf(oldPadded.toMutableList().also{it[f]="invented"},fresh))}
        fail{TripSyncExtras.decode(kind,kind.headers,listOf(fresh.take(kind.headers.size)))}
        fail{TripSyncExtras.decode(kind,header.dropLast(1),listOf(fresh.dropLast(1)))}
        fail{TripSyncExtras.decode(kind,header,listOf(fresh.toMutableList().also{it[f]=""}))}
        fail{TripSyncExtras.decodeStored(kind,listOf(TripSyncExtras.encode(v1),fresh.toMutableList().also{it[2]=v1.uid}))}
        fail{TripSyncExtras.fromNativeStay(id,stay.copy(name="bad\u0000value"),1)}
        fail{TripSyncExtras.fromNativeStay(id,stay.copy(reference="bad\uD800value"),1)}
        val csv=TripSyncCsv.encode(mixed).toString(Charsets.UTF_8)
        fail{TripSyncCsv.decode(csv.replaceFirst("\"lodging_reference\"","\"unknown_reference\"").toByteArray())}
        fail{TripSyncCsv.decode(csv.replaceFirst(TripSyncExtras.LODGING_VERSION,TripSyncExtras.VERSION).toByteArray())}
        fail{TripWorkbookXlsx.decodeUnbound(xlsxRows(header.dropLast(1)+"unknown_reference",listOf(oldPadded,fresh)))}
        fail{TripWorkbookXlsx.decodeUnbound(xlsxRows(header,listOf(oldPadded.toMutableList().also{it[f]="invented"},fresh)))}
        val sheet=grids(mixed)
        val stayGrid=sheet.single{it.name=="Stays"}
        for(cell in listOf(GoogleTripReadContract.Cell.Number("123"),GoogleTripReadContract.Cell.Formula)){
            val invalid=stayGrid.copy(rows=stayGrid.rows.toMutableList().also{rows->
                rows[1]=rows[1].toMutableList().also{it[f]=cell}
            })
            fail{readSheet(sheet.map{if(it.name=="Stays")invalid else it})}
        }
        assertFalse(TripSyncExtras.mergeWorkbook(legacy.extras,legacy.extras,mixed.extras,
            first,first.plusDays(2),"ALL").canApply)
        assertFalse(TripSyncExtras.mergeWorkbook(mixed.extras,mixed.extras,mixed.extras,
            first,first.plusDays(2),"ALL").canApply)
        val b=TripSyncIntegration.Binding(id,"fixture-file",TripSyncIntegration.Format.CSV,"nonce")
        assertTrue(TripSyncIntegration.review(b,0,TripSyncIntegration.Base(b,legacy),
            TripSyncIntegration.Local(0,legacy),TripSyncIntegration.Remote(b.selectedFileId,b.format,"next",mixed))
            is TripSyncIntegration.Review.Blocked)
    }

    private fun xmlText(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
        .replace("\r","&#13;")
    private fun xlsx(rows:List<TripSyncExtras.Row>):ByteArray{
        val header=TripSyncExtras.lodgingHeaders
        return xlsxRows(header,rows.map{TripSyncExtras.encodeTableRow(it,header)})
    }
    private fun xlsxRows(header:List<String>,rows:List<List<String>>):ByteArray{
        val cells=listOf(header)+rows
        val ns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val content=buildString{
            append("<worksheet xmlns=\"$ns\"><sheetData>")
            cells.forEachIndexed{r,row->
                append("<row r=\"${r+1}\">")
                row.forEachIndexed{c,value->
                    val ref="${'A'+c}${r+1}"
                    when{
                        r>0&&header[c]=="revision"->append("<c r=\"$ref\" t=\"n\"><v>$value</v></c>")
                        r>0&&header[c]=="deleted"->append("<c r=\"$ref\" t=\"b\"><v>${if(value=="true")1 else 0}</v></c>")
                        else->append("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xmlText(value)}</t></is></c>")
                    }
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }.toByteArray()
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use{zip->
            ZipInputStream(legacyBytes.inputStream()).use{input->
                var replacements=0
                while(true){
                    val entry=input.nextEntry?:break
                    val part=input.readBytes()
                    zip.putNextEntry(ZipEntry(entry.name))
                    zip.write(if(entry.name=="xl/worksheets/sheet3.xml"){replacements++;content}else part)
                    zip.closeEntry()
                }
                assertEquals(1,replacements)
            }
        }
        return out.toByteArray()
    }

    private fun grids(book:TripSyncIntegration.Workbook):List<GoogleTripReadContract.Grid>{
        fun text(value:String):GoogleTripReadContract.Cell=GoogleTripReadContract.Cell.Text(value)
        fun grid(name:String,headers:List<String>,rows:List<List<String>>)=
            GoogleTripReadContract.Grid(name,headers.map(::text),rows.map{it.map(::text)})
        val stayHeaders=TripSyncExtras.tableHeaders(kind,book.extras.stays)
        return listOf(grid("Trip",DriveTripSyncSchema.tripHeaders,listOf(DriveTripSyncSchema.encodeTrip(book.core.trip))),
            grid("Vuelty Sync",DriveTripSyncSchema.eventHeaders,book.core.events.map(DriveTripSyncSchema::encodeEvent)),
            grid("Stays",stayHeaders,book.extras.stays.map{TripSyncExtras.encodeTableRow(it,stayHeaders)}),
            grid("Budget",TripSyncExtras.Kind.BUDGET.headers,book.extras.budget.map(TripSyncExtras::encode)),
            grid("Checklist",TripSyncExtras.Kind.CHECK.headers,book.extras.checklist.map(TripSyncExtras::encode)))
    }
    private fun readSheet(tables:List<GoogleTripReadContract.Grid>):TripSyncIntegration.Workbook {
        val key="a".repeat(64)
        val port=object:GoogleTripReadContract.SelectedFilePort{
            override val accountKey=key
            override val picked=GoogleTripReadContract.Picked(key,"fixture-file",GoogleTripReadContract.Mime.SHEET,"nonce")
            override val grantedScopes=setOf(GoogleTripReadContract.SCOPE)
            override fun metadata()=GoogleTripReadContract.Metadata("fixture-file",GoogleTripReadContract.Mime.SHEET,"7",null,true,false,null)
            override fun openBlob()=error("No blob read")
            override fun readOwnedGrid()=tables
            override fun close()=Unit
        }
        return GoogleTripReadContract.read(port).workbook
    }
}
