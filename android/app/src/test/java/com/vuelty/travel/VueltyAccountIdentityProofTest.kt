package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class VueltyAccountIdentityProofTest {
    private val proof = VueltyAccountIdentityProof
    private val uid = "synthetic_owner"
    private val claims = mapOf(
        "aud" to proof.project, "iss" to "https://securetoken.google.com/${proof.project}",
        "sub" to uid, "firebase" to mapOf("sign_in_provider" to "google.com"),
    )
    @Test fun exactProjectAndGoogleOwnerOnly() {
        assertTrue(proof.matches(uid, claims))
        assertFalse(proof.matches("other", claims))
        assertFalse(proof.matches(uid, claims + ("aud" to "pointify-community-preview")))
        assertFalse(proof.matches(uid, claims + ("iss" to "https://securetoken.google.com/other")))
        assertFalse(proof.matches(uid, claims + ("firebase" to mapOf("sign_in_provider" to "password"))))
    }
    @Test fun exactPackageAndBothCertificateDigests() {
        assertTrue(proof.installed(proof.packageName, proof.signerSha1, proof.signerSha256))
        assertFalse(proof.installed("com.vuelty.travel", proof.signerSha1, proof.signerSha256))
        assertFalse(proof.installed(proof.packageName, "wrong", proof.signerSha256))
        assertFalse(proof.installed(proof.packageName, proof.signerSha1, "wrong"))
    }
}
