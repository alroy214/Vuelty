package com.vuelty.travel

/** Identity-only SDK claim boundary. No account-data authorization or adoption. */
internal object VueltyAccountIdentityProof {
    const val project = "vuelty-81a52"
    const val androidApp = "1:303301780465:android:2e2a94f40bf11461349a50"
    const val sender = "303301780465"
    const val packageName = "com.vuelty.travel.preview"
    const val signerSha256 = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
    const val signerSha1 = "29595d11bfc67fcfa9790f4dc6c1fa47fa0fa88a"

    fun installed(pkg: String, sha1: String, sha256: String): Boolean =
        pkg == packageName && sha1 == signerSha1 && sha256 == signerSha256

    fun matches(uid: String, claims: Map<String, Any>): Boolean =
        Regex("[A-Za-z0-9_-]{1,128}").matches(uid) &&
            claims["aud"] == project &&
            claims["iss"] == "https://securetoken.google.com/$project" &&
            claims["sub"] == uid &&
            (claims["firebase"] as? Map<*, *>)?.get("sign_in_provider") == "google.com"
}
