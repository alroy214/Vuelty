package com.vuelty.travel.engine;

// Only a fixed status and bounded request identifier; no path, model content or prompts.
oneway interface IEngineModelValidationCallback {
    void onResult(String requestId, int result);
}
