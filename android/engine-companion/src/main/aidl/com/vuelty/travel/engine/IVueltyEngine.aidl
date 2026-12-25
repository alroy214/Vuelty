package com.vuelty.travel.engine;

import android.os.ParcelFileDescriptor;
import com.vuelty.travel.engine.IEngineModelValidationCallback;

// Protocol 2: descriptor byte validation only; never an inference or storage API.
interface IVueltyEngine {
    int getProtocolVersion();
    // 0 = accepted, 1 = rejected/busy. Accepted requests complete via callback.
    // Callback 0 = verified these bytes only, 1 = rejected, 2 = cancelled/expired.
    int submitModelValidation(String requestId, String modelId, long declaredBytes, String declaredSha256,
        in ParcelFileDescriptor model, IEngineModelValidationCallback callback);
    boolean cancelModelValidation(String requestId);
}
