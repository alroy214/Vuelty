package com.vuelty.travel.engine;

import org.junit.Test;
import static org.junit.Assert.*;

public final class EngineInferenceServicePolicyTest {
    private static boolean expectedAcceptance() {
        String expected = System.getProperty("vuelty.engine.acceptance.expected", "false");
        assertTrue(expected.equals("false") || expected.equals("true"));
        return Boolean.parseBoolean(expected);
    }
    @Test public void compiledConfigurationControlsActualV3Route() {
        boolean expected = expectedAcceptance();
        assertEquals(expected, EngineInferenceServicePolicy.enabled());
        assertEquals(expected ? EngineInferenceServicePolicy.Route.INFERENCE : EngineInferenceServicePolicy.Route.UNAVAILABLE,
                EngineInferenceServicePolicy.route(EngineInferenceServicePolicy.ACTION));
    }
    @Test public void realTransactionPolicyAndLeaseRejectOrAcceptExactly() {
        if (!expectedAcceptance()) {
            assertThrows(SecurityException.class, EngineInferenceServicePolicy::requireEnabled);
            return;
        }
        EngineInferenceServicePolicy.requireEnabled();
        EngineModelValidationGate gate = new EngineModelValidationGate(() -> 1L);
        Object callback = new Object();
        assertNull(gate.beginInference(0, "fixture", callback));
        assertNull(gate.beginInference(12345, "fixture", null));
        EngineModelValidationGate.Lease lease = gate.beginInference(12345, "fixture", callback);
        assertNotNull(lease);
        assertFalse(gate.cancelInference(12346, "fixture"));
        assertFalse(gate.cancelInference(12345, "wrong"));
        assertNull(gate.beginInference(12345, "second", callback));
        assertTrue(gate.cancelInference(12345, "fixture"));
        assertEquals(EngineModelValidationGate.InferenceCompletion.CANCELLED, gate.finishInference(lease, callback));
    }
    @Test public void v3ActionNeverFallsBackToValidation() {
        assertEquals(EngineInferenceServicePolicy.Route.UNAVAILABLE, EngineInferenceServicePolicy.route(EngineInferenceServicePolicy.ACTION, false));
        assertEquals(EngineInferenceServicePolicy.Route.INFERENCE, EngineInferenceServicePolicy.route(EngineInferenceServicePolicy.ACTION, true));
    }
    @Test public void legacyBindingRouteRemainsValidationOnly() {
        assertEquals(EngineInferenceServicePolicy.Route.VALIDATION, EngineInferenceServicePolicy.route(null));
        assertEquals(EngineInferenceServicePolicy.Route.VALIDATION, EngineInferenceServicePolicy.route(""));
        assertEquals(EngineInferenceServicePolicy.Route.VALIDATION, EngineInferenceServicePolicy.route(EngineInferenceServicePolicy.ACTION + "_WRONG", true));
    }
}
