package com.vuelty.travel;

import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.UUID;

/** Preview-only read grant for a qualified engine. No download, automatic launch or signing. */
public final class EngineCompanionInstallProvider extends ContentProvider {
    private static final String AUTHORITY = "com.vuelty.travel.preview.engine.install";
    private static final String MIME = "application/vnd.android.package-archive";
    static final long LEASE_MS = 5 * 60_000L;
    private static volatile Lease active;

    static final class Lease {
        final EngineCompanionDistribution.Record record;
        final long issued;
        final String uri;
        Lease(EngineCompanionDistribution.Record record, String token, long issued) {
            if (record == null || token == null || !token.matches("[0-9a-f]{32}") || issued < 0)
                throw new IllegalArgumentException("Invalid installer lease");
            this.record = record;
            this.issued = issued;
            uri = "content://" + AUTHORITY + "/v1/" + token + "/" + record.assetName;
        }
        boolean accepts(String request, long now, EngineCompanionDistribution.Record current,
                EngineCompanionTrust.ReleasePin pin) {
            return now >= issued && now - issued <= LEASE_MS && uri.equals(request)
                && EngineCompanionDistribution.samePin(record, pin)
                && EngineCompanionDistribution.samePin(current, pin)
                && record.bytes == current.bytes && record.sourceCommit.equals(current.sourceCommit);
        }
    }

    /** Called on a worker only after a new user click; caller may launch returned system intent on UI thread. */
    @android.annotation.TargetApi(30)
    static synchronized Intent prepare(Context context, boolean explicitInstallClick) {
        if (!explicitInstallClick || context == null || Build.VERSION.SDK_INT < 30
                || Looper.myLooper() == Looper.getMainLooper()) return null;
        active = null;
        EngineCompanionDistribution.Record record = EngineCompanionDistribution.officialRecord();
        EngineCompanionTrust.ReleasePin pin = EngineCompanionTrust.officialRelease();
        if (!EngineCompanionDistribution.samePin(record, pin)) return null;
        try {
            if (!"com.vuelty.travel.preview".equals(context.getPackageName())
                    || !context.getPackageManager().canRequestPackageInstalls()
                    || !EngineCompanionDistribution.verifyStaged(context, true)) return null;
            Lease lease = new Lease(record, UUID.randomUUID().toString().replace("-", ""), SystemClock.elapsedRealtime());
            Uri uri = Uri.parse(lease.uri);
            Intent result = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            result.setClipData(ClipData.newRawUri("Vuelty engine", uri));
            active = lease;
            return result;
        } catch (RuntimeException denied) { return null; }
    }

    private static Lease valid(Uri uri) {
        Lease now = active;
        return now != null && uri != null && now.accepts(uri.toString(), SystemClock.elapsedRealtime(),
                EngineCompanionDistribution.officialRecord(), EngineCompanionTrust.officialRelease()) ? now : null;
    }
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return valid(uri) == null ? null : MIME; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        Lease lease = valid(uri);
        if (lease == null || selection != null || args != null || sort != null) return null;
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        if (columns.length == 0 || columns.length > 2) return null;
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) values[i] = lease.record.assetName;
            else if (OpenableColumns.SIZE.equals(columns[i])) values[i] = lease.record.bytes;
            else return null;
        }
        MatrixCursor result = new MatrixCursor(columns, 1);
        result.addRow(values);
        return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }

    /** Android's URI grant is enforced by ContentProvider; only this exact lease can return a descriptor. */
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Lease lease = valid(uri);
        Context context = getContext();
        if (!"r".equals(mode) || lease == null || context == null || Build.VERSION.SDK_INT < 30
                || Looper.myLooper() == Looper.getMainLooper()) throw unavailable();
        long caller = Binder.clearCallingIdentity();
        FileDescriptor opened = null;
        try {
            if (!EngineCompanionDistribution.verifyStaged(context, true) || valid(uri) != lease) throw unavailable();
            File target = EngineCompanionDistribution.expectedStagedPath(context.getCacheDir(), lease.record);
            opened = Os.open(target.getAbsolutePath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW
                    | OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK, 0);
            StructStat before = Os.fstat(opened);
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size != lease.record.bytes) throw unavailable();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] chunk = new byte[64 * 1024];
            long offset = 0;
            while (offset < lease.record.bytes) {
                if (valid(uri) != lease) throw unavailable();
                int n = Os.pread(opened, chunk, 0, (int)Math.min(chunk.length, lease.record.bytes - offset), offset);
                if (n <= 0) throw unavailable();
                digest.update(chunk, 0, n);
                offset += n;
            }
            if (Os.pread(opened, chunk, 0, 1, offset) != 0
                    || !digestMatches(digest.digest(), lease.record.pin.apkSha256)
                    || !sameStat(before, Os.fstat(opened)) || !sameStat(before, Os.lstat(target.getAbsolutePath()))
                    || !target.equals(EngineCompanionDistribution.expectedStagedPath(context.getCacheDir(), lease.record))
                    || valid(uri) != lease) throw unavailable();
            // The returned FD is a duplicate of the exact descriptor that was hashed, not a reopened filename.
            return ParcelFileDescriptor.dup(opened);
        } catch (Exception denied) { throw unavailable(); }
        finally {
            if (opened != null) { try { Os.close(opened); } catch (Exception ignored) {} }
            Binder.restoreCallingIdentity(caller);
        }
    }
    static boolean digestMatches(byte[] digest, String expected) {
        if (digest == null || digest.length != 32 || expected == null || !expected.matches("[0-9a-f]{64}")) return false;
        byte[] pinned = new byte[32];
        for (int i = 0; i < pinned.length; i++) pinned[i] = (byte)Integer.parseInt(expected.substring(i*2, i*2+2), 16);
        return MessageDigest.isEqual(digest, pinned);
    }
    private static boolean sameStat(StructStat a, StructStat b) {
        return OsConstants.S_ISREG(b.st_mode) && a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_size == b.st_size
                && a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime;
    }
    private static FileNotFoundException unavailable() { return new FileNotFoundException("Verified engine unavailable"); }
}
