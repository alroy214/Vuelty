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
import com.vuelty.travel.engine.IEngineInferenceCallback;
import com.vuelty.travel.engine.IVueltyEngineInference;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Offline V3 transport: exact official normal Preview identity and explicit user choice only. */
final class EngineInferenceClientBinding {
    private static final long CONNECT_MS = 20_000, INFERENCE_MS = 130_000;
    private static final AtomicBoolean ACTIVE = new AtomicBoolean();
    private static final String ACTION = "com.vuelty.travel.engine.BIND_INFERENCE_V3";
    enum Status { UNAVAILABLE, REJECTED, CANCELLED, TIMED_OUT, DISCONNECTED, FAILED, ANSWER }
    static final class Result {
        final Status status; final String answer;
        private Result(Status status,String answer) { this.status=status; this.answer=answer; }
    }
    private static Result outcome(Status status) { return new Result(status,""); }
    private static final class Response {
        final String id, answer; final int result, uid;
        Response(String id,int result,String answer,int uid) { this.id=id; this.result=result; this.answer=answer; this.uid=uid; }
    }
    static boolean enabled() { return EngineCompanionTrust.officialRelease() != null
            && Build.VERSION.SDK_INT >= 30 && EngineCompanionTrust.supportsAbi(Build.SUPPORTED_ABIS); }
    static boolean validPrompt(String prompt) { return prompt != null && !prompt.trim().isEmpty() && prompt.length() <= 600; }
    static Result decode(String expected,String actual,int status,String answer,boolean trusted,boolean stopped) {
        if (stopped) return outcome(Status.CANCELLED);
        if (!trusted || expected == null || !expected.equals(actual) || answer == null) return outcome(Status.REJECTED);
        if (status == 0) return !answer.trim().isEmpty() && answer.length() <= 4096 ? new Result(Status.ANSWER,answer) : outcome(Status.REJECTED);
        if (!answer.isEmpty()) return outcome(Status.REJECTED);
        if (status == 2) return outcome(Status.CANCELLED);
        if (status == 3) return outcome(Status.FAILED);
        return outcome(Status.REJECTED);
    }
    private EngineInferenceClientBinding() {}

