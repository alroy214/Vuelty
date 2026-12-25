package com.vuelty.travel.engine;

import java.util.function.LongSupplier;
import java.util.concurrent.TimeUnit;

/** Internal single-flight lease; no file/path is held by the gate. Cancellation is cooperative. */
final class EngineModelValidationGate {
    enum Result { VERIFIED_BYTES_ONLY, REJECTED, CANCELLED }
    enum InferenceCompletion { DELIVER, CANCELLED, STALE }
    private enum Kind { VALIDATION, INFERENCE }
    static final long LEASE_NANOS = TimeUnit.MINUTES.toNanos(2);
    private final LongSupplier clock;
    private Lease active;
    private boolean closed;

    EngineModelValidationGate(LongSupplier clock) { this.clock = clock; }

    static final class Lease {
        private final int uid;
        private final String requestId;
        private final long admittedAt;
        private final Kind kind;
        private final Object callbackIdentity;
        private volatile boolean cancelled;
        private Lease(int uid, String requestId, long admittedAt, Kind kind, Object callbackIdentity) {
            this.uid = uid;
            this.requestId = requestId;
            this.admittedAt = admittedAt;
            this.kind = kind;
            this.callbackIdentity = callbackIdentity;
        }
    }

    synchronized Lease begin(int uid, String requestId) {
        return beginTyped(uid, requestId, Kind.VALIDATION, null);
    }

    /** Future v3 worker must authenticate the Binder UID and retain the exact callback Binder first. */
    synchronized Lease beginInference(int uid, String requestId, Object callbackIdentity) {
        if (callbackIdentity == null) return null;
        return beginTyped(uid, requestId, Kind.INFERENCE, callbackIdentity);
    }

    private Lease beginTyped(int uid, String requestId, Kind kind, Object callbackIdentity) {
        if (closed || active != null || uid <= 0 || requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}")) return null;
        active = new Lease(uid, requestId, clock.getAsLong(), kind, callbackIdentity);
        return active;
    }

    synchronized boolean cancel(int uid, String requestId) {
        return cancelTyped(uid, requestId, Kind.VALIDATION);
    }

    synchronized boolean cancelInference(int uid, String requestId) {
        return cancelTyped(uid, requestId, Kind.INFERENCE);
    }

    private boolean cancelTyped(int uid, String requestId, Kind kind) {
        if (active == null || active.kind != kind || active.uid != uid || !active.requestId.equals(requestId)) return false;
        active.cancelled = true;
        return true;
    }

    synchronized void cancel(Lease lease) {
        if (active == lease && lease != null && lease.kind == Kind.VALIDATION) lease.cancelled = true;
    }

    /** Death event must belong to the exact accepted inference callback, not a reused nonce. */
    synchronized void cancelInference(Lease lease, Object callbackIdentity) {
        if (active == lease && lease != null && lease.kind == Kind.INFERENCE && lease.callbackIdentity == callbackIdentity) lease.cancelled = true;
    }

    synchronized boolean shouldStop(Lease lease) {
        return closed || lease == null || active != lease || lease.cancelled || clock.getAsLong() - lease.admittedAt >= LEASE_NANOS;
    }

    /** Only the original worker may release the slot; a cancelled job remains busy until cleanup. */
    synchronized Result finish(Lease lease, boolean verified) {
        if (active != lease || lease == null || lease.kind != Kind.VALIDATION) return Result.CANCELLED;
        boolean stopped = shouldStop(lease);
        active = null;
        return stopped ? Result.CANCELLED : (verified ? Result.VERIFIED_BYTES_ONLY : Result.REJECTED);
    }

    /** Complete only after descriptor, stage and native resources close. Never release a different lease. */
    synchronized InferenceCompletion finishInference(Lease lease, Object callbackIdentity) {
        if (active != lease || lease == null || lease.kind != Kind.INFERENCE || lease.callbackIdentity != callbackIdentity)
            return InferenceCompletion.STALE;
        boolean stopped = shouldStop(lease);
        active = null;
        return stopped ? InferenceCompletion.CANCELLED : InferenceCompletion.DELIVER;
    }

    synchronized void shutdown() {
        closed = true;
        if (active != null) active.cancelled = true;
    }
}
