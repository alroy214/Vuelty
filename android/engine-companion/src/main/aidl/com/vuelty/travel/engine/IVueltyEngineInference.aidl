package com.vuelty.travel.engine;

import android.os.ParcelFileDescriptor;
import com.vuelty.travel.engine.IEngineInferenceCallback;

// Protocol v3 draft, separate from v2 validation. No service exports this interface yet.
interface IVueltyEngineInference {
    int getProtocolVersion(); // exactly 3, no downgrade or implicit negotiation
    // 0 accepted, 1 rejected/busy; accepted receives at most one terminal callback.
    int submitInference(String requestId, String modelId, long declaredBytes, String declaredSha256,
        String prompt, in ParcelFileDescriptor model, IEngineInferenceCallback callback);
    boolean cancelInference(String requestId);
}
