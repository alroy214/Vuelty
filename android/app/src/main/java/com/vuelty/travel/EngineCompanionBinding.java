package com.vuelty.travel;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import android.system.ErrnoException;
import com.vuelty.travel.engine.IEngineModelValidationCallback;
import com.vuelty.travel.engine.IVueltyEngine;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Draft worker-only one-shot validation transport. No Ask integration, inference, storage or install. */
final class EngineCompanionBinding {
    private static final long CONNECT_MS = 20_000;
    private static final long VALIDATE_MS = 130_000;
    enum Result { UNAVAILABLE, REJECTED, CANCELLED, TIMED_OUT, DISCONNECTED, VERIFIED_BYTES_ONLY }
    enum Model {
        QWEN("qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",347_251_840L,"2df6821ec12702dafd33915e7a1a1adc7c4b053f3672fd9555dfaf3a114c4139"),
        GEMMA("gemma3-1b-it-int4.litertlm",584_417_280L,"1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be");
        final String id, sha256; final long bytes;
        Model(String id,long bytes,String sha256) { this.id=id; this.bytes=bytes; this.sha256=sha256; }
    }
    private static final class Response {
        final String id; final int result, uid;
        Response(String id,int result,int uid) { this.id=id; this.result=result; this.uid=uid; }
    }
    private EngineCompanionBinding() {}

