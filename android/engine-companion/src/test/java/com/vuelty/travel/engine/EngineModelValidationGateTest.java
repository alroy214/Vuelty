package com.vuelty.travel.engine;

import org.junit.Test;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class EngineModelValidationGateTest {
    private final AtomicLong now = new AtomicLong(10);
    private final EngineModelValidationGate gate = new EngineModelValidationGate(now::get);

    @Test public void admitsOnlyOneBoundedRequestAndRejectsInvalidIds() {
        assertNull(gate.begin(0, "valid"));
        assertNull(gate.begin(12345, null));
        assertNull(gate.begin(12345, "../path"));
        assertNull(gate.begin(12345, new String(new char[65]).replace('\0', 'a')));
        EngineModelValidationGate.Lease first = gate.begin(12345, "request-1");
        assertNotNull(first);
        assertNull(gate.begin(12345, "request-2"));
        assertFalse(gate.shouldStop(first));
        assertEquals(EngineModelValidationGate.Result.VERIFIED_BYTES_ONLY, gate.finish(first, true));
        assertNotNull(gate.begin(12345, "request-2"));
    }
    @Test public void cancellationRequiresMatchingOwnerAndRetainsSlotUntilCleanup() {
        EngineModelValidationGate.Lease lease = gate.begin(12345, "exact");
        assertFalse(gate.cancel(12346, "exact"));
        assertFalse(gate.cancel(12345, "wrong"));
        assertFalse(gate.shouldStop(lease));
        assertTrue(gate.cancel(12345, "exact"));
        assertTrue(gate.shouldStop(lease));
        assertNull(gate.begin(12345, "other"));
        assertEquals(EngineModelValidationGate.Result.CANCELLED, gate.finish(lease, true));
        assertNotNull(gate.begin(12345, "other"));
    }
    @Test public void expiredLeaseCancelsWithoutAcceptingNewWorkUntilRelease() {
        EngineModelValidationGate.Lease lease = gate.begin(12345, "first");
        now.addAndGet(EngineModelValidationGate.LEASE_NANOS - 1);
        assertFalse(gate.shouldStop(lease));
        now.incrementAndGet();
        assertTrue(gate.shouldStop(lease));
        assertNull(gate.begin(12345, "second"));
        assertEquals(EngineModelValidationGate.Result.CANCELLED, gate.finish(lease, false));
        assertNotNull(gate.begin(12345, "second"));
    }
    @Test public void staleDeathOrCompletionCannotAffectNewerLease() {
        EngineModelValidationGate.Lease first = gate.begin(12345, "request");
        assertEquals(EngineModelValidationGate.Result.REJECTED, gate.finish(first, false));
        EngineModelValidationGate.Lease second = gate.begin(12345, "request");
        gate.cancel(first);
        assertEquals(EngineModelValidationGate.Result.CANCELLED, gate.finish(first, true));
        assertFalse(gate.shouldStop(second));
        assertEquals(EngineModelValidationGate.Result.VERIFIED_BYTES_ONLY, gate.finish(second, true));
    }
    @Test public void shutdownStopsActiveAndRejectsAllFutureWork() {
        EngineModelValidationGate.Lease first = gate.begin(12345, "request");
        gate.shutdown();
        assertTrue(gate.shouldStop(first));
        assertEquals(EngineModelValidationGate.Result.CANCELLED, gate.finish(first, true));
        assertNull(gate.begin(12345, "new"));
    }
}
