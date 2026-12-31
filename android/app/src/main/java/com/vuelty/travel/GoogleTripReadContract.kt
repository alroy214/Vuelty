package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Source-only contract. Not an OAuth SDK, live provider, writer or UI.
 * A real provider must supply the exact picker/app-access evidence; a pasted ID or SAF URI is insufficient. */
internal object GoogleTripReadContract {
    const val SCOPE="https://www.googleapis.com/auth/drive.file"
    private const val MAX_BYTES=5_000_000
    private val filePattern=Regex("[A-Za-z0-9_-]{1,200}")
    private val shaPattern=Regex("[0-9a-f]{64}")
    enum class Mime(val value:String,val format:TripSyncIntegration.Format) {
        XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",TripSyncIntegration.Format.XLSX),
        CSV("text/csv",TripSyncIntegration.Format.CSV),
        SHEET("application/vnd.google-apps.spreadsheet",TripSyncIntegration.Format.GOOGLE_SHEETS)
    }
    enum class SelectionEvidence { PICKER, RETAINED_BOUND }
    data class Picked(val accountKey:String,val fileId:String,val mime:Mime,val selectionNonce:String,
        val evidence:SelectionEvidence=SelectionEvidence.PICKER)
    /** Fresh scoped provider session. No token crosses or is persisted by this contract. */
    interface SelectedFilePort : AutoCloseable {
        val accountKey:String
        val grantedScopes:Set<String>
        /** Original provider selection; RETAINED_BOUND requires the exact previously committed prior binding,
         * fresh scoped account proof and current app authorization, never a user-entered ID. */
        val picked:Picked
        fun metadata():Metadata
        fun openBlob():InputStream
        /** Exact five named owned tabs in one bounded response, preserving typed user-entered cells.
         * No formulas or computed effective values; actual provider implementation is a separate review. */
        fun readOwnedGrid():List<Grid>
    }
    data class Metadata(val id:String,val mime:Mime,val version:String,val headRevision:String?,
        val appAuthorized:Boolean,val trashed:Boolean,val size:Long?)
    sealed interface Cell {
        data class Text(val value:String):Cell
        data class Number(val lexical:String):Cell
        data class BooleanValue(val value:Boolean):Cell
        data object Blank:Cell
        data object Formula:Cell
    }
    data class Grid(val name:String,val header:List<Cell>,val rows:List<List<Cell>>)
    data class Binding(val accountKey:String,val fileId:String,val mime:Mime,val selectionNonce:String,
        val tripUid:String,val version:String,val headRevision:String?,val contentSha256:String) {
        init {
            require(shaPattern.matches(accountKey)&&filePattern.matches(fileId)&&
                stable(selectionNonce)&&stable(tripUid)&&versionToken(version) &&
                (headRevision==null||opaque(headRevision))&&shaPattern.matches(contentSha256))
        }
        /** Globally bind the provider file across accounts; account identity remains in Binding.
         * Never conflate an Android SAF URI with a Drive file. */
        fun canonicalBinding()=TripSyncIntegration.Binding(tripUid,
            "gdrive-"+digest(listOf("drive-file/1",fileId)),mime.format,selectionNonce)
        fun observedVersion()=digest(listOf("google-trip-observation/2",accountKey,fileId,mime.name,selectionNonce,tripUid,version,headRevision,contentSha256))
    }
    data class Snapshot(val binding:Binding,val workbook:TripSyncIntegration.Workbook) {
        fun remote()=TripSyncIntegration.Remote(binding.canonicalBinding().selectedFileId,binding.mime.format,
            binding.observedVersion(),workbook)
    }
    private fun stable(value:String)=Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(value)
    private fun opaque(value:String)=value.length in 1..512&&value.none { it.isISOControl()||it.isWhitespace() }
    private fun versionToken(value:String)=Regex("[1-9][0-9]{0,18}").matches(value)&&value.toLongOrNull()!=null
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){ "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    private fun hash(bytes:ByteArray)=hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun digest(values:List<String?>):String {
        val md=MessageDigest.getInstance("SHA-256")
        values.forEach { value ->
            if(value==null) md.update(0.toByte()) else {
                md.update(1.toByte()); val bytes=value.toByteArray(StandardCharsets.UTF_8)
                md.update(byteArrayOf((bytes.size ushr 24).toByte(),(bytes.size ushr 16).toByte(),(bytes.size ushr 8).toByte(),bytes.size.toByte()))
                md.update(bytes)
            }
        }
        return hex(md.digest())
    }
    private fun requireMetadata(meta:Metadata,pick:Picked) {
        require(meta.id==pick.fileId&&meta.mime==pick.mime&&meta.appAuthorized&&!meta.trashed&&versionToken(meta.version))
        require(meta.headRevision==null||opaque(meta.headRevision))
        if(meta.mime!=Mime.SHEET)require(meta.headRevision!=null&&meta.size!=null&&meta.size in 1..MAX_BYTES.toLong())
    }
    private fun boundedBlob(input:InputStream):ByteArray=input.use {
        val bytes=ByteArrayOutputStream();val chunk=ByteArray(8192)
        while(true){
            val n=it.read(chunk)
            if(n<0)break
            require(n>0&&bytes.size()+n<=MAX_BYTES)
            bytes.write(chunk,0,n)
        }
        bytes.toByteArray().also { require(it.isNotEmpty()) }
    }
    private fun literal(cell:Cell):String=when(cell){
        is Cell.Text->cell.value
        is Cell.Number->cell.lexical.also {
            require(Regex("-?(0|[1-9][0-9]{0,15})(\\.[0-9]{1,6})?").matches(it))
            // Google NumberValue is a double. Reject integers outside its exact safe range;
            // a larger canonical Long revision must arrive as an explicit text cell.
            require(it.toBigDecimal().abs()<=java.math.BigDecimal("9007199254740991"))
        }
        is Cell.BooleanValue->cell.value.toString()
        Cell.Blank->""
        Cell.Formula->throw IllegalArgumentException("FORMULA_IN_OWNED_CELL")
    }.also { require(it.length<=8192&&'\u0000' !in it) }

    private fun sheets(grids:List<Grid>):Pair<TripSyncIntegration.Workbook,String>{
        val expected=setOf("Trip","Vuelty Sync","Stays","Budget","Checklist")
        require(grids.size==expected.size&&grids.map { it.name }.toSet()==expected)
        require(grids.sumOf { it.rows.size.toLong() }<=DriveTripSyncSchema.MAX_EVENTS+1L)
        var byteCount=0L
        fun cells(row:List<Cell>):List<String>{
            require(row.size<=64)
            return row.map { literal(it).also { v ->
                byteCount+=v.toByteArray(StandardCharsets.UTF_8).size+4L
                require(byteCount<=DriveTripSyncSchema.MAX_TABLE_CHARS)
            } }
        }
        val numeric=setOf("traveler_count","budget_amount","quantity","unit_price","revision","exchange_rate_ils","actual_amount")
        val flags=setOf("include_default","locked","deleted")
        val tables=grids.associate { grid ->
            require(grid.header.all { it is Cell.Text })
            val header=cells(grid.header)
            grid.name to (header to grid.rows.map { row ->
                require(row.size==header.size)
                row.zip(header).forEach { (cell,key) ->
                    when(cell){
                        is Cell.Number -> require(key in numeric)
                        is Cell.BooleanValue -> require(key in flags)
                        Cell.Formula -> error("FORMULA_IN_OWNED_CELL")
                        else -> Unit
                    }
                }
                cells(row)
            })
        }
        val trip=tables.getValue("Trip")
        val events=tables.getValue("Vuelty Sync")
        val core=DriveTripSyncSchema.decode(trip.first,trip.second.single(),events.first,events.second)
        fun extras(name:String,kind:TripSyncExtras.Kind)=tables.getValue(name).let { TripSyncExtras.decode(kind,it.first,it.second) }
        val t=core.trip
        val e=TripSyncExtras.validate(TripSyncExtras.Snapshot(t.tripUid,t.startDate,t.endDate,
            extras("Stays",TripSyncExtras.Kind.STAY),extras("Budget",TripSyncExtras.Kind.BUDGET),
            extras("Checklist",TripSyncExtras.Kind.CHECK)))
        fun typed(cell:Cell)=listOf(when(cell){
            is Cell.Text->"text";is Cell.Number->"number";is Cell.BooleanValue->"boolean"
            Cell.Blank->"blank";Cell.Formula->error("FORMULA_IN_OWNED_CELL")
        },literal(cell))
        val encodedDigest=digest(grids.sortedBy(Grid::name).flatMap { grid->
            listOf(grid.name,grid.header.size.toString())+grid.header.flatMap(::typed)+listOf(grid.rows.size.toString())+
                grid.rows.flatMap { row->listOf(row.size.toString())+row.flatMap(::typed) }
        })
        return TripSyncIntegration.Workbook(core,e) to encodedDigest
    }

    /** Pure caller-owned read of already authorized selected file only, bounded and version-bracketed.
     * No write, list, search, token storage, network retry or source identifier guessing. */
    fun read(port:SelectedFilePort,prior:Binding?=null):Snapshot=port.use {
        val pick=it.picked
        require(shaPattern.matches(pick.accountKey)&&pick.accountKey==it.accountKey&&
            it.grantedScopes==setOf(SCOPE)&&filePattern.matches(pick.fileId)&&stable(pick.selectionNonce))
        require(pick.evidence==SelectionEvidence.PICKER || prior!=null)
        if(prior!=null)require(prior.accountKey==pick.accountKey&&prior.fileId==pick.fileId&&
            prior.mime==pick.mime&&prior.selectionNonce==pick.selectionNonce)
        val before=it.metadata();requireMetadata(before,pick)
        val (book,sha)=when(pick.mime){
            Mime.SHEET->sheets(it.readOwnedGrid())
            Mime.XLSX,Mime.CSV->{
                val bytes=boundedBlob(it.openBlob());require(before.size==bytes.size.toLong())
                (if(pick.mime==Mime.XLSX)TripWorkbookXlsx.decodeUnbound(bytes)else TripSyncCsv.decode(bytes)) to hash(bytes)
            }
        }
        val after=it.metadata();requireMetadata(after,pick);require(before==after)
        val tripUid=book.core.trip.tripUid
        require(prior==null||prior.tripUid==tripUid)
        if(prior!=null){
            require(before.version.toLong()>=prior.version.toLong())
            if(before.version==prior.version)require(before.headRevision==prior.headRevision&&sha==prior.contentSha256)
        }
        Snapshot(Binding(pick.accountKey,pick.fileId,pick.mime,pick.selectionNonce,tripUid,before.version,
            before.headRevision,sha),book)
    }
}
