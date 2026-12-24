package com.vuelty.travel;

import static org.junit.Assert.*;
import java.security.MessageDigest;
import org.junit.Test;

public class EngineCompanionInstallProviderTest {
    private static final String SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String HEAD = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String TOKEN = "1234567890abcdef1234567890abcdef";
    private static final EngineCompanionTrust.ReleasePin PIN = new EngineCompanionTrust.ReleasePin(2, "synthetic", SHA);
    private static final EngineCompanionDistribution.Record RECORD = new EngineCompanionDistribution.Record(PIN, 1024, HEAD);
    private static final EngineCompanionInstallProvider.Lease LEASE = new EngineCompanionInstallProvider.Lease(RECORD, TOKEN, 100);

    @Test public void noOfficialOfferOrImplicitInstall() {
        assertNull(EngineCompanionDistribution.officialRecord());
        assertNull(EngineCompanionTrust.officialRelease());
        assertNull(EngineCompanionInstallProvider.prepare(null, false));
        assertNull(EngineCompanionInstallProvider.prepare(null, true));
        assertFalse(LEASE.accepts(LEASE.uri, 100, null, null));
    }
    @Test public void exactUriOnlyNoAlternatePathOrParameters() {
        assertEquals("content://com.vuelty.travel.preview.engine.install/v1/"+TOKEN+"/vuelty-engine-preview-2.apk", LEASE.uri);
        assertTrue(LEASE.accepts(LEASE.uri, 100, RECORD, PIN));
        assertFalse(LEASE.accepts(LEASE.uri+"?alternate=1", 100, RECORD, PIN));
        assertFalse(LEASE.accepts(LEASE.uri.replace(TOKEN, "00000000000000000000000000000000"), 100, RECORD, PIN));
        assertFalse(LEASE.accepts(LEASE.uri.replace("engine.install", "preview.updates"), 100, RECORD, PIN));
        assertFalse(LEASE.accepts(LEASE.uri.replace("vuelty-engine-preview-2.apk", "../other.apk"), 100, RECORD, PIN));
        assertThrows(IllegalArgumentException.class, ()->new EngineCompanionInstallProvider.Lease(RECORD,"../",100));
    }
    @Test public void leaseExpiresAndCannotUseClockRollback() {
        assertTrue(LEASE.accepts(LEASE.uri,100+EngineCompanionInstallProvider.LEASE_MS,RECORD,PIN));
        assertFalse(LEASE.accepts(LEASE.uri,101+EngineCompanionInstallProvider.LEASE_MS,RECORD,PIN));
        assertFalse(LEASE.accepts(LEASE.uri,99,RECORD,PIN));
    }
    @Test public void exactRecordAndPinMustRemainBound() {
        assertFalse(LEASE.accepts(LEASE.uri,100,new EngineCompanionDistribution.Record(PIN,1025,HEAD),PIN));
        assertFalse(LEASE.accepts(LEASE.uri,100,new EngineCompanionDistribution.Record(PIN,1024,"cccccccccccccccccccccccccccccccccccccccc"),PIN));
        EngineCompanionTrust.ReleasePin newer = new EngineCompanionTrust.ReleasePin(3,"synthetic",SHA);
        assertFalse(LEASE.accepts(LEASE.uri,100,RECORD,newer));
        assertFalse(LEASE.accepts(LEASE.uri,100,null,PIN));
    }
    @Test public void exactVerifiedDescriptorDigestOnly() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(new byte[]{1,2,3});
        StringBuilder text = new StringBuilder(); for (byte b : digest) text.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        assertTrue(EngineCompanionInstallProvider.digestMatches(digest,text.toString()));
        digest[0] ^= 1;
        assertFalse(EngineCompanionInstallProvider.digestMatches(digest,text.toString()));
        assertFalse(EngineCompanionInstallProvider.digestMatches(new byte[31],text.toString()));
        assertFalse(EngineCompanionInstallProvider.digestMatches(digest,"invalid"));
    }
}
