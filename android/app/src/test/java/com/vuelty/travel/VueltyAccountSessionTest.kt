package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class VueltyAccountSessionTest {
    private class FakeProvider : VueltyIdentityProvider {
        override val available = true
        var callback: ((VueltyAccountSession.Identity?) -> Unit)? = null
        var clearFailure = false
        override fun beginIdentityOnly(callback: (VueltyAccountSession.Identity?) -> Unit) { this.callback = callback }
        override fun cancelPending() = Unit
        override fun clearSession() { if (clearFailure) error("test fixture") }
    }

    @Test fun unavailableIsLocalOnlyAndCannotStartSignIn() {
        val account = VueltyAccountSession()
        assertEquals(VueltyAccountSession.State.Unavailable, account.state())
        assertFalse(account.begin())
        assertNull(account.ownerLease())
    }

    @Test fun switchesInvalidateOldIdentityEvenWhenSameUidAndLateCallbackArrives() {
        val provider = FakeProvider()
        val account = VueltyAccountSession(provider)
        assertTrue(account.begin())
        val old = requireNotNull(provider.callback)
        old(VueltyAccountSession.Identity("test-owner"))
        val lease = requireNotNull(account.ownerLease())
        assertTrue(account.owns(lease))
        assertTrue(account.clear())
        assertFalse(account.owns(lease))
        assertTrue(account.begin())
        old(VueltyAccountSession.Identity("test-other"))
        assertNull(account.ownerLease())
        requireNotNull(provider.callback)(VueltyAccountSession.Identity("test-owner"))
        val next = requireNotNull(account.ownerLease())
        assertNotSame(lease, next)
        assertFalse(account.owns(lease))
        assertTrue(account.owns(next))
    }

    @Test fun cancelAndFailedClearNeverRestorePriorOwner() {
        val provider = FakeProvider()
        val account = VueltyAccountSession(provider)
        assertTrue(account.begin())
        val old = requireNotNull(provider.callback)
        provider.clearFailure = true
        assertFalse(account.clear())
        old(VueltyAccountSession.Identity("test-owner"))
        assertNull(account.ownerLease())
        assertFalse(account.begin())
        assertEquals(VueltyAccountSession.State.Clearing, account.state())
        provider.clearFailure = false
        assertTrue(account.clear())
        assertEquals(VueltyAccountSession.State.Guest, account.state())
    }

    @Test fun wrongAndMissingProjectCannotBeEnabled() {
        val shared = VueltyAccountConfiguration.ReviewedProject(
            "pointify-community-preview", "1:123:android:abc", "1:123:web:abc", "a".repeat(64))
        assertFalse(VueltyAccountConfiguration.matches(null, shared.projectId, shared.androidAppId, false))
        assertFalse(VueltyAccountConfiguration.matches(shared, shared.projectId, shared.androidAppId, false))
        // Synthetic only; never a deployed project identity.
        val fixture = shared.copy(projectId = "fixture-only-account-project")
        assertTrue(VueltyAccountConfiguration.matches(fixture, fixture.projectId, fixture.androidAppId, false))
        assertTrue(VueltyAccountConfiguration.matches(fixture, fixture.projectId, fixture.webAppId, true))
        assertFalse(VueltyAccountConfiguration.matches(fixture, shared.projectId, fixture.webAppId, true))
        assertFalse(VueltyAccountConfiguration.matches(fixture, fixture.projectId, fixture.androidAppId, true))
    }
}
