package com.vuelty.travel;

import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import static org.junit.Assert.*;

public class EngineCompanionBindingTest {
    @Test public void alreadySignalledCallbackIsAcceptedOnlyBeforeDeadline() throws Exception {
        assertTrue(EngineCompanionBinding.awaitSignal(new CountDownLatch(0),1000,()->false));
        assertFalse(EngineCompanionBinding.awaitSignal(new CountDownLatch(0),0,()->false));
    }
    @Test public void cancellationWinsOverAlreadySignalledResult() throws Exception {
        assertFalse(EngineCompanionBinding.awaitSignal(new CountDownLatch(0),1000,()->true));
    }
    @Test public void absentCallbackTimesOut() throws Exception {
        assertFalse(EngineCompanionBinding.awaitSignal(new CountDownLatch(1),5,()->false));
    }
    @Test public void interruptionStopsWait() {
        Thread.currentThread().interrupt();
        try { EngineCompanionBinding.awaitSignal(new CountDownLatch(1),1000,()->false); fail("must interrupt"); }
        catch (InterruptedException expected) { /* worker owner releases resources */ }
        finally { Thread.interrupted(); }
    }
    @Test public void noSignedReleaseMeansNoTransportCanBeActivated() {
        assertNull(EngineCompanionTrust.officialRelease());
        assertEquals(EngineCompanionBinding.Result.UNAVAILABLE,
            EngineCompanionBinding.validate(null,true,EngineCompanionBinding.Model.QWEN,null,null));
    }
}
