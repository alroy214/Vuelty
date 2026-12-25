package com.vuelty.travel.engine;

import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Internal intake rehearsal. Not exposed on AIDL, never invokes LiteRT or accepts a path. */
final class EngineModelFdVerifier {
    private EngineModelFdVerifier() {}

    /**
     * Consumes and closes the owned descriptor on every result. A future Binder entry must
     * enforce trusted caller identity before dispatch to a bounded worker (one request at a time).
     * A true result attests only the bytes read here; a read-only descriptor does not make
     * its underlying inode immutable. It must not authorize a later native model load.
     */
    static boolean verifyAndClose(ParcelFileDescriptor descriptor, String modelId, long declaredBytes,
            String declaredSha256, BooleanSupplier cancelled) {
        if (descriptor == null) return false;
        try (ParcelFileDescriptor owned = descriptor) {
            // Public fcntlInt/F_GETFL access-mode verification is available from API 30.
            // On earlier APIs fail closed rather than skip the O_RDONLY check.
            if (Build.VERSION.SDK_INT < 30) return false;
            EngineModelContract.Spec spec = EngineModelContract.resolve(modelId, declaredBytes, declaredSha256);
            if (spec == null || cancelled == null || cancelled.getAsBoolean()) return false;
            FileDescriptor fd = owned.getFileDescriptor();
            if (!fd.valid()) return false;
            int flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0);
            if ((flags & OsConstants.O_ACCMODE) != OsConstants.O_RDONLY) return false;
            StructStat before = Os.fstat(fd);
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size != spec.bytes) return false;
            boolean matches = EngineModelContract.verifyBytes(spec, (buffer, count, offset) -> {
                try { return Os.pread(fd, buffer, 0, count, offset); }
                catch (ErrnoException ex) { throw new IOException("Model descriptor read failed", ex); }
            }, cancelled);
            if (!matches || cancelled.getAsBoolean()) return false;
            StructStat after = Os.fstat(fd);
            return OsConstants.S_ISREG(after.st_mode) && after.st_size == before.st_size
                    && after.st_dev == before.st_dev && after.st_ino == before.st_ino
                    && after.st_mtime == before.st_mtime && after.st_ctime == before.st_ctime;
        } catch (ErrnoException | IOException ex) {
            return false;
        }
    }
}
