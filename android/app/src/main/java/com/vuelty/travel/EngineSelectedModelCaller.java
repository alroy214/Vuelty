package com.vuelty.travel;

import android.content.Context;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.ErrnoException;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** UI-independent, fixed-off caller for the existing app-private model location. No download or migration. */
final class EngineSelectedModelCaller {
    private EngineSelectedModelCaller() {}
    static final class Result {
        final EngineInferenceClientBinding.Status status;
        final String answer;
        Result(EngineInferenceClientBinding.Status status,String answer) { this.status=status; this.answer=answer; }
    }
    private static Result status(EngineInferenceClientBinding.Status status) { return new Result(status,""); }
    static boolean permitted(boolean policy, boolean explicitEngine, boolean explicitModel, boolean officialPin) {
        return policy && explicitEngine && explicitModel && officialPin;
    }
    static File selectedPath(File privateDirectory, EngineCompanionBinding.Model selected) throws IOException {
        if (privateDirectory == null || selected == null) throw new IOException("Missing model selection");
        File root = privateDirectory.getCanonicalFile();
        File directory = new File(root,"travel-assistant-models");
        File model = new File(directory,selected.id);
        if (Files.isSymbolicLink(directory.toPath()) || Files.isSymbolicLink(model.toPath())
                || !directory.equals(directory.getCanonicalFile()) || !model.equals(model.getCanonicalFile()))
            throw new IOException("Unexpected model location");
        return model;
    }
    /** Presence is size-only; caller still hashes bytes before any inference. */
    enum Presence { CHECKING, MISSING, SAVED, INVALID_REGULAR, UNSAFE;
        boolean canRemove() { return this == SAVED || this == INVALID_REGULAR; }
    }
    static Presence presence(File privateDirectory, EngineCompanionBinding.Model selected) {
        try {
            File path = selectedPath(privateDirectory,selected);
            BasicFileAttributes attrs = Files.readAttributes(path.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) return Presence.UNSAFE;
            return attrs.size() == selected.bytes ? Presence.SAVED : Presence.INVALID_REGULAR;
        } catch (NoSuchFileException e) { return Presence.MISSING; }
        catch (IOException | RuntimeException e) { return Presence.UNSAFE; }
    }
    /** Explicit user-confirmed removal of only the selected canonical regular slot. No download. */
    static void removeConfirmed(File privateDirectory,EngineCompanionBinding.Model selected,boolean confirmed) throws IOException {
        if (!confirmed || !presence(privateDirectory,selected).canRemove()) throw new IOException("Model removal unavailable");
        File path = selectedPath(privateDirectory,selected);
        if (!Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unexpected model file");
        Files.delete(path.toPath());
    }
    static Result ask(Context caller, boolean explicitEngine, boolean explicitModel,
            EngineCompanionBinding.Model selected, String prompt, CancellationSignal cancellation) {
        if (!permitted(EngineInferenceClientBinding.enabled(), explicitEngine, explicitModel,
                EngineCompanionTrust.officialRelease() != null) || Build.VERSION.SDK_INT < 30
                || caller == null || selected == null || cancellation == null
                || !EngineInferenceClientBinding.validPrompt(prompt) || Looper.myLooper() == Looper.getMainLooper())
            return status(EngineInferenceClientBinding.Status.UNAVAILABLE);
        if (cancellation.isCanceled()) return status(EngineInferenceClientBinding.Status.CANCELLED);
        Context context = caller.getApplicationContext();
        if (context == null || EngineCompanionPackageEvidence.availability(context)
                != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE)
            return status(EngineInferenceClientBinding.Status.UNAVAILABLE);
        // Exact pre-existing private model; never accept a caller path or URI in this operation.
        FileDescriptor opened = null;
        try {
            if (cancellation.isCanceled()) return status(EngineInferenceClientBinding.Status.CANCELLED);
            File model = selectedPath(context.getNoBackupFilesDir(),selected);
            opened = Os.open(model.getAbsolutePath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK,0);
            StructStat stat = Os.fstat(opened);
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != selected.bytes) return status(EngineInferenceClientBinding.Status.REJECTED);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] data = new byte[64*1024];
            long offset = 0;
            while (offset < selected.bytes) {
                if (cancellation.isCanceled()) return status(EngineInferenceClientBinding.Status.CANCELLED);
                int count = Os.pread(opened,data,0,(int)Math.min(data.length,selected.bytes-offset),offset);
                if (count <= 0) return status(EngineInferenceClientBinding.Status.REJECTED);
                digest.update(data,0,count); offset += count;
            }
            if (Os.pread(opened,data,0,1,offset) != 0 || !hex(digest.digest()).equals(selected.sha256))
                return status(EngineInferenceClientBinding.Status.REJECTED);
            StructStat after = Os.fstat(opened);
            if (!sameStat(stat,after)) return status(EngineInferenceClientBinding.Status.REJECTED);
            if (cancellation.isCanceled()) return status(EngineInferenceClientBinding.Status.CANCELLED);
            // Transfer the same verified open inode, not a re-opened path. Engine re-verifies its owned snapshot.
            try (ParcelFileDescriptor verified = ParcelFileDescriptor.dup(opened)) {
                EngineInferenceClientBinding.Result result = EngineInferenceClientBinding.infer(context,true,selected,prompt,verified,cancellation);
                return cancellation.isCanceled() ? status(EngineInferenceClientBinding.Status.CANCELLED) : new Result(result.status,result.answer);
            }
        } catch (ErrnoException | IOException | NoSuchAlgorithmException | RuntimeException e) {
            return status(cancellation.isCanceled()?EngineInferenceClientBinding.Status.CANCELLED:EngineInferenceClientBinding.Status.REJECTED);
        } finally {
            if (opened != null) { try { Os.close(opened); } catch (ErrnoException ignored) {} }
        }
    }
    private static boolean sameStat(StructStat a,StructStat b) {
        return OsConstants.S_ISREG(b.st_mode) && a.st_dev==b.st_dev && a.st_ino==b.st_ino && a.st_size==b.st_size
                && a.st_mtime==b.st_mtime && a.st_ctime==b.st_ctime;
    }
    private static String hex(byte[] bytes) {
        char[] result = new char[bytes.length*2]; String chars="0123456789abcdef";
        for (int i=0;i<bytes.length;i++) { int b=bytes[i]&255; result[i*2]=chars.charAt(b>>>4); result[i*2+1]=chars.charAt(b&15); }
        return new String(result);
    }
}
