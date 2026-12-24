package com.vuelty.travel.engine;

// Inference v3 review contract. Status 0 = answer; 1 = rejected; 2 = cancelled; 3 = failed.
// Answer is nonempty and bounded only for status 0; otherwise empty. No paths or diagnostics.
oneway interface IEngineInferenceCallback {
    void onResult(String requestId, int status, String answer);
}
