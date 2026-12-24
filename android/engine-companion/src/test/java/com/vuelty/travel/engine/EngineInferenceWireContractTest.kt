package com.vuelty.travel.engine

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class EngineInferenceWireContractTest {
    private val now = AtomicLong(0)
    private val gate = EngineModelValidationGate { now.get() }
    private val callback = Any()
    private val uid = 10001
    private val id = "fixture-1"
    private fun lease() = requireNotNull(gate.beginInference(uid, id, callback))
    private val answer = EngineInferenceWork.Outcome.Answer("Kyoto")

    @Test fun validationAndInferenceShareSlotWithoutCrossCancelOrFinish() {
        val validation = requireNotNull(gate.begin(uid, id))
        assertNull(gate.beginInference(uid, id, callback))
        assertFalse(gate.cancelInference(uid, id))
        assertEquals(EngineModelValidationGate.InferenceCompletion.STALE, gate.finishInference(validation, callback))
        assertEquals(EngineModelValidationGate.Result.VERIFIED_BYTES_ONLY, gate.finish(validation, true))
        val inference = lease()
        assertNull(gate.begin(uid, id))
        assertFalse(gate.cancel(uid, id)); gate.cancel(inference)
        assertFalse(gate.shouldStop(inference))
        assertEquals(EngineModelValidationGate.Result.CANCELLED, gate.finish(inference, true))
        assertNull(gate.begin(uid, id))
        assertEquals(EngineModelValidationGate.InferenceCompletion.DELIVER, gate.finishInference(inference, callback))
    }
    @Test fun exactCallerAndNonceCancelButStillHoldSlotUntilFinish() {
        val inference = lease()
        assertFalse(gate.cancelInference(uid + 1, id))
        assertFalse(gate.cancelInference(uid, "other"))
        assertFalse(gate.shouldStop(inference))
        assertTrue(gate.cancelInference(uid, id)); assertTrue(gate.shouldStop(inference))
        assertNull(gate.beginInference(uid, "other", callback))
        val result = gate.finishInference(inference, callback)
        assertEquals(EngineModelValidationGate.InferenceCompletion.CANCELLED, result)
        assertEquals(EngineInferenceWireContract.Receipt(id, 2, ""), EngineInferenceWireContract.encode(id, result, answer))
        assertNotNull(gate.begin(uid, id))
    }
    @Test fun callbackIdentityAndStaleDeathCannotReleaseOrCancelLaterLease() {
        val first = lease(); val other = Any()
        gate.cancelInference(first, other); assertFalse(gate.shouldStop(first))
        assertEquals(EngineModelValidationGate.InferenceCompletion.STALE, gate.finishInference(first, other))
        assertNull(gate.begin(uid, id))
        gate.cancelInference(first, callback)
        assertEquals(EngineModelValidationGate.InferenceCompletion.CANCELLED, gate.finishInference(first, callback))
        val second = requireNotNull(gate.beginInference(uid, id, other))
        gate.cancelInference(first, callback); assertFalse(gate.shouldStop(second))
        assertEquals(EngineModelValidationGate.InferenceCompletion.STALE, gate.finishInference(first, callback))
        assertEquals(EngineModelValidationGate.InferenceCompletion.DELIVER, gate.finishInference(second, other))
    }
    @Test fun expiryRejectsAnswerAndShutdownRejectsAdmittance() {
        val inference = lease()
        now.set(EngineModelValidationGate.LEASE_NANOS)
        val expired = gate.finishInference(inference, callback)
        assertEquals(EngineModelValidationGate.InferenceCompletion.CANCELLED, expired)
        assertEquals(EngineInferenceWireContract.Receipt(id, 2, ""), EngineInferenceWireContract.encode(id, expired, answer))
        val second = lease(); gate.shutdown()
        assertTrue(gate.shouldStop(second)); assertNull(gate.beginInference(uid, id, callback))
        assertEquals(EngineModelValidationGate.InferenceCompletion.CANCELLED, gate.finishInference(second, callback))
    }
    @Test fun malformedOrMissingCallbackNotAdmitted() {
        assertNull(gate.beginInference(uid, id, null)); assertNull(gate.beginInference(0, id, callback))
        assertNull(gate.beginInference(uid, "../x", callback)); assertNull(gate.beginInference(uid, "x".repeat(65), callback))
        assertNotNull(gate.beginInference(uid, id, callback))
    }
    @Test fun exactResultShapeAndNonceRejectMalformedReceipts() {
        val w = EngineInferenceWireContract
        assertTrue(w.validReceipt(id, id, 0, "Kyoto")); assertTrue(w.validReceipt(id, id, 3, ""))
        assertFalse(w.validReceipt(id, "other", 0, "Kyoto")); assertFalse(w.validReceipt(id, id, 4, ""))
        assertFalse(w.validReceipt(id, id, 0, "")); assertFalse(w.validReceipt(id, id, 1, "diagnostic"))
        assertFalse(w.validReceipt(id, id, 0, "x".repeat(4097))); assertFalse(w.validReceipt(id, id, 2, null))
    }
    @Test fun completionProducesAtMostOneAndNoPayloadOnFailure() {
        val w = EngineInferenceWireContract; val inference = lease()
        val result = gate.finishInference(inference, callback)
        assertEquals(EngineInferenceWireContract.Receipt(id, 0, "Kyoto"), w.encode(id, result, answer))
        assertEquals(EngineInferenceWireContract.Receipt(id, 3, ""), w.encode(id, result, EngineInferenceWork.Outcome.Answer("x".repeat(4097))))
        assertEquals(EngineInferenceWireContract.Receipt(id, 1, ""), w.encode(id, result, EngineInferenceWork.Outcome.Rejected))
        assertNull(w.encode(id, gate.finishInference(inference, callback), answer))
    }
}
