package com.vuelty.travel.engine;

/** Source review only. Activation requires separate signed distribution and native/device acceptance. */
final class EngineInferenceServicePolicy {
    static final String ACTION = "com.vuelty.travel.engine.BIND_INFERENCE_V3";
    enum Route { VALIDATION, INFERENCE, UNAVAILABLE }
    private EngineInferenceServicePolicy() {}

    // Deliberately no setting, intent extra, system property, or network path can enable this draft.
    static boolean enabled() { return false; }
    static Route route(String action) { return route(action, enabled()); }
    static Route route(String action, boolean available) {
        return ACTION.equals(action) ? (available ? Route.INFERENCE : Route.UNAVAILABLE) : Route.VALIDATION;
    }
    static void requireEnabled() {
        if (!enabled()) throw new SecurityException("Inference unavailable");
    }
}
