package com.vuelty.travel.engine;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

/** Internal pinned descriptor and bounded streaming verification; no filesystem paths. */
final class EngineModelContract {
    static final long MAX_BYTES = 584_417_280L;
    static final int BUFFER_BYTES = 64 * 1024;
    static final Spec QWEN = new Spec("qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm", 347_251_840L,
            "2df6821ec12702dafd33915e7a1a1adc7c4b053f3672fd9555dfaf3a114c4139");
    static final Spec GEMMA = new Spec("gemma3-1b-it-int4.litertlm", 584_417_280L,
            "1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be");

    private EngineModelContract() {}

    static final class Spec {
        final String id;
        final long bytes;
        final String sha256;
        Spec(String id, long bytes, String sha256) {
            if (id == null || bytes <= 0 || bytes > MAX_BYTES || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid model specification");
            }
            this.id = id;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    /** Caller declaration is never authority; only the two built-in release pins are accepted. */
    static Spec resolve(String id, long bytes, String sha256) {
        if (matches(QWEN, id, bytes, sha256)) return QWEN;
        if (matches(GEMMA, id, bytes, sha256)) return GEMMA;
        return null;
    }

    private static boolean matches(Spec spec, String id, long bytes, String sha256) {
        return spec.id.equals(id) && spec.bytes == bytes && spec.sha256.equals(sha256);
    }

    interface PositionalReader {
        /** Reads up to count at offset; returns zero for EOF. Does not mutate a shared cursor. */
        int read(byte[] buffer, int count, long offset) throws IOException;
    }

    /** Internal testable core. No input beyond the expected byte bound plus a one-byte EOF check. */
    static boolean verifyBytes(Spec spec, PositionalReader reader, BooleanSupplier cancelled) throws IOException {
        if (spec == null || reader == null || cancelled == null || cancelled.getAsBoolean()) return false;
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IOException("SHA-256 unavailable", ex); }
        byte[] buffer = new byte[BUFFER_BYTES];
        long offset = 0;
        while (offset < spec.bytes) {
            if (cancelled.getAsBoolean()) return false;
            int wanted = (int) Math.min(buffer.length, spec.bytes - offset);
            int n = reader.read(buffer, wanted, offset);
            if (n <= 0 || n > wanted) return false;
            digest.update(buffer, 0, n);
            offset += n;
        }
        if (cancelled.getAsBoolean() || reader.read(buffer, 1, offset) != 0 || cancelled.getAsBoolean()) return false;
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) Integer.parseInt(spec.sha256.substring(i * 2, i * 2 + 2), 16);
        }
        return MessageDigest.isEqual(expected, digest.digest());
    }
}
