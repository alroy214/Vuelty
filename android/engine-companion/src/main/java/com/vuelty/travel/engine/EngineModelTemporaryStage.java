package com.vuelty.travel.engine;

import android.content.Context;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Internal, staging-only preparation for the path-only LiteRT-LM 0.16.1 API. Not wired to Binder. */
final class EngineModelTemporaryStage {
    private static final String DIRECTORY = "vuelty-engine-model-staging-v1";
    private static final String PREFIX = "vuelty-model-";
    private static final String SUFFIX = ".litertlm";
    private static final long RESERVE_BYTES = 16L * 1024 * 1024;
    private static boolean active;
    private EngineModelTemporaryStage() {}

    /** Owned private snapshot; close deletes it. Never pass this path outside the engine process. */
    static final class Lease implements Closeable {
        private final File snapshot;
        private boolean closed;
        private Lease(File snapshot) { this.snapshot = snapshot; }
        synchronized File modelFile() {
            if (closed) throw new IllegalStateException("Closed model lease");
            return snapshot;
        }
        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            try { deleteExact(snapshot); }
            finally { release(); }
        }
    }

    /** Service may call this only at startup before dispatch; no current staging lease is touched. */
    static void cleanupOnServiceStart(Context engineContext) throws IOException {
        File dir = stagingDirectory(engineContext);
        synchronized (EngineModelTemporaryStage.class) {
            if (!active) cleanupOwnedFiles(dir);
        }
    }

    /** Consumes owned FD on every path. Caller must authenticate Binder identity before dispatch. */
    static Lease stageAndClose(Context engineContext, ParcelFileDescriptor descriptor, String modelId,
            long declaredBytes, String declaredSha256, BooleanSupplier cancelled) throws IOException {
        if (descriptor == null) throw new IOException("Model descriptor absent");
        Lease staged = null;
        boolean complete = false;
        try {
        try (ParcelFileDescriptor owned = descriptor) {
            if (Build.VERSION.SDK_INT < 30) throw new IOException("Model staging requires API 30");
            EngineModelContract.Spec spec = EngineModelContract.resolve(modelId, declaredBytes, declaredSha256);
            if (spec == null || cancelled == null || cancelled.getAsBoolean()) throw new IOException("Model selection unavailable");
            FileDescriptor fd = owned.getFileDescriptor();
            if (!fd.valid() || (Os.fcntlInt(fd, OsConstants.F_GETFL, 0) & OsConstants.O_ACCMODE) != OsConstants.O_RDONLY)
                throw new IOException("Read-only descriptor required");
            StructStat before = Os.fstat(fd);
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size != spec.bytes) throw new IOException("Model size mismatch");
            staged = stageVerified(stagingDirectory(engineContext), spec, (buffer,count,offset) -> {
                try { return Os.pread(fd,buffer,0,count,offset); }
                catch (ErrnoException ex) { throw new IOException("Model descriptor read failed",ex); }
            },cancelled);
            StructStat after = Os.fstat(fd);
            if (cancelled.getAsBoolean() || !OsConstants.S_ISREG(after.st_mode) || after.st_size != before.st_size
                    || after.st_dev != before.st_dev || after.st_ino != before.st_ino
                    || after.st_mtime != before.st_mtime || after.st_ctime != before.st_ctime)
                throw new IOException("Model descriptor changed during staging");
            // The verified private snapshot survives only for this lease, never the app-owned original.
        }
        complete = true;
        } catch (ErrnoException ex) { throw new IOException("Model descriptor verification failed",ex); }
        finally { if (!complete && staged != null) staged.close(); }
        return staged;
    }

    private static File stagingDirectory(Context engineContext) throws IOException {
        if (engineContext == null || !EngineCallerPolicy.ENGINE_PACKAGE.equals(engineContext.getPackageName()))
            throw new IOException("Engine private cache required");
        File cache = engineContext.getCacheDir().getCanonicalFile();
        File dir = new File(cache,DIRECTORY);
        if ((!dir.isDirectory() && !dir.mkdir()) || !dir.equals(dir.getCanonicalFile()))
            throw new IOException("Engine staging directory unavailable");
        return dir;
    }

    /** Package-private pure core: service supplies private dir, never a caller-supplied path. */
    static Lease stageVerified(File privateDirectory, EngineModelContract.Spec spec,
            EngineModelContract.PositionalReader reader, BooleanSupplier cancelled) throws IOException {
        if (privateDirectory == null || spec == null || reader == null || cancelled == null || cancelled.getAsBoolean())
            throw new IOException("Model staging unavailable");
        File dir = privateDirectory.getCanonicalFile();
        if (!dir.isDirectory() || !dir.equals(privateDirectory.getAbsoluteFile())) throw new IOException("Private staging directory required");
        synchronized (EngineModelTemporaryStage.class) {
            if (active) throw new IOException("Model staging busy");
            cleanupOwnedFiles(dir); // Previous crash recovery before any current lease.
            if (dir.getUsableSpace() < spec.bytes + RESERVE_BYTES) throw new IOException("Insufficient temporary space");
            active = true;
        }
        File target = null;
        boolean checked = false;
        try {
            target = File.createTempFile(PREFIX,SUFFIX,dir);
            try (FileOutputStream out = new FileOutputStream(target)) {
                boolean exact = EngineModelContract.verifyBytes(spec,(buffer,count,offset) -> {
                    int n = reader.read(buffer,count,offset);
                    // The one-byte EOF probe is never written to the staged file.
                    if (offset < spec.bytes && n > 0 && n <= count) out.write(buffer,0,n);
                    return n;
                },cancelled);
                if (!exact || cancelled.getAsBoolean()) throw new IOException("Model digest/size mismatch or cancelled");
                out.flush(); out.getFD().sync();
            }
            if (cancelled.getAsBoolean() || target.length() != spec.bytes || !target.setReadOnly())
                throw new IOException("Verified snapshot unavailable");
            checked = true;
            return new Lease(target);
        } finally {
            if (!checked) {
                try { if (target != null) deleteExact(target); }
                finally { release(); }
            }
        }
    }
    private static synchronized void release() { active = false; }

    /** Only exact engine-generated files in the dedicated directory; never recurse or follow symlinks. */
    private static void cleanupOwnedFiles(File dir) throws IOException {
        File[] entries = dir.listFiles();
        if (entries == null) throw new IOException("Cannot inspect engine staging directory");
        for (File entry : entries) {
            String name = entry.getName();
            if (name.matches("vuelty-model-[A-Za-z0-9_-]+[.]litertlm") && entry.isFile()
                    && entry.equals(entry.getCanonicalFile())) deleteExact(entry);
        }
    }
    private static void deleteExact(File file) throws IOException {
        if (file.exists() && !file.delete()) throw new IOException("Temporary model cleanup failed");
    }
}
