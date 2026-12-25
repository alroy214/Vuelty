package com.vuelty.travel.engine;

import org.junit.Test;
import java.util.Collections;
import java.util.HashSet;
import java.util.Arrays;
import static org.junit.Assert.*;

public class EngineCallerPolicyTest {
    private final byte[] signer = digest("5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa");
    private static byte[] digest(String hex) {
        byte[] result = new byte[32];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
    @Test public void acceptsOnlyExactPreviewCallerWithOfficialCurrentSigner() {
        assertTrue(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), signer, signer.clone()));
    }
    @Test public void rejectsWrongPackageEvenWithOfficialSigner() {
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton("com.vuelty.travel"), signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton("other.package"), signer, signer));
    }
    @Test public void rejectsUnknownOrSharedUid() {
        assertFalse(EngineCallerPolicy.allowsCaller(null, signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.emptySet(), signer, signer));
        assertFalse(EngineCallerPolicy.allowsCaller(new HashSet<>(Arrays.asList(EngineCallerPolicy.BASE_PACKAGE, "other.package")), signer, signer));
    }
    @Test public void rejectsMalformedMismatchedAndMatchingUnofficialSigner() {
        byte[] other = signer.clone(); other[31] ^= 1;
        for (byte[] rejected : new byte[][] {null, new byte[0], new byte[31], new byte[33], other}) {
            assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), rejected, signer));
            assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), signer, rejected));
        }
        assertFalse(EngineCallerPolicy.allowsCaller(Collections.singleton(EngineCallerPolicy.BASE_PACKAGE), other, other));
    }
}
