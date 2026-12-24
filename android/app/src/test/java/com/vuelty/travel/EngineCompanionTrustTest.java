package com.vuelty.travel;

import org.junit.Test;
import java.util.Collections;
import java.util.HashSet;
import java.util.Arrays;
import java.util.Set;
import static org.junit.Assert.*;

public class EngineCompanionTrustTest {
    private static final String BASE = EngineCompanionTrust.BASE_PACKAGE;
    private static final String ENGINE = EngineCompanionTrust.ENGINE_PACKAGE;
    private static final Set<String> SIGNERS = Collections.singleton(EngineCompanionTrust.OFFICIAL_SIGNER);
    private static final Set<String> WRONG_SIGNER = Collections.singleton("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
    private static final String SYNTHETIC_SHA = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final EngineCompanionTrust.ReleasePin FIXTURE = new EngineCompanionTrust.ReleasePin(41, "fixture-only", SYNTHETIC_SHA);
    private static final EngineCompanionTrust.ServiceEvidence SERVICE = new EngineCompanionTrust.ServiceEvidence(ENGINE,
        EngineCompanionTrust.ENGINE_SERVICE, EngineCompanionTrust.ENGINE_PERMISSION, true, true);

    private static EngineCompanionTrust.ApkEvidence apk(String pkg, long code, String name, String digest, Set<String> signers, boolean debuggable, boolean single) {
        return new EngineCompanionTrust.ApkEvidence(pkg, code, name, digest, signers, debuggable, single);
    }
    private static EngineCompanionTrust.ApkEvidence valid() { return apk(ENGINE, 41, "fixture-only", SYNTHETIC_SHA, SIGNERS, false, true); }

    @Test public void realCurrentReleaseDoesNotExist() {
        assertNull(EngineCompanionTrust.officialRelease());
        assertEquals(EngineCompanionTrust.Availability.NOT_RELEASED, EngineCompanionTrust.availability(BASE, SIGNERS, EngineCompanionTrust.officialRelease(), valid(), SERVICE));
        assertFalse(EngineCompanionTrust.mayOfferInstaller(true, BASE, SIGNERS, EngineCompanionTrust.officialRelease(), valid()));
    }
    @Test public void explicitUserActionAndOfficialBaseAreMandatory() {
        assertTrue(EngineCompanionTrust.mayOfferInstaller(true, BASE, SIGNERS, FIXTURE, valid()));
        assertFalse(EngineCompanionTrust.mayOfferInstaller(false, BASE, SIGNERS, FIXTURE, valid()));
        assertFalse(EngineCompanionTrust.mayOfferInstaller(true, "com.vuelty.travel", SIGNERS, FIXTURE, valid()));
        assertFalse(EngineCompanionTrust.mayOfferInstaller(true, BASE, WRONG_SIGNER, FIXTURE, valid()));
        assertFalse(EngineCompanionTrust.mayOfferInstaller(true, BASE, new HashSet<>(Arrays.asList(EngineCompanionTrust.OFFICIAL_SIGNER, WRONG_SIGNER.iterator().next())), FIXTURE, valid()));
    }
    @Test public void rejectsWrongArchiveIdentityDigestVersionAndDebugOrSplits() {
        EngineCompanionTrust.ApkEvidence[] malformed = {
            null, apk(BASE, 41, "fixture-only", SYNTHETIC_SHA, SIGNERS, false, true),
            apk(ENGINE, 42, "fixture-only", SYNTHETIC_SHA, SIGNERS, false, true),
            apk(ENGINE, 41, "different", SYNTHETIC_SHA, SIGNERS, false, true),
            apk(ENGINE, 41, "fixture-only", "bad", SIGNERS, false, true),
            apk(ENGINE, 41, "fixture-only", WRONG_SIGNER.iterator().next(), SIGNERS, false, true),
            apk(ENGINE, 41, "fixture-only", SYNTHETIC_SHA, WRONG_SIGNER, false, true),
            apk(ENGINE, 41, "fixture-only", SYNTHETIC_SHA, new HashSet<>(Arrays.asList(EngineCompanionTrust.OFFICIAL_SIGNER, WRONG_SIGNER.iterator().next())), false, true),
            apk(ENGINE, 41, "fixture-only", SYNTHETIC_SHA, SIGNERS, true, true),
            apk(ENGINE, 41, "fixture-only", SYNTHETIC_SHA, SIGNERS, false, false)
        };
        for (EngineCompanionTrust.ApkEvidence item : malformed) assertFalse(EngineCompanionTrust.mayOfferInstaller(true, BASE, SIGNERS, FIXTURE, item));
    }
    @Test public void exactInstalledIdentityAndServiceOnlyPermitHandshake() {
        assertEquals(EngineCompanionTrust.Availability.NOT_INSTALLED, EngineCompanionTrust.availability(BASE, SIGNERS, FIXTURE, null, SERVICE));
        assertEquals(EngineCompanionTrust.Availability.UNTRUSTED_BASE, EngineCompanionTrust.availability(BASE, WRONG_SIGNER, FIXTURE, valid(), SERVICE));
        assertEquals(EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE, EngineCompanionTrust.availability(BASE, SIGNERS, FIXTURE, valid(), SERVICE));
        EngineCompanionTrust.ServiceEvidence[] invalid = { null,
            new EngineCompanionTrust.ServiceEvidence(BASE, EngineCompanionTrust.ENGINE_SERVICE, EngineCompanionTrust.ENGINE_PERMISSION, true, true),
            new EngineCompanionTrust.ServiceEvidence(ENGINE, "unexpected.Service", EngineCompanionTrust.ENGINE_PERMISSION, true, true),
            new EngineCompanionTrust.ServiceEvidence(ENGINE, EngineCompanionTrust.ENGINE_SERVICE, "unexpected.permission", true, true),
            new EngineCompanionTrust.ServiceEvidence(ENGINE, EngineCompanionTrust.ENGINE_SERVICE, EngineCompanionTrust.ENGINE_PERMISSION, false, true),
            new EngineCompanionTrust.ServiceEvidence(ENGINE, EngineCompanionTrust.ENGINE_SERVICE, EngineCompanionTrust.ENGINE_PERMISSION, true, false)
        };
        for (EngineCompanionTrust.ServiceEvidence service : invalid) assertEquals(EngineCompanionTrust.Availability.UNTRUSTED_ENGINE, EngineCompanionTrust.availability(BASE, SIGNERS, FIXTURE, valid(), service));
        assertEquals(EngineCompanionTrust.Availability.UNTRUSTED_ENGINE, EngineCompanionTrust.availability(BASE, SIGNERS, FIXTURE, apk(ENGINE, 42, "fixture-only", SYNTHETIC_SHA, SIGNERS, false, true), SERVICE));
    }
    @Test public void malformedReleasePinsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EngineCompanionTrust.ReleasePin(0, "fixture", SYNTHETIC_SHA));
        assertThrows(IllegalArgumentException.class, () -> new EngineCompanionTrust.ReleasePin(1, "", SYNTHETIC_SHA));
        assertThrows(IllegalArgumentException.class, () -> new EngineCompanionTrust.ReleasePin(1, "fixture", "bad"));
    }
}
