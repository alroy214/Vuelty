package com.vuelty.travel.engine;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class EngineModelContractTest {
    private static final String ABC_SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final EngineModelContract.Spec SYNTHETIC = new EngineModelContract.Spec("only-test", 3, ABC_SHA);

    private static EngineModelContract.PositionalReader reader(String value) {
        byte[] data = value.getBytes(StandardCharsets.US_ASCII);
        return (buffer, count, offset) -> {
            assertTrue(count <= EngineModelContract.BUFFER_BYTES);
            if (offset >= data.length) return 0;
            int n = Math.min(Math.min(count, 2), data.length - (int) offset);
            System.arraycopy(data, (int) offset, buffer, 0, n);
            return n;
        };
    }

    @Test public void onlyExactProductionPinsAccepted() {
        for (EngineModelContract.Spec spec : new EngineModelContract.Spec[]{EngineModelContract.QWEN, EngineModelContract.GEMMA}) {
            assertSame(spec, EngineModelContract.resolve(spec.id, spec.bytes, spec.sha256));
            assertNull(EngineModelContract.resolve("../" + spec.id, spec.bytes, spec.sha256));
            assertNull(EngineModelContract.resolve(spec.id, spec.bytes + 1, spec.sha256));
            assertNull(EngineModelContract.resolve(spec.id, spec.bytes, ABC_SHA));
        }
        assertNull(EngineModelContract.resolve(SYNTHETIC.id, SYNTHETIC.bytes, SYNTHETIC.sha256));
        assertNull(EngineModelContract.resolve(null, 3, null));
    }

    @Test public void validDigestWithPartialPositionalReads() throws IOException {
        assertTrue(EngineModelContract.verifyBytes(SYNTHETIC, reader("abc"), () -> false));
    }

    @Test public void rejectsTruncatedExtendedAndCorruptInput() throws IOException {
        for (String value : new String[]{"", "ab", "abcd", "abd"}) {
            assertFalse(value, EngineModelContract.verifyBytes(SYNTHETIC, reader(value), () -> false));
        }
    }

    @Test public void rejectsOutOfContractReadCountsAndCancellation() throws IOException {
        assertFalse(EngineModelContract.verifyBytes(SYNTHETIC, (buffer, count, offset) -> count + 1, () -> false));
        assertFalse(EngineModelContract.verifyBytes(SYNTHETIC, (buffer, count, offset) -> -1, () -> false));
        AtomicInteger reads = new AtomicInteger();
        assertFalse(EngineModelContract.verifyBytes(SYNTHETIC, (buffer, count, offset) -> {
            reads.incrementAndGet(); return reader("abc").read(buffer, count, offset);
        }, () -> reads.get() >= 1));
        assertEquals(1, reads.get());
    }

    @Test public void rejectsUnboundedDescriptorAndPropagatesIoFailure() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new EngineModelContract.Spec("bad", EngineModelContract.MAX_BYTES + 1, ABC_SHA));
        assertThrows(IOException.class, () -> EngineModelContract.verifyBytes(SYNTHETIC, (buffer, count, offset) -> { throw new IOException("fixture"); }, () -> false));
    }
}
