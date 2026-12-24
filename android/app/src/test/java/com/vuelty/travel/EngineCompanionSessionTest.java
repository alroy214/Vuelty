package com.vuelty.travel;

import org.junit.Test;
import static org.junit.Assert.*;

public class EngineCompanionSessionTest {
    private static final EngineCompanionTrust.Availability OK = EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE;
    private static final EngineCompanionTrust.Availability BAD = EngineCompanionTrust.Availability.UNTRUSTED_ENGINE;
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static boolean connect(EngineCompanionSession s, Object t) {
        return s.connected(t, EngineCompanionTrust.ENGINE_PACKAGE, EngineCompanionTrust.ENGINE_SERVICE, OK);
    }
    private static Object ready(EngineCompanionSession s) {
        Object t = s.begin(true, OK);
        assertNotNull(t); assertTrue(connect(s,t)); assertTrue(s.handshake(t,2,true,OK));
        return t;
    }
    @Test public void explicitConsentAndPinnedInstallationAreRequired() {
        EngineCompanionSession s = new EngineCompanionSession();
        assertNull(s.begin(false,OK)); assertNull(s.begin(true,BAD));
        assertNull(s.begin(true,EngineCompanionTrust.Availability.NOT_RELEASED));
        assertNotNull(s.begin(true,OK)); assertNull(s.begin(true,OK));
    }
    @Test public void exactComponentAndFreshPackageRequired() {
        EngineCompanionSession s = new EngineCompanionSession(); Object t = s.begin(true,OK);
        assertFalse(s.connected(t,"other.package",EngineCompanionTrust.ENGINE_SERVICE,OK));
        assertEquals(EngineCompanionSession.State.FAILED,s.state());
        assertNull(s.begin(true,OK));
        EngineCompanionSession another = new EngineCompanionSession(); Object a = another.begin(true,OK);
        assertFalse(another.connected(a,EngineCompanionTrust.ENGINE_PACKAGE,EngineCompanionTrust.ENGINE_SERVICE,BAD));
    }
    @Test public void protocolDowngradeAndImpersonationAreRejected() {
        EngineCompanionSession old = new EngineCompanionSession(); Object t = old.begin(true,OK);
        assertTrue(connect(old,t)); assertFalse(old.handshake(t,1,true,OK));
        EngineCompanionSession fake = new EngineCompanionSession(); Object f = fake.begin(true,OK);
        assertTrue(connect(fake,f)); assertFalse(fake.handshake(f,2,false,OK));
    }
    @Test public void validationRequiresFreshTrustAndExplicitAction() {
        EngineCompanionSession s = new EngineCompanionSession(); Object t = ready(s);
        assertFalse(s.beginValidation(t,false,ID,OK)); assertFalse(s.beginValidation(t,true,ID,BAD));
        assertEquals(EngineCompanionSession.State.FAILED,s.state());
    }
    @Test public void cancellationAndLateCallbackNeverBecomeSuccess() {
        EngineCompanionSession s = new EngineCompanionSession(); Object t = ready(s);
        assertTrue(s.beginValidation(t,true,ID,OK)); assertFalse(s.beginValidation(t,true,ID,OK));
        assertEquals(ID,s.cancel(t)); assertNull(s.cancel(t));
        assertFalse(s.validationResult(t,ID,true,true)); assertEquals(EngineCompanionSession.State.FAILED,s.state());
    }
    @Test public void staleAndUnauthenticCallbackCannotAffectSession() {
        EngineCompanionSession s = new EngineCompanionSession(); Object t = ready(s);
        assertTrue(s.beginValidation(t,true,ID,OK));
        assertFalse(s.validationResult(new Object(),ID,true,true));
        assertFalse(s.validationResult(t,"stale",true,true)); assertFalse(s.validationResult(t,ID,false,true));
        assertTrue(s.validationResult(t,ID,true,true));
        assertEquals(EngineCompanionSession.State.VERIFIED_BYTES_ONLY,s.state());
        assertFalse(s.validationResult(t,ID,true,true));
    }
    @Test public void disconnectOrCloseInvalidatesOutstandingToken() {
        EngineCompanionSession s = new EngineCompanionSession(); Object t = ready(s);
        assertTrue(s.beginValidation(t,true,ID,OK)); s.invalidate(t);
        assertFalse(s.validationResult(t,ID,true,true));
        s.close(); assertEquals(EngineCompanionSession.State.CLOSED,s.state()); assertNull(s.begin(true,OK));
    }
}
