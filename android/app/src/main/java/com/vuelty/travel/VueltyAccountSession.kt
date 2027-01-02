package com.vuelty.travel

/** Phase-one identity only; no Drive/Calendar scopes, tokens, trip IO, or account persistence.
 * The production authenticator is deliberately unavailable until a dedicated project is verified. */
internal object VueltyAccountConfiguration {
    private val project = Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")
    private val excluded = setOf("pointify-community-preview", "pointify-community", "pointify")
    data class ReviewedProject(
        val projectId: String, val androidAppId: String, val webAppId: String,
        val reviewEvidenceSha256: String,
    )
    fun matches(reviewed: ReviewedProject?, observedProject: String?, observedApp: String?, web: Boolean): Boolean {
        if (reviewed == null || !project.matches(reviewed.projectId) ||
            reviewed.projectId in excluded || reviewed.projectId.startsWith("pointify-") ||
            !Regex("[0-9a-f]{64}").matches(reviewed.reviewEvidenceSha256) ||
            observedProject != reviewed.projectId) return false
        val id = if (web) reviewed.webAppId else reviewed.androidAppId
        return Regex("1:[0-9]+:android:[0-9a-f]+").matches(reviewed.androidAppId) &&
            Regex("1:[0-9]+:web:[0-9a-f]+").matches(reviewed.webAppId) && observedApp == id &&
            reviewed.androidAppId.split(':').getOrNull(1) == reviewed.webAppId.split(':').getOrNull(1)
    }
}

/** Trusted adapter boundary: a future Firebase Auth adapter must independently verify project and
 * SDK session and issue Identity from its current UID, never from picker/email/local input. */
internal interface VueltyIdentityProvider {
    val available: Boolean
    fun beginIdentityOnly(callback: (VueltyAccountSession.Identity?) -> Unit)
    fun cancelPending()
    fun clearSession()
}
internal object UnavailableVueltyIdentity : VueltyIdentityProvider {
    override val available = false
    override fun beginIdentityOnly(callback: (VueltyAccountSession.Identity?) -> Unit) = callback(null)
    override fun cancelPending() = Unit
    override fun clearSession() = Unit
}

/** Serialized owner-session gate. This class does not authorize cloud reads or upload any trip. */
internal class VueltyAccountSession(private val provider: VueltyIdentityProvider = UnavailableVueltyIdentity) {
    internal data class Identity(val uid: String)
    internal class OwnerLease internal constructor(val uid: String)
    sealed interface State {
        data object Guest : State
        data object SigningIn : State
        data object Unavailable : State
        data object Clearing : State
        data class SignedIn(val uid: String) : State
    }
    private var state: State = if (provider.available) State.Guest else State.Unavailable
    private var pending: Any? = null
    private var lease: OwnerLease? = null

    @Synchronized fun state(): State = state
    @Synchronized fun ownerLease(): OwnerLease? = lease
    @Synchronized fun owns(expected: OwnerLease): Boolean = lease === expected && state is State.SignedIn
    @Synchronized fun begin(): Boolean {
        if (!provider.available || state != State.Guest) return false
        val attempt = Any()
        pending = attempt
        state = State.SigningIn
        try { provider.beginIdentityOnly { complete(attempt, it) } }
        catch (_: Exception) { if (pending === attempt) clear() }
        return true
    }

    @Synchronized private fun complete(attempt: Any, identity: Identity?) {
        if (pending !== attempt || state != State.SigningIn) return
        pending = null
        val uid = identity?.uid
        if (uid == null || !Regex("[A-Za-z0-9_-]{1,128}").matches(uid)) {
            clear()
            return
        }
        lease = OwnerLease(uid)
        state = State.SignedIn(uid)
    }

    /** Invalidate owned leases before calling provider. A failed clear never returns to Guest or
     * grants access to another identity. Late callbacks can no longer restore the old lease. */
    @Synchronized fun clear(): Boolean {
        pending = null
        lease = null
        state = State.Clearing
        try {
            provider.cancelPending()
            provider.clearSession()
        } catch (_: Exception) { return false }
        state = if (provider.available) State.Guest else State.Unavailable
        return true
    }
}
