package com.vuelty.travel.engine

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic lifecycle only: never feeds test bytes into LiteRT or downloads model weights. */
class EngineInternalLiteRtAdapterTest {
    @get:Rule val folder = TemporaryFolder()
    private fun stage(): EngineModelTemporaryStage.Lease {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        val spec = EngineModelContract.Spec("synthetic-fixture", bytes.size.toLong(), digest)
        return EngineModelTemporaryStage.stageVerified(folder.root, spec, { buffer, count, offset ->
            val n = minOf(count, bytes.size - offset.toInt())
            if (n > 0) bytes.copyInto(buffer, 0, offset.toInt(), offset.toInt() + n)
            n
        }, BooleanSupplier { false })
    }
    @Test fun exactSnapshotLivesUntilGenerationReturns() {
        val lease = stage(); val file = lease.modelFile()
        val answer = EngineInternalLiteRtAdapter.inferWith(lease, "  Kyoto?  ", BooleanSupplier { false }) { input, prompt, stop ->
            assertEquals(file, input); assertEquals("Kyoto?", prompt); assertFalse(stop.asBoolean)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), input.readBytes())
            "  Answer  "
        }
        assertEquals("Answer", answer); assertFalse(file.exists())
    }
    @Test fun invalidPromptNeverStartsAndDeletesSnapshot() {
        val lease = stage(); val file = lease.modelFile()
        assertThrows(IllegalArgumentException::class.java) {
            EngineInternalLiteRtAdapter.inferWith(lease, "x".repeat(601), BooleanSupplier { false }) { _, _, _ ->
                fail("must not generate"); ""
            }
        }
        assertFalse(file.exists())
    }
    @Test fun preCancelledNeverStartsAndDeletesSnapshot() {
        val lease = stage(); val file = lease.modelFile()
        assertThrows(CancellationException::class.java) {
            EngineInternalLiteRtAdapter.inferWith(lease, "Kyoto?", BooleanSupplier { true }) { _, _, _ ->
                fail("must not generate"); ""
            }
        }
        assertFalse(file.exists())
    }
    @Test fun lateCancellationDoesNotReturnAnswer() {
        val lease = stage(); val file = lease.modelFile(); val cancelled = AtomicBoolean(false)
        assertThrows(CancellationException::class.java) {
            EngineInternalLiteRtAdapter.inferWith(lease, "Kyoto?", BooleanSupplier { cancelled.get() }) { _, _, stop ->
                cancelled.set(true); assertTrue(stop.asBoolean); "discard this answer"
            }
        }
        assertFalse(file.exists())
    }
    @Test fun generationErrorStillDeletesSnapshotAndReleasesLease() {
        val lease = stage(); val file = lease.modelFile()
        assertThrows(IOException::class.java) {
            EngineInternalLiteRtAdapter.inferWith(lease, "Kyoto?", BooleanSupplier { false }) { _, _, _ ->
                throw IOException("synthetic failure")
            }
        }
        assertFalse(file.exists()); stage().close()
    }
    @Test fun oversizedAnswerIsRejectedAndSnapshotDeleted() {
        val lease = stage(); val file = lease.modelFile()
        assertThrows(IOException::class.java) {
            EngineInternalLiteRtAdapter.inferWith(lease, "Kyoto?", BooleanSupplier { false }) { _, _, _ -> "x".repeat(4097) }
        }
        assertFalse(file.exists())
    }
}
