package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VueltyPreviewIntegrityTest {
    private val signer = "a".repeat(64)
    private val apk = VueltyReleaseAsset("Vuelty-Preview-v0.3.0-build-150.apk", "", 100)
    private val offer = VueltyPreviewOffer(150, "0.3.0", apk, VueltyReleaseAsset("SHA256SUMS.txt", "", 100))
    private val installed = VueltyApkIdentity("com.vuelty.travel.preview", "0.2.0-preview", 152, setOf(signer))
    private val candidate = installed.copy(versionName = "0.3.0-preview", versionCode = 153)

    @Test fun verifiesTheSamePreviewPackageAndSignerOnly() {
        assertTrue(VueltyPreviewIntegrity.matches(offer, installed, candidate))
        assertFalse(VueltyPreviewIntegrity.matches(offer, installed, candidate.copy(applicationId = "com.vuelty.travel")))
        assertFalse(VueltyPreviewIntegrity.matches(offer, installed, candidate.copy(versionCode = 154)))
        assertFalse(VueltyPreviewIntegrity.matches(offer, candidate, candidate))
        assertFalse(VueltyPreviewIntegrity.matches(offer, installed, candidate.copy(signerDigests = setOf("b".repeat(64)))))
    }

    @Test fun reportsFirstIdentityMismatchWithoutLeakingValues() {
        assertNull(VueltyPreviewIntegrity.mismatch(offer, installed, candidate))
        assertEquals(VueltyUpdateStage.PackageMismatch, VueltyPreviewIntegrity.mismatch(offer, installed, candidate.copy(applicationId = "other")))
        assertEquals(VueltyUpdateStage.VersionMismatch, VueltyPreviewIntegrity.mismatch(offer, installed, candidate.copy(versionCode = 154)))
        assertEquals(VueltyUpdateStage.SignerMismatch, VueltyPreviewIntegrity.mismatch(offer, installed, candidate.copy(signerDigests = setOf("b".repeat(64)))))
    }

    @Test fun acceptsOnlyOneChecksumForTheSelectedApk() {
        val line = "$signer  ${apk.name}"
        assertEquals(signer, VueltyPreviewIntegrity.checksum(offer, "$line\n"))
        assertNull(VueltyPreviewIntegrity.checksum(offer, "$line\n$line\n"))
        assertNull(VueltyPreviewIntegrity.checksum(offer, "$signer  ../${apk.name}\n"))
    }
}
