package com.vuelty.travel.engine;

import java.util.function.LongSupplier;
import java.util.concurrent.TimeUnit;

/** Internal single-flight lease; no file/path is held by the gate. Cancellation is cooperative. */
final class EngineModelValidationGate {
    enum Result { VERIFIED_BYTES_ONLY, REJECTED, CANCELLED }
    static final long LEASE_NANOS = TimeUnit.MINUTES.toNanos(2);
    private final LongSupplier clock;
    private Lease active;
    private boolean closed;

    EngineModelValidationGate(LongSupplier clock) { this.clock = clock; }

    static final class Lease {
        private final int uid;
        private final String requestId;
        private final long admittedAt;
        private volatile boolean cancelled;
        private Lease(int uid, String requestId, long admittedAt) {
            this.uid = uid;
            this.requestId = requestId;
            this.admittedAt = admittedAt;
        }
    }

    synchronized Lease begin(int uid, String requestId) {
        if (closed || active != null || uid <= 0 || requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}")) return null;
        active = new Lease(uid, requestId, clock.getAsLong());
        return active;
    }

    synchronized boolean cancel(int uid, String requestId) {
        if (active == null || active.uid != uid || !active.requestId.equals(requestId)) return false;
        active.cancelled = true;
        return true;
    }

    synchronized void cancel(Lease lease) {
        if (active == lease && lease != null) lease.cancelled = true;
    }

    synchronized boolean shouldStop(Lease lease) {
        return closed || lease == null || active != lease || lease.cancelled || clock.getAsLong() - lease.admittedAt >= LEASE_NANOS;
    }

    /** Only the original worker may release the slot; a cancelled job remains busy until cleanup. */
    synchronized Result finish(Lease lease, boolean verified) {
        if (active != lease || lease == null) return Result.CANCELLED;
        boolean stopped = shouldStop(lease);
        active = null;
        return stopped ? Result.CANCELLED : (verified ? Result.VERIFIED_BYTES_ONLY : Result.REJECTED);
    }

    synchronized void shutdown() {
        closed = true;
        if (active != null) active.cancelled = true;
    }
}
