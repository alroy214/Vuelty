package com.vuelty.travel;

/** Single-use, synchronous state policy for the separate engine client. No Binder or file I/O here. */
final class EngineCompanionSession {
    static final int PROTOCOL_VERSION = 2; // #276; never negotiate down.
    enum State { CLOSED, CONNECTING, HANDSHAKING, READY, VALIDATING, CANCELLING, VERIFIED_BYTES_ONLY, FAILED }
    private State state = State.CLOSED;
    private Object attempt;
    private String requestId;
    private boolean terminal;

    synchronized State state() { return state; }

    /** Must be driven by an explicit UI action and a fresh official installed-package preflight. */
    synchronized Object begin(boolean explicitUserAction, EngineCompanionTrust.Availability availability) {
        if (terminal || state != State.CLOSED || !explicitUserAction
                || availability != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE) return null;
        attempt = new Object();
        state = State.CONNECTING;
        return attempt;
    }

    private boolean current(Object token) { return token != null && token == attempt && !terminal; }

    synchronized boolean connected(Object token, String packageName, String className,
            EngineCompanionTrust.Availability freshAvailability) {
        if (!current(token) || state != State.CONNECTING) return false;
        if (!EngineCompanionTrust.ENGINE_PACKAGE.equals(packageName)
                || !EngineCompanionTrust.ENGINE_SERVICE.equals(className)
                || freshAvailability != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE) {
            fail(); return false;
        }
        state = State.HANDSHAKING;
        return true;
    }

    synchronized boolean handshake(Object token, int protocol, boolean officialRemoteIdentity,
            EngineCompanionTrust.Availability freshAvailability) {
        if (!current(token) || state != State.HANDSHAKING) return false;
        if (protocol != PROTOCOL_VERSION || !officialRemoteIdentity
                || freshAvailability != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE) {
            fail(); return false;
        }
        state = State.READY;
        return true;
    }

    /** One request only per connection. Adapter creates a fresh unpredictable ID, not a user string. */
    synchronized boolean beginValidation(Object token, boolean explicitUserAction, String id,
            EngineCompanionTrust.Availability freshAvailability) {
        if (!current(token) || state != State.READY || !explicitUserAction) return false;
        if (freshAvailability != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE
                || id == null || !id.matches("[A-Za-z0-9_-]{32,64}")) { fail(); return false; }
        requestId = id;
        state = State.VALIDATING;
        return true;
    }

    /** Cancellation never converts a late successful result into local success. */
    synchronized String cancel(Object token) {
        if (!current(token) || state != State.VALIDATING) return null;
        state = State.CANCELLING;
        return requestId;
    }

    /** The adapter must authenticate Binder callback UID; do not trust callback data or stale IDs. */
    synchronized boolean validationResult(Object token, String id, boolean officialCallbackIdentity,
            boolean verifiedBytesOnly) {
        if (!current(token) || (state != State.VALIDATING && state != State.CANCELLING)) return false;
        if (!officialCallbackIdentity || id == null || !id.equals(requestId)) return false;
        if (state == State.CANCELLING || !verifiedBytesOnly) { fail(); return false; }
        // Verified bytes do not imply a model runtime is ready or a question can be answered.
        state = State.VERIFIED_BYTES_ONLY;
        terminal = true;
        requestId = null;
        return true;
    }

    /** Adapter calls on bind death, disconnect, timeout, rejection or stale installed-package state. */
    synchronized void invalidate(Object token) { if (current(token)) fail(); }

    /** Owner must close local FD, cancel pending request and unbind outside this state policy. */
    synchronized void close() { terminal = true; state = State.CLOSED; requestId = null; attempt = null; }
    private void fail() { terminal = true; state = State.FAILED; requestId = null; attempt = null; }
}
