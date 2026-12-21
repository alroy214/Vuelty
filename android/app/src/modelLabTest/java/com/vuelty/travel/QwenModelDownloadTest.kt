package com.vuelty.travel

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QwenModelDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun verifiedCdnRouteOnly() {
        val valid = "https://us.aws.cdn.hf.co/xet-bridge-us/model?opaque=1"
        assertEquals(valid, QwenModelDownload.permittedRedirect(valid).toString())
        for (uri in listOf(null, "http://us.aws.cdn.hf.co/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co.other.test/xet-bridge-us/model",
            "https://name@us.aws.cdn.hf.co/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co:444/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co/xet-bridge-us/model#fragment",
        )) assertThrows(IOException::class.java) { QwenModelDownload.permittedRedirect(uri) }
    }

    @Test fun modelSlotsAreSeparateAndUnverifiedBytesAreNotSaved() {
        val privateDir = folder.root
        val gemma = ModelStore(privateDir)
        val qwen = QwenModelDownload.storeIn(privateDir)
        gemma.installed.writeText("sentinel")
        assertThrows(IllegalArgumentException::class.java) { qwen.install(byteArrayOf(1, 2, 3).inputStream()) }
        assertEquals("sentinel", gemma.installed.readText())
        assertEquals(false, qwen.available())
        assertEquals(listOf(gemma.installed.name), privateDir.list()?.toList())
    }
}
