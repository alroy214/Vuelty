package com.vuelty.travel.engine

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import org.junit.Assert.*
import org.junit.Test

class EngineInferenceWorkTest {
    private class Resource(val onClose: () -> Unit = {}) : Closeable {
        var closes = 0
        override fun close() { closes++; onClose() }
    }
    private val pinned = EngineModelContract.QWEN
    private fun request() = requireNotNull(EngineInferenceWork.Request.from("fixture-1", pinned.id, pinned.bytes, pinned.sha256, " Kyoto? "))
    private val running = BooleanSupplier { false }

    @Test fun envelopeRequiresExactPinsNonceAndPrompt() {
        assertEquals("Kyoto?", request().prompt)
        assertSame(pinned, request().model)
        assertNull(EngineInferenceWork.Request.from("../x", pinned.id, pinned.bytes, pinned.sha256, "Kyoto?"))
        assertNull(EngineInferenceWork.Request.from("fixture-1", pinned.id, pinned.bytes + 1, pinned.sha256, "Kyoto?"))
        assertNull(EngineInferenceWork.Request.from("fixture-1", pinned.id, pinned.bytes, "a".repeat(64), "Kyoto?"))
        assertNull(EngineInferenceWork.Request.from("fixture-1", pinned.id, pinned.bytes, pinned.sha256, "x".repeat(601)))
        assertNull(EngineInferenceWork.Request.from("fixture-1", pinned.id, pinned.bytes, pinned.sha256, "  "))
    }
    @Test fun rejectionAndPreCancelCloseWithoutStage() {
        val rejected = Resource(); val cancelled = Resource()
        fun run(input: Resource, req: EngineInferenceWork.Request?, stop: BooleanSupplier) =
            EngineInferenceWork.executeWith<Resource, Resource>(input, req, stop,
                { _, _, _ -> error("stage must not run") }, { _, _, _ -> error("inference must not run") })
        assertEquals(EngineInferenceWork.Outcome.Rejected, run(rejected, null, running))
        assertEquals(EngineInferenceWork.Outcome.Cancelled, run(cancelled, request(), BooleanSupplier { true }))
        assertEquals(1, rejected.closes); assertEquals(1, cancelled.closes)
    }
    @Test fun successfulStageConsumesInputAndClosesBeforeAnswer() {
        val input = Resource(); val stage = Resource()
        val outcome = EngineInferenceWork.executeWith(input, request(), running,
            { fd, _, _ -> fd.close(); stage }, { snapshot, job, _ ->
                assertEquals(1, input.closes); assertSame(stage, snapshot); assertEquals(0, stage.closes)
                assertEquals("Kyoto?", job.prompt); " Kyoto "
            })
        assertEquals(EngineInferenceWork.Outcome.Answer("Kyoto"), outcome)
        assertEquals(1, input.closes); assertEquals(1, stage.closes)
    }
    @Test fun cancelBetweenStageAndNativeDiscardsStage() {
        val input = Resource(); val stage = Resource(); val stop = AtomicBoolean(false)
        val outcome = EngineInferenceWork.executeWith(input, request(), BooleanSupplier { stop.get() },
            { fd, _, _ -> fd.close(); stop.set(true); stage }, { _, _, _ -> error("must not infer") })
        assertEquals(EngineInferenceWork.Outcome.Cancelled, outcome)
        assertEquals(1, input.closes); assertEquals(1, stage.closes)
    }
    @Test fun callerDeathDuringCleanupDiscardsReturnedAnswer() {
        val input = Resource(); val stop = AtomicBoolean(false); val stage = Resource { stop.set(true) }
        val outcome = EngineInferenceWork.executeWith(input, request(), BooleanSupplier { stop.get() },
            { fd, _, _ -> fd.close(); stage }, { _, _, _ -> "discard" })
        assertEquals(EngineInferenceWork.Outcome.Cancelled, outcome)
        assertEquals(1, input.closes); assertEquals(1, stage.closes)
    }
    @Test fun exceptionsAndOversizeNeverBecomeAnswer() {
        val first = Resource(); val second = Resource(); val stage = Resource()
        val failure = EngineInferenceWork.executeWith<Resource, Resource>(first, request(), running,
            { fd, _, _ -> fd.close(); throw IOException("fixture stage failure") }, { _, _, _ -> error("must not infer") })
        assertEquals(EngineInferenceWork.Outcome.Failed, failure); assertEquals(1, first.closes)
        val oversized = EngineInferenceWork.executeWith(second, request(), running,
            { fd, _, _ -> fd.close(); stage }, { _, _, _ -> "x".repeat(4097) })
        assertEquals(EngineInferenceWork.Outcome.Failed, oversized)
        assertEquals(1, second.closes); assertEquals(1, stage.closes)
    }
}
