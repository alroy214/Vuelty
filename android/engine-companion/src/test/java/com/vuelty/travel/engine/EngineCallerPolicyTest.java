package com.vuelty.travel.engine;

import org.junit.Test;
import java.util.Collections;
import java.util.HashSet;
import java.util.Arrays;
import static org.junit.Assert.*;

public class EngineCallerPolicyTest {
    private final byte[] signer = new byte[32];
    @Test public void acceptsOnlyExactPreviewCallerWithSameCurrentSigner() {
        assertTrue(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), signer, signer.clone()));
    }
    @Test public void rejectsWrongPackageEvenWithSameSigner() {
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton("com.vuelty.travel"), signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton("other.package"), signer, signer));
    }
    @Test public void rejectsUnknownOrSharedUid() {
        assertFalse(EngineCallerPolicy.allowsCaller(null, signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.emptySet(), signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(new HashSet<>(Arrays.asList(EngineCallerPolicy.BASE_PACKAGE, "other.package")), signer, signer));
    }
    @Test public void rejectsMalformedOrMismatchedSigner() {
        byte[] other = signer.clone(); other[31] = 1;
        for (byte[] rejected : new byte[][] {null, new byte[0], new byte[31], new byte[33], other}) {
            assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), rejected, signer));
            assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), signer, rejected));
        }
    }
}
