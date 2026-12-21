package com.vuelty.travel

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VueltyPreviewDiscoveryTest {
    private val installed = VueltyApkIdentity("com.vuelty.travel.preview", "0.3.0-preview", 311, setOf("a".repeat(64)))
    private val prefix = "https://github.com/alroy214/Vuelty/releases/download/main-preview-309/"
    private val payload = """
        [{"tag_name":"main-preview-309","draft":false,"prerelease":true,"assets":[
        {"name":"Vuelty-Preview-v0.3.1-build-309.apk","browser_download_url":"${prefix}Vuelty-Preview-v0.3.1-build-309.apk","size":1234},
        {"name":"SHA256SUMS.txt","browser_download_url":"${prefix}SHA256SUMS.txt","size":120}]}]
    """.trimIndent()

    @Test fun readsOnlyAnEligiblePublicMainPreviewWithCanonicalAssets() {
        assertEquals(309L, VueltyPreviewDiscovery.select(installed, payload)?.build)
        assertNull(VueltyPreviewDiscovery.select(installed.copy(versionCode = 312), payload))
        assertNull(VueltyPreviewDiscovery.select(installed.copy(applicationId = "com.vuelty.travel"), payload))
        assertNull(VueltyPreviewDiscovery.select(installed, payload.replace("\"prerelease\":true", "\"prerelease\":\"true\"")))
        assertNull(VueltyPreviewDiscovery.select(installed, payload.replace("1234", "1234.0")))
        assertNull(VueltyPreviewDiscovery.select(installed, payload.replace("/alroy214/", "/another-owner/")))
    }

    @Test fun releaseNotesAreOptionalPlainTextWithBoundedLength() {
        fun withBody(value: String) = payload.replace("\"draft\":false", "\"body\":$value,\"draft\":false")
        assertNull(VueltyPreviewDiscovery.select(installed, payload)?.notes)
        assertNull(VueltyPreviewDiscovery.select(installed, withBody("42"))?.notes)
        assertEquals(
            "Notes <b>plain</b> ok",
            VueltyPreviewDiscovery.select(installed, withBody(JSONObject.quote("Notes <b>plain</b>\u202Eok")))?.notes,
        )
        assertEquals(1200, VueltyPreviewDiscovery.select(installed, withBody(JSONObject.quote("a".repeat(1300))))?.notes?.length)
    }
}