    /** Caller retains ownership of an already selected ModelStore read-only FD; never accept a path or URI. */
    static Result infer(Context caller, boolean explicitEngineAndModelChoice, EngineCompanionBinding.Model model, String prompt,
            ParcelFileDescriptor borrowed, CancellationSignal cancellation) {
        // Android exposes the read-only descriptor access-mode check from API 30.
        if (Build.VERSION.SDK_INT < 30) return outcome(Status.UNAVAILABLE);
        if (!enabled() || !explicitEngineAndModelChoice || !validPrompt(prompt) || caller == null || model == null || borrowed == null || cancellation == null
                || Looper.myLooper() == Looper.getMainLooper() || EngineCompanionTrust.officialRelease() == null)
            return outcome(Status.UNAVAILABLE);
        Context context = caller.getApplicationContext();
        if (context == null) return outcome(Status.UNAVAILABLE);
        if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
        if (!eligible(context) || !ACTIVE.compareAndSet(false,true)) return outcome(Status.UNAVAILABLE);
        CountDownLatch connected = new CountDownLatch(1), completed = new CountDownLatch(1);
        AtomicReference<IBinder> remoteBinder = new AtomicReference<>();
        AtomicReference<Response> response = new AtomicReference<>();
        AtomicBoolean disconnected = new AtomicBoolean(), closed = new AtomicBoolean();
        Runnable markDead = () -> { disconnected.set(true); connected.countDown(); completed.countDown(); };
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
        boolean bound = false, linked = false, submitted = false, accepted = false, terminal = false;
        IBinder endpoint = null; IVueltyEngineInference remote = null; String requestId = null;
        try {
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            bound = context.bindService(new Intent(ACTION).setComponent(expected), connection, Context.BIND_AUTO_CREATE);
            if (!bound) return outcome(Status.REJECTED);
            if (!EngineCompanionBinding.awaitSignal(connected, CONNECT_MS, cancellation::isCanceled)) return outcome(cancellation.isCanceled()?Status.CANCELLED:Status.TIMED_OUT);
            if (disconnected.get()) return outcome(Status.DISCONNECTED);
            endpoint = remoteBinder.get();
            if (endpoint == null || !endpoint.isBinderAlive()) return outcome(Status.DISCONNECTED);
            endpoint.linkToDeath(death,0); linked = true;
            if (!eligible(context)) return outcome(Status.REJECTED);
            if (!IVueltyEngineInference.class.getName().equals(endpoint.getInterfaceDescriptor())) return outcome(Status.REJECTED);
            remote = IVueltyEngineInference.Stub.asInterface(endpoint);
            // AIDL calls are synchronous; waits around connection/callback are bounded, not kernel IPC preemption.
            int protocol = remote.getProtocolVersion();
            if (disconnected.get() || !endpoint.isBinderAlive()) return outcome(Status.DISCONNECTED);
            if (protocol != 3 || !eligible(context)) return outcome(Status.REJECTED);
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            if (borrowed.getStatSize() != model.bytes || (Os.fcntlInt(borrowed.getFileDescriptor(),OsConstants.F_GETFL,0)&OsConstants.O_ACCMODE)!=OsConstants.O_RDONLY)
                return outcome(Status.REJECTED);
            requestId = UUID.randomUUID().toString();
            if (!eligible(context)) return outcome(Status.REJECTED);
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            final String expectedRequest = requestId;
            IEngineInferenceCallback cb = new IEngineInferenceCallback.Stub() {
                @Override public void onResult(String id,int code,String answer) {
                    // Capture UID while in the incoming Binder transaction, never trust an argument for identity.
                    int uid = Binder.getCallingUid();
                    if (!closed.get() && expectedRequest.equals(id) && answer != null && answer.length() <= 4096 && !disconnected.get() && !cancellation.isCanceled() && response.compareAndSet(null,new Response(id,code,answer,uid))) completed.countDown();
                }
            };
            // DUP is client-owned; borrowed remains caller-owned. AIDL transfers the remote duplicate.
            try (ParcelFileDescriptor sending = EngineCompanionBinding.duplicateForTransfer(borrowed)) {
                if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
                submitted = true;
                accepted = remote.submitInference(requestId,model.id,model.bytes,model.sha256,prompt,sending,cb)==0;
            }
            if (!accepted) return outcome(Status.REJECTED);
            if (!EngineCompanionBinding.awaitSignal(completed,INFERENCE_MS,cancellation::isCanceled)) return outcome(cancellation.isCanceled()?Status.CANCELLED:Status.TIMED_OUT);
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            if (disconnected.get()) return outcome(Status.DISCONNECTED);
            Response received = response.get();
            if (received == null) return outcome(Status.REJECTED);
            boolean trusted = EngineCompanionPackageEvidence.verifiedCallbackUid(context,received.uid);
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            if (disconnected.get() || !endpoint.isBinderAlive()) return outcome(Status.DISCONNECTED);
            Result result = decode(expectedRequest,received.id,received.result,received.answer,trusted,cancellation.isCanceled() || disconnected.get());
            terminal = trusted && !cancellation.isCanceled() && !disconnected.get() && result.status != Status.REJECTED;
            if (cancellation.isCanceled()) return outcome(Status.CANCELLED);
            if (disconnected.get()) return outcome(Status.DISCONNECTED);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); return outcome(Status.CANCELLED);
        } catch (RemoteException | ErrnoException | IOException | RuntimeException e) {
            return outcome(Status.REJECTED);
        } finally {
            closed.set(true);
            response.set(null);
            if (submitted && !terminal && remote != null && requestId != null) {
                try { remote.cancelInference(requestId); } catch (RemoteException | RuntimeException ignored) {}
            }
            if (linked && endpoint != null) { try { endpoint.unlinkToDeath(death,0); } catch (RuntimeException ignored) {} }
            if (bound) { try { context.unbindService(connection); } catch (RuntimeException ignored) {} }
            ACTIVE.set(false);
        }
    }

    private static boolean eligible(Context context) {
        return EngineCompanionPackageEvidence.availability(context) == EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE;
    }
}
