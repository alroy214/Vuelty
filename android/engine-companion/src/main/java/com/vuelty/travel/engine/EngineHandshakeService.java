package com.vuelty.travel.engine;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Validation v2 is unchanged; review-only inference v3 remains hard-disabled. */
public final class EngineHandshakeService extends Service {
    private final EngineModelValidationGate gate = new EngineModelValidationGate(System::nanoTime);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final IVueltyEngine.Stub binder = new IVueltyEngine.Stub() {
        @Override public int getProtocolVersion() {
            enforceTrustedCaller();
            return EngineCallerPolicy.PROTOCOL_VERSION;
        }
        @Override public int submitModelValidation(String requestId, String modelId, long declaredBytes,
                String declaredSha256, ParcelFileDescriptor model, IEngineModelValidationCallback callback) {
            return acceptValidation(requestId, modelId, declaredBytes, declaredSha256, model, callback);
        }
        @Override public boolean cancelModelValidation(String requestId) {
            return gate.cancel(enforceTrustedCaller(), requestId);
        }
    };

    private EngineInferenceBinder inferenceBinder;
    @Override public IBinder onBind(Intent intent) {
        EngineInferenceServicePolicy.Route route = EngineInferenceServicePolicy.route(intent == null ? null : intent.getAction());
        if (route == EngineInferenceServicePolicy.Route.UNAVAILABLE) return null;
        if (route == EngineInferenceServicePolicy.Route.INFERENCE) {
            if (inferenceBinder == null) inferenceBinder = new EngineInferenceBinder(this, gate, worker,
                    this::enforceTrustedCaller, this::trustedInferenceUid);
            return inferenceBinder;
        }
        return binder;
    }

    /** Recheck the original UID and both current pinned signers on the worker, without Binder thread identity. */
    private boolean trustedInferenceUid(int uid) {
        if (uid <= 0 || !EngineCallerPolicy.ENGINE_PACKAGE.equals(getPackageName())) return false;
        PackageManager pm = getPackageManager();
        try {
            String[] names = pm.getPackagesForUid(uid);
            return names != null && pm.getApplicationInfo(EngineCallerPolicy.BASE_PACKAGE, 0).uid == uid
                    && pm.checkPermission(EngineCallerPolicy.BIND_PERMISSION, EngineCallerPolicy.BASE_PACKAGE) == PackageManager.PERMISSION_GRANTED
                    && EngineCallerPolicy.allowsCaller(new HashSet<>(Arrays.asList(names)),
                       signerDigest(pm, EngineCallerPolicy.BASE_PACKAGE), signerDigest(pm, getPackageName()));
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException | RuntimeException ex) {
            return false;
        }
    }

    @Override public void onDestroy() {
        gate.shutdown();
        // Never discard accepted work from the queue: its finally block owns descriptor close.
        worker.shutdown();
        super.onDestroy();
    }

    private int acceptValidation(String id, String modelId, long bytes, String sha256,
            ParcelFileDescriptor incoming, IEngineModelValidationCallback callback) {
        ParcelFileDescriptor duplicate = null;
        EngineModelValidationGate.Lease lease = null;
        IBinder callbackBinder = null;
        IBinder.DeathRecipient death = null;
        boolean linked = false;
        boolean submitted = false;
        try {
            int uid = enforceTrustedCaller();
            if (Build.VERSION.SDK_INT < 30 || incoming == null || callback == null
                    || EngineModelContract.resolve(modelId, bytes, sha256) == null) return 1;
            lease = gate.begin(uid, id);
            if (lease == null) return 1;
            duplicate = ParcelFileDescriptor.dup(incoming.getFileDescriptor());
            callbackBinder = callback.asBinder();
            if (callbackBinder == null) return 1;
            final EngineModelValidationGate.Lease accepted = lease;
            final ParcelFileDescriptor owned = duplicate;
            final IBinder trackedCallback = callbackBinder;
            death = () -> gate.cancel(accepted);
            final IBinder.DeathRecipient recipient = death;
            trackedCallback.linkToDeath(recipient, 0);
            linked = true;
            worker.execute(() -> validateOwned(accepted, owned, id, modelId, bytes, sha256,
                    callback, trackedCallback, recipient));
            submitted = true;
            return 0;
        } catch (IOException | RemoteException | RejectedExecutionException ex) {
            return 1;
        } finally {
            closeQuietly(incoming);
            if (!submitted) {
                if (linked) unlinkQuietly(callbackBinder, death);
                closeQuietly(duplicate);
                if (lease != null) gate.finish(lease, false);
            }
        }
    }

    private void validateOwned(EngineModelValidationGate.Lease lease, ParcelFileDescriptor owned, String id,
            String modelId, long bytes, String sha256, IEngineModelValidationCallback callback,
            IBinder callbackBinder, IBinder.DeathRecipient death) {
        boolean verified = false;
        try {
            // This verifier consumes and closes owned, including cancellation and failure.
            verified = EngineModelFdVerifier.verifyAndClose(owned, modelId, bytes, sha256, () -> gate.shouldStop(lease));
        } catch (RuntimeException ex) {
            // Treat malformed or invalid input as rejection; do not expose underlying details.
        } finally {
            EngineModelValidationGate.Result result = gate.finish(lease, verified);
            unlinkQuietly(callbackBinder, death);
            try {
                callback.onResult(id, result == EngineModelValidationGate.Result.VERIFIED_BYTES_ONLY ? 0
                        : result == EngineModelValidationGate.Result.REJECTED ? 1 : 2);
            } catch (RemoteException | RuntimeException ex) { /* Caller is gone; no retained work. */ }
        }
    }

    private static void closeQuietly(ParcelFileDescriptor descriptor) {
        if (descriptor != null) try { descriptor.close(); } catch (IOException ignored) { /* Closed/invalid. */ }
    }
    private static void unlinkQuietly(IBinder binder, IBinder.DeathRecipient death) {
        if (binder != null && death != null) try { binder.unlinkToDeath(death, 0); } catch (RuntimeException ignored) { /* Already unlinked. */ }
    }

    private int enforceTrustedCaller() {
        if (!EngineCallerPolicy.ENGINE_PACKAGE.equals(getPackageName())
                || checkCallingPermission(EngineCallerPolicy.BIND_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Engine caller not trusted");
        }
        final int callingUid = Binder.getCallingUid();
        PackageManager pm = getPackageManager();
        try {
            String[] names = pm.getPackagesForUid(callingUid);
            if (pm.getApplicationInfo(EngineCallerPolicy.BASE_PACKAGE, 0).uid != callingUid
                    || names == null
                    || !EngineCallerPolicy.allowsCaller(new HashSet<>(Arrays.asList(names)),
                       signerDigest(pm, EngineCallerPolicy.BASE_PACKAGE), signerDigest(pm, getPackageName()))) {
                throw new SecurityException("Engine caller not trusted");
            }
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException ex) {
            throw new SecurityException("Engine caller not trusted");
        }
        return callingUid;
    }

    @SuppressWarnings("deprecation")
    private static byte[] signerDigest(PackageManager pm, String packageName)
            throws PackageManager.NameNotFoundException, NoSuchAlgorithmException {
        Signature[] current;
        if (Build.VERSION.SDK_INT >= 28) {
            PackageInfo info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
            current = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        } else {
            current = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures;
        }
        if (current == null || current.length != 1) return null;
        return MessageDigest.getInstance("SHA-256").digest(current[0].toByteArray());
    }
}
