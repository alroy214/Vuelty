package com.vuelty.travel

/** Two local document formats share the same canonical workbook and explicit user review.
 * Neither codec can open or write a document, or authorize a Google Sheets request. */
internal object TripSafLocalCodecs {
    val all: List<TripLocalDocumentCodec> = listOf(Xlsx, Csv)

    internal object Xlsx : TripLocalDocumentCodec {
        override val fileFormat = TripDocumentFormat.XLSX
        override val bindingFormat = TripSyncIntegration.Format.XLSX

        override fun decodeUnbound(bytes:ByteArray):TripSyncIntegration.Workbook =
            TripWorkbookXlsx.decodeUnbound(bytes)

        override fun decode(binding: TripSyncIntegration.Binding, observedVersion: String,
            bytes: ByteArray): TripSyncIntegration.Workbook =
            TripWorkbookXlsx.read(binding, observedVersion, bytes).workbook

        override fun encodeFromTemplate(binding: TripSyncIntegration.Binding, observedVersion: String,
            source: ByteArray, replacement: TripSyncIntegration.Workbook): ByteArray {
            val original = TripWorkbookXlsx.read(binding, observedVersion, source)
            return TripWorkbookXlsx.export(original.identity, binding, observedVersion, source, replacement).content
        }
    }

    internal object Csv : TripLocalDocumentCodec {
        override val fileFormat = TripDocumentFormat.CSV
        override val bindingFormat = TripSyncIntegration.Format.CSV
        private val stableKey = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}")
        private val fileId = Regex("[A-Za-z0-9_-]{1,200}")

        override fun decodeUnbound(bytes:ByteArray):TripSyncIntegration.Workbook = TripSyncCsv.decode(bytes)

        override fun decode(binding: TripSyncIntegration.Binding, observedVersion: String,
            bytes: ByteArray): TripSyncIntegration.Workbook {
            require(binding.format == bindingFormat && stableKey.matches(binding.tripUid) &&
                stableKey.matches(binding.selectionNonce) && fileId.matches(binding.selectedFileId))
            require(observedVersion.isNotBlank() && observedVersion.length <= 512 &&
                observedVersion.none(Char::isISOControl))
            return TripSyncCsv.decode(bytes).also { require(it.core.trip.tripUid == binding.tripUid) }
        }

        override fun encodeFromTemplate(binding: TripSyncIntegration.Binding, observedVersion: String,
            source: ByteArray, replacement: TripSyncIntegration.Workbook): ByteArray {
            // CSV has exactly one canonical table, unlike XLSX where unrelated worksheets are retained.
            // Fail closed if original data is malformed or belongs to another trip.
            decode(binding, observedVersion, source)
            require(replacement.core.trip.tripUid == binding.tripUid)
            val output = TripSyncCsv.encode(replacement)
            val verified = decode(binding, observedVersion, output)
            require(TripSyncCsv.encode(verified).contentEquals(output))
            return output
        }
    }
}