    /** Caller retains ownership of an already selected ModelStore read-only FD; never accept a path or URI. */
    static Result validate(Context caller, boolean explicitUserAction, Model model,
            ParcelFileDescriptor borrowed, CancellationSignal cancellation) {
        // Android exposes the read-only descriptor access-mode check from API 30.
        if (Build.VERSION.SDK_INT < 30) return Result.UNAVAILABLE;
        if (!explicitUserAction || caller == null || model == null || borrowed == null || cancellation == null
                || Looper.myLooper() == Looper.getMainLooper() || EngineCompanionTrust.officialRelease() == null)
            return Result.UNAVAILABLE;
        Context context = caller.getApplicationContext();
        if (context == null) return Result.UNAVAILABLE;
        if (cancellation.isCanceled()) return Result.CANCELLED;
        EngineCompanionSession session = new EngineCompanionSession();
        Object token = session.begin(true, EngineCompanionPackageEvidence.availability(context));
        if (token == null) return Result.UNAVAILABLE;
        CountDownLatch connected = new CountDownLatch(1), completed = new CountDownLatch(1);
        AtomicReference<IBinder> remoteBinder = new AtomicReference<>();
        AtomicReference<Response> response = new AtomicReference<>();
        AtomicBoolean disconnected = new AtomicBoolean();
        Runnable markDead = () -> { disconnected.set(true); session.invalidate(token); connected.countDown(); completed.countDown(); };
        IBinder.DeathRecipient death = markDead::run;
        ComponentName expected = EngineCompanionPackageEvidence.component();
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (!expected.equals(name) || binder == null || !remoteBinder.compareAndSet(null,binder)) { markDead.run(); return; }
                connected.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName name) { markDead.run(); }
            @Override public void onBindingDied(ComponentName name) { markDead.run(); }
            @Override public void onNullBinding(ComponentName name) { markDead.run(); }
        };
        boolean bound = false, linked = false, submitted = false, accepted = false, confirmed = false;
        IBinder endpoint = null; IVueltyEngine remote = null; String requestId = null;
        try {
            if (cancellation.isCanceled()) return Result.CANCELLED;
            bound = context.bindService(new Intent().setComponent(expected), connection, Context.BIND_AUTO_CREATE);
            if (!bound) return Result.REJECTED;
            if (!awaitSignal(connected, CONNECT_MS, cancellation::isCanceled)) return cancellation.isCanceled()?Result.CANCELLED:Result.TIMED_OUT;
            if (disconnected.get()) return Result.DISCONNECTED;
            endpoint = remoteBinder.get();
            if (endpoint == null || !endpoint.isBinderAlive()) return Result.DISCONNECTED;
            endpoint.linkToDeath(death,0); linked = true;
            if (!session.connected(token,expected.getPackageName(),expected.getClassName(),EngineCompanionPackageEvidence.availability(context))) return Result.REJECTED;
            if (!IVueltyEngine.class.getName().equals(endpoint.getInterfaceDescriptor())) return Result.REJECTED;
            remote = IVueltyEngine.Stub.asInterface(endpoint);
            // AIDL calls are synchronous; waits around connection/callback are bounded, not kernel IPC preemption.
            int protocol = remote.getProtocolVersion();
            if (disconnected.get() || !endpoint.isBinderAlive()) return Result.DISCONNECTED;
            EngineCompanionTrust.Availability eligibility = EngineCompanionPackageEvidence.availability(context);
            if (!session.handshake(token,protocol,eligibility==EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE,eligibility)) return Result.REJECTED;
            if (cancellation.isCanceled()) return Result.CANCELLED;
            if (borrowed.getStatSize() != model.bytes || (Os.fcntlInt(borrowed.getFileDescriptor(),OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE)!=OsConstants.O_RDONLY)
                return Result.REJECTED;
            requestId = UUID.randomUUID().toString();
            if (!session.beginValidation(token,true,requestId,EngineCompanionPackageEvidence.availability(context))) return Result.REJECTED;
            if (cancellation.isCanceled()) return Result.CANCELLED;
            final String expectedRequest = requestId;
            IEngineModelValidationCallback cb = new IEngineModelValidationCallback.Stub() {
                @Override public void onResult(String id,int code) {
                    // Capture UID while in the incoming Binder transaction, never trust an argument for identity.
                    int uid = Binder.getCallingUid();
                    if (expectedRequest.equals(id) && response.compareAndSet(null,new Response(id,code,uid))) completed.countDown();
                }
            };
            // DUP is client-owned; borrowed remains caller-owned. AIDL transfers the remote duplicate.
            try (ParcelFileDescriptor sending = duplicateForTransfer(borrowed)) {
                if (cancellation.isCanceled()) return Result.CANCELLED;
                submitted = true;
                accepted = remote.submitModelValidation(requestId,model.id,model.bytes,model.sha256,sending,cb)==0;
            }
            if (!accepted) return Result.REJECTED;
            if (!awaitSignal(completed,VALIDATE_MS,cancellation::isCanceled)) return cancellation.isCanceled()?Result.CANCELLED:Result.TIMED_OUT;
            if (cancellation.isCanceled()) return Result.CANCELLED;
            if (disconnected.get()) return Result.DISCONNECTED;
            Response received = response.get();
            if (received == null) return Result.REJECTED;
            boolean trusted = EngineCompanionPackageEvidence.verifiedCallbackUid(context,received.uid);
            if (cancellation.isCanceled()) return Result.CANCELLED;
            confirmed = session.validationResult(token,received.id,trusted,received.result==0);
            return confirmed ? Result.VERIFIED_BYTES_ONLY : Result.REJECTED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); return Result.CANCELLED;
        } catch (RemoteException | ErrnoException | IOException | RuntimeException e) {
            return Result.REJECTED;
        } finally {
            if (submitted && !confirmed && remote != null && requestId != null) {
                session.cancel(token);
                try { remote.cancelModelValidation(requestId); } catch (RemoteException | RuntimeException ignored) {}
            }
            session.close();
            if (linked && endpoint != null) { try { endpoint.unlinkToDeath(death,0); } catch (RuntimeException ignored) {} }
            if (bound) { try { context.unbindService(connection); } catch (RuntimeException ignored) {} }
        }
    }

    /** Produces exactly one client-owned copy, never closes the borrowed original. */
    static ParcelFileDescriptor duplicateForTransfer(ParcelFileDescriptor borrowed) throws IOException {
        return ParcelFileDescriptor.dup(borrowed.getFileDescriptor());
    }

    /** Cooperative bounded waiting. Cancel never turns a simultaneously signalled result into success. */
    static boolean awaitSignal(CountDownLatch signal,long timeoutMs,BooleanSupplier cancelled) throws InterruptedException {
        long remaining = Math.max(0,timeoutMs);
        long deadline = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(remaining);
        while (!cancelled.getAsBoolean()) {
            long nanos = deadline-System.nanoTime();
            if (nanos<=0) return false;
            if (signal.getCount()==0) return !cancelled.getAsBoolean();
            signal.await(Math.min(nanos,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS);
        }
        return false;
    }
}
