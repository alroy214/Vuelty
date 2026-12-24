package com.vuelty.travel.engine;

import org.junit.Test;
import static org.junit.Assert.*;

public final class EngineInferenceServicePolicyTest {
    @Test public void productionCannotExposeInference() {
        assertFalse(EngineInferenceServicePolicy.enabled());
        assertEquals(EngineInferenceServicePolicy.Route.UNAVAILABLE, EngineInferenceServicePolicy.route(EngineInferenceServicePolicy.ACTION));
    }
    @Test public void disabledTransactionFailsClosed() {
        assertThrows(SecurityException.class, EngineInferenceServicePolicy::requireEnabled);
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
