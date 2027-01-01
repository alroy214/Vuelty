package com.vuelty.travel

/** Typed XLSX adapter. Exact selected-file binding/version are caller-observed metadata, not OAuth evidence. */
internal object TripWorkbookXlsx {
    data class Identity(val binding: TripSyncIntegration.Binding, val remoteVersion: String, val contentSha256: String)
    data class Read(val identity: Identity,val workbook: TripSyncIntegration.Workbook, val formulaDependent: Boolean)
    data class Export(val previous: Identity,val content: ByteArray,val replacementSha256: String,
        /** Unrelated cached values retained: user must recalculate in their spreadsheet app. */
        val formulaCachesMayBeStale: Boolean)

    private val key = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
    private fun validateBinding(binding: TripSyncIntegration.Binding, version: String) {
        require(binding.format==TripSyncIntegration.Format.XLSX)
        require(key.matches(binding.tripUid) && key.matches(binding.selectionNonce) &&
            Regex("[A-Za-z0-9_-]{1,200}").matches(binding.selectedFileId))
        require(version.isNotBlank() && version.length<=512 && version.none(Char::isISOControl))
    }

    fun read(binding: TripSyncIntegration.Binding, observedRemoteVersion: String, content: ByteArray): Read {
        validateBinding(binding,observedRemoteVersion)
        val parsed=XlsxLiteralWorkbook.read(content)
        val workbook=decodeTables(parsed)
        require(workbook.core.trip.tripUid==binding.tripUid)
        return Read(Identity(binding,observedRemoteVersion,parsed.sourceSha256),workbook,parsed.dependentFormulaOrName)
    }

    /** Discover identity through the exact same bounded typed parser, not a guessed cell. */
    fun decodeUnbound(content: ByteArray): TripSyncIntegration.Workbook =
        decodeTables(XlsxLiteralWorkbook.read(content))

    private fun decodeTables(parsed: XlsxLiteralWorkbook.Parsed): TripSyncIntegration.Workbook {
        val trip=parsed.tables.getValue("Trip")
        val events=parsed.tables.getValue("Vuelty Sync")
        val core=DriveTripSyncSchema.decode(trip.header,trip.rows.single(),events.header,events.rows)
        fun rows(name: String,kind: TripSyncExtras.Kind): List<TripSyncExtras.Row> {
            val table=parsed.tables.getValue(name)
            return TripSyncExtras.decode(kind,table.header,table.rows)
        }
        val extras=TripSyncExtras.validate(TripSyncExtras.Snapshot(core.trip.tripUid,core.trip.startDate,core.trip.endDate,
            rows("Stays",TripSyncExtras.Kind.STAY),rows("Budget",TripSyncExtras.Kind.BUDGET),rows("Checklist",TripSyncExtras.Kind.CHECK)))
        return TripSyncIntegration.Workbook(core,extras)
    }

    private fun tables(workbook: TripSyncIntegration.Workbook): Map<String,XlsxLiteralWorkbook.Table> {
        DriveTripSyncSchema.validate(workbook.core)
        val trip=workbook.core.trip
        val extras=TripSyncExtras.validate(workbook.extras)
        require(extras.tripUid==trip.tripUid&&extras.first==trip.startDate&&extras.last==trip.endDate)
        val stayHeader=TripSyncExtras.tableHeaders(TripSyncExtras.Kind.STAY,extras.stays)
        return linkedMapOf(
            "Trip" to XlsxLiteralWorkbook.Table(DriveTripSyncSchema.tripHeaders,listOf(DriveTripSyncSchema.encodeTrip(trip))),
            "Vuelty Sync" to XlsxLiteralWorkbook.Table(DriveTripSyncSchema.eventHeaders,workbook.core.events.map(DriveTripSyncSchema::encodeEvent)),
            "Stays" to XlsxLiteralWorkbook.Table(stayHeader,extras.stays.map{TripSyncExtras.encodeTableRow(it,stayHeader)}),
            "Budget" to XlsxLiteralWorkbook.Table(TripSyncExtras.Kind.BUDGET.headers,extras.budget.map(TripSyncExtras::encode)),
            "Checklist" to XlsxLiteralWorkbook.Table(TripSyncExtras.Kind.CHECK.headers,extras.checklist.map(TripSyncExtras::encode)))
    }

    /** New export bytes from validated typed workbook, never an overwrite or IO action. */
    fun createFresh(workbook: TripSyncIntegration.Workbook): ByteArray =
        XlsxLiteralWorkbook.createFresh(tables(workbook))

    /** Return replacement bytes only. No file IO, remote write, booking, or formula evaluation. */
    fun export(expected: Identity, observedBinding: TripSyncIntegration.Binding, observedRemoteVersion: String,
        currentContent: ByteArray, replacement: TripSyncIntegration.Workbook): Export {
        validateBinding(observedBinding,observedRemoteVersion)
        require(expected.binding==observedBinding&&expected.remoteVersion==observedRemoteVersion)
        require(expected.contentSha256==XlsxLiteralWorkbook.sha256(currentContent))
        val original=read(observedBinding,observedRemoteVersion,currentContent)
        require(original.identity==expected&&replacement.core.trip.tripUid==observedBinding.tripUid)
        val encoded=tables(replacement)
        val bytes=XlsxLiteralWorkbook.rewrite(currentContent,expected.contentSha256,encoded)
        val checked=read(observedBinding,observedRemoteVersion,bytes)
        // Compare canonical typed re-encoding rather than unnormalized input decimal syntax.
        val verified=tables(checked.workbook)
        require(verified.keys==encoded.keys&&verified.all { (name,table) ->
            table.header==encoded.getValue(name).header&&table.rows==encoded.getValue(name).rows
        })
        return Export(expected,bytes,checked.identity.contentSha256, original.formulaDependent && expected.contentSha256!=checked.identity.contentSha256)
    }
}
