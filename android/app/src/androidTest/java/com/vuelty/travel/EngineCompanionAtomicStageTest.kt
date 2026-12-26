package com.vuelty.travel

import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android app-private filesystem, synthetic bytes only; no official offer, network or install. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class EngineCompanionAtomicStageTest {
    private val bytes = byteArrayOf(1,2,3,4,5)
    private fun record(): EngineCompanionDistribution.Record {
        val sha=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        return EngineCompanionDistribution.Record(EngineCompanionTrust.ReleasePin(2,"synthetic",sha),bytes.size.toLong(),"a".repeat(40))
    }
    private fun fixture(block:(File,EngineCompanionDistribution.Record)->Unit) {
        val cache=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.canonicalFile
        val root=Files.createTempDirectory(cache.toPath(),"engine-stage-synthetic-").toFile()
        try {
            val r=record()
            val target=EngineCompanionDistribution.expectedStagedPath(root,r)
            assertTrue(target.parentFile!!.parentFile!!.mkdir())
            block(target,r)
        } finally { assertTrue(root.deleteRecursively()) }
    }
    @Test fun actualAndroidAtomicMovePreservesReadOnlyQualifiedInode()=fixture { target,r ->
        var device=0L; var inode=0L
        EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes),target,r,{}, {}, { candidate ->
            assertFalse(target.exists()); assertArrayEquals(bytes,candidate.readBytes())
            val st=Os.stat(candidate.absolutePath); device=st.st_dev; inode=st.st_ino
            assertEquals(0,st.st_mode and (OsConstants.S_IWUSR or OsConstants.S_IWGRP or OsConstants.S_IWOTH))
            true
        })
        val staged=Os.stat(target.absolutePath)
        assertEquals(device,staged.st_dev); assertEquals(inode,staged.st_ino)
        assertEquals(0,staged.st_mode and (OsConstants.S_IWUSR or OsConstants.S_IWGRP or OsConstants.S_IWOTH))
        assertArrayEquals(bytes,target.readBytes())
        assertFalse(target.parentFile!!.parentFile!!.listFiles()!!.any { it.name.startsWith("engine-stage-") })
    }
    @Test fun actualAndroidForeignTargetAndCancellationFailClosed() {
        fixture { target,r ->
            val foreign=byteArrayOf(7,8,9)
            try {
                EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes),target,r,{}, {}, { target.writeBytes(foreign); true })
                fail("foreign final replaced")
            } catch (_:IOException) { }
            assertArrayEquals(foreign,target.readBytes())
        }
        fixture { target,r ->
            var qualified=false
            try {
                EngineCompanionDownload.stageVerified(ByteArrayInputStream(bytes),target,r,{ if(qualified) throw IOException("cancel") },{}, { qualified=true; true })
                fail("cancelled stage published")
            } catch (_:IOException) { }
            assertFalse(target.exists()); assertFalse(target.parentFile!!.exists())
            assertFalse(target.parentFile!!.parentFile!!.listFiles()!!.any { it.name.startsWith("engine-stage-") })
        }
    }
}
