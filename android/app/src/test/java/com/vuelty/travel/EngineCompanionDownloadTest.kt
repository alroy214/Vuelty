package com.vuelty.travel

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineCompanionDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = byteArrayOf(1,2,3,4,5)
    private fun record(data: ByteArray = bytes): EngineCompanionDistribution.Record {
        val sha=MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }
        return EngineCompanionDistribution.Record(EngineCompanionTrust.ReleasePin(2,"synthetic",sha),data.size.toLong(),"a".repeat(40))
    }
    private fun target(r: EngineCompanionDistribution.Record) = File(File(temporary.newFolder(),r.assetName+".slot"),r.assetName)
    private fun stage(target: File,r: EngineCompanionDistribution.Record,data: ByteArray=bytes,
                      active: ()->Unit={},qualify: (File)->Boolean={true}) =
        EngineCompanionDownload.stageVerified(ByteArrayInputStream(data),target,r,active,{},qualify)
    private fun clean(target: File) = assertFalse(target.parentFile!!.parentFile!!.listFiles()!!.any { it.name.startsWith("engine-stage-") })

    @Test fun exactNoClobberPublicationUsesTheQualifiedInode() {
        val r=record(); val final=target(r); var key:Any?=null
        stage(final,r) { candidate ->
            assertFalse(final.exists()); assertArrayEquals(bytes,candidate.readBytes())
            assertTrue(EngineCompanionDistribution.isFreshTemporary(final,candidate))
            key=Files.readAttributes(candidate.toPath(),BasicFileAttributes::class.java).fileKey()
            assertNotNull(key); true
        }
        assertArrayEquals(bytes,final.readBytes()); clean(final)
        assertEquals(key,Files.readAttributes(final.toPath(),BasicFileAttributes::class.java).fileKey())
    }
    @Test fun digestLengthAndArchiveFailuresNeverPublishAndCleanOwnTemp() {
        val r=record()
        for (data in listOf(byteArrayOf(9,2,3,4,5),bytes.copyOf(4),bytes+6.toByte())) {
            val final=target(r)
            assertThrows(IOException::class.java) { stage(final,r,data) }
            assertFalse(final.exists()); clean(final)
        }
        val final=target(r)
        assertThrows(IOException::class.java) { stage(final,r,qualify={false}) }
        assertFalse(final.exists()); assertFalse(final.parentFile!!.exists()); clean(final)
    }
    @Test fun cancellationDeletesOnlyTheFreshTemporary() {
        val r=record(); val final=target(r); val unrelated=File(final.parentFile!!.parentFile,"unrelated").apply { writeText("keep") }
        var calls=0
        assertThrows(IOException::class.java) { stage(final,r,active={ if (++calls>=3) throw IOException("cancel") }) }
        assertFalse(final.exists()); clean(final); assertEquals("keep",unrelated.readText())
    }
    @Test fun existingAndConcurrentFinalAreNeverChanged() {
        val r=record(); val final=target(r); val old=byteArrayOf(7,8,9)
        assertTrue(final.parentFile!!.mkdir()); final.writeBytes(old); val key=Files.readAttributes(final.toPath(),BasicFileAttributes::class.java).fileKey()
        assertThrows(IOException::class.java) { stage(final,r) }
        assertArrayEquals(old,final.readBytes()); assertEquals(key,Files.readAttributes(final.toPath(),BasicFileAttributes::class.java).fileKey()); clean(final)
        val raced=target(r)
        assertThrows(IOException::class.java) { stage(raced,r,qualify={ raced.writeBytes(old); true }) }
        assertArrayEquals(old,raced.readBytes()); clean(raced)
    }
    @Test fun occupiedEmptySlotAndForeignSlotRaceAreNeverTaken() {
        val r=record(); val final=target(r); assertTrue(final.parentFile!!.mkdir())
        val slotKey=Files.readAttributes(final.parentFile!!.toPath(),BasicFileAttributes::class.java).fileKey()
        assertThrows(IOException::class.java) { stage(final,r) }
        assertEquals(slotKey,Files.readAttributes(final.parentFile!!.toPath(),BasicFileAttributes::class.java).fileKey())
        val raced=target(r)
        assertThrows(IOException::class.java) {
            EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes),raced,r,{}, {}, { true }, {
                if (it==EngineCompanionDownload.Phase.SLOT_ACQUIRE) assertTrue(raced.parentFile!!.mkdir())
            })
        }
        assertTrue(raced.parentFile!!.isDirectory); assertFalse(raced.exists()); clean(raced)
    }
    @Test fun unexpectedSiblingInOwnedSlotPreventsPublicationAndIsPreserved() {
        val r=record(); val final=target(r); val sibling=File(final.parentFile,"foreign")
        assertThrows(IOException::class.java) { stage(final,r,qualify={ sibling.writeText("keep"); true }) }
        assertFalse(final.exists()); assertEquals("keep",sibling.readText()); clean(final)
    }
    @Test fun abortAfterSlotAcquisitionRemovesOnlyOwnEmptySlot() {
        val r=record(); val final=target(r); var acquired=false
        val unrelated=File(final.parentFile!!.parentFile,"other").apply { writeText("keep") }
        assertThrows(IOException::class.java) {
            EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes),final,r,{
                if (acquired) throw IOException("cancel")
            },{}, { acquired=true; true })
        }
        assertFalse(final.parentFile!!.exists()); clean(final); assertEquals("keep",unrelated.readText())
    }
    @Test fun foreignStageAndSymlinkAreRejected() {
        val r=record(); val final=target(r); val wrong=File(final.parentFile,"other.apk")
        assertThrows(IOException::class.java) { stage(wrong,r) }; assertFalse(wrong.exists())
        val external=File(temporary.newFolder(),"other").apply { writeText("keep") }
        assertTrue(final.parentFile!!.mkdir()); Files.createSymbolicLink(final.toPath(),external.toPath())
        assertThrows(IOException::class.java) { stage(final,r) }; assertEquals("keep",external.readText()); clean(final)
    }
    @Test fun failureClassificationUsesOnlyFiniteExceptionCategories() {
        with(EngineCompanionDownload) {
            assertEquals(EngineCompanionDownload.FailureKind.DNS, failureKind(java.net.UnknownHostException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.CONNECTION, failureKind(java.net.ConnectException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.SOCKET_TIMEOUT, failureKind(java.net.SocketTimeoutException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.TLS, failureKind(javax.net.ssl.SSLException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.HTTP_PROTOCOL, failureKind(java.net.ProtocolException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.FILESYSTEM, failureKind(java.nio.file.FileSystemException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.SECURITY, failureKind(SecurityException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.IO, failureKind(IOException("not logged")))
            assertEquals(EngineCompanionDownload.FailureKind.OTHER, failureKind(IllegalStateException("not logged")))
        }
    }

    @Test fun fixedStageWitnessIsExactAndFailureNeverPublishes() {
        val r = record()
        fun run(data: ByteArray, expected: EngineCompanionDownload.Phase, qualify: (File)->Boolean) {
            val final = target(r)
            val phases = mutableListOf<EngineCompanionDownload.Phase>()
            assertThrows(IOException::class.java) {
                EngineCompanionDownload.stageVerified(ByteArrayInputStream(data), final, r, {}, {}, qualify, { phases.add(it) })
            }
            assertEquals(expected, phases.last())
            assertFalse(final.exists()); clean(final)
        }
        run(bytes.copyOf(4), EngineCompanionDownload.Phase.BODY_READ) { true }
        run(byteArrayOf(9,2,3,4,5), EngineCompanionDownload.Phase.BODY_LENGTH_DIGEST) { true }
        run(bytes, EngineCompanionDownload.Phase.ARCHIVE_QUALIFICATION) { false }
        val final = target(r)
        val phases = mutableListOf<EngineCompanionDownload.Phase>()
        EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes), final, r, {}, {}, { true }, { phases.add(it) })
        assertEquals(listOf(EngineCompanionDownload.Phase.TEMP_PATH, EngineCompanionDownload.Phase.TEMP_CREATE,
            EngineCompanionDownload.Phase.BODY_READ, EngineCompanionDownload.Phase.BODY_WRITE,
            EngineCompanionDownload.Phase.BODY_LENGTH_DIGEST, EngineCompanionDownload.Phase.FSYNC,
            EngineCompanionDownload.Phase.READ_ONLY, EngineCompanionDownload.Phase.SLOT_ACQUIRE, EngineCompanionDownload.Phase.ARCHIVE_QUALIFICATION,
            EngineCompanionDownload.Phase.PUBLISH_MOVE, EngineCompanionDownload.Phase.CLEANUP), phases)
        assertArrayEquals(bytes, final.readBytes()); clean(final)
    }

    @Test fun exactCdnFamiliesOnlyAndNoTrickyPath() {
        val a="https://release-assets.githubusercontent.com/github-production-release-asset/123/abc?signature=abc"
        val b="https://release-assets.githubusercontent.com/github-production-release-asset-123/abc?signature=abc"
        assertNotNull(EngineCompanionDownload.redirect(a)); assertNotNull(EngineCompanionDownload.redirect(b))
        for (bad in listOf(a.replace("https:","http:"),a.replace("githubusercontent.com","githubusercontent.com.evil.test"),
            a+"#x",a.replace("/abc?","/../abc?"),a.replace("/abc?","/%2e%2e/abc?"),a.replace("/abc?","//abc?"),
            "https://release-assets.githubusercontent.com:443/github-production-release-asset/123/abc")) assertNull(EngineCompanionDownload.redirect(bad))
        assertNull(EngineCompanionDistribution.officialRecord()); assertNull(EngineCompanionTrust.officialRelease())
    }
}
