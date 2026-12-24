package com.vuelty.travel;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Looper;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;

/** Android evidence adapter. No network, install, bind, prompts, model files or application wiring. */
final class EngineCompanionPackageEvidence {
    private static final long MAX_ENGINE_APK = 128L * 1024 * 1024;
    private EngineCompanionPackageEvidence() {}

    /** Worker-only: hashes the exact installed APK, not a caller-supplied location or feed claim. */
    static EngineCompanionTrust.Availability availability(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 30 || Looper.myLooper() == Looper.getMainLooper())
            return EngineCompanionTrust.Availability.UNTRUSTED_BASE;
        PackageManager pm = context.getPackageManager();
        try {
            PackageInfo base = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (base.applicationInfo == null || !EngineCompanionTrust.officialBase(base.packageName, signers(base))
                    || (base.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                    || !exclusiveUid(pm, base.applicationInfo.uid, base.packageName))
                return EngineCompanionTrust.Availability.UNTRUSTED_BASE;
            // Release record must be immutable source pin; draft artifacts do not enable any package access.
            EngineCompanionTrust.ReleasePin pin = EngineCompanionTrust.officialRelease();
            if (pin == null) return EngineCompanionTrust.Availability.NOT_RELEASED;
            PackageInfo engine = pm.getPackageInfo(EngineCompanionTrust.ENGINE_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
            ApplicationInfo app = engine.applicationInfo;
            if (app == null || !exclusiveUid(pm, app.uid, EngineCompanionTrust.ENGINE_PACKAGE)
                    || (app.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0 || !app.enabled
                    || (app.splitSourceDirs != null && app.splitSourceDirs.length != 0))
                return EngineCompanionTrust.Availability.UNTRUSTED_ENGINE;
            ServiceInfo service = pm.getServiceInfo(component(), 0);
            PermissionInfo permission = pm.getPermissionInfo(EngineCompanionTrust.ENGINE_PERMISSION, 0);
            if (!EngineCompanionTrust.ENGINE_PACKAGE.equals(permission.packageName)
                    || permission.getProtection() != PermissionInfo.PROTECTION_SIGNATURE
                    || pm.checkPermission(EngineCompanionTrust.ENGINE_PERMISSION, base.packageName) != PackageManager.PERMISSION_GRANTED
                    || service.applicationInfo == null || service.applicationInfo.uid != app.uid)
                return EngineCompanionTrust.Availability.UNTRUSTED_ENGINE;
            EngineCompanionTrust.ApkEvidence apk = new EngineCompanionTrust.ApkEvidence(engine.packageName,
                    engine.getLongVersionCode(), engine.versionName, digestInstalledApk(app.sourceDir), signers(engine), false, true);
            EngineCompanionTrust.ServiceEvidence svc = new EngineCompanionTrust.ServiceEvidence(service.packageName,
                    service.name, service.permission, service.exported, service.enabled);
            return EngineCompanionTrust.availability(base.packageName, signers(base), pin, apk, svc);
        } catch (PackageManager.NameNotFoundException | IOException | NoSuchAlgorithmException | RuntimeException e) {
            // Visibility, permission lookup and missing APK are not verified non-installation.
            return EngineCompanionTrust.Availability.UNTRUSTED_ENGINE;
        }
    }

    static ComponentName component() {
        return new ComponentName(EngineCompanionTrust.ENGINE_PACKAGE, EngineCompanionTrust.ENGINE_SERVICE);
    }

    /** Capture Binder.getCallingUid() in the actual callback; use this only on a worker. */
    static boolean verifiedCallbackUid(Context context, int callingUid) {
        if (availability(context) != EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE) return false;
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo engine = pm.getPackageInfo(EngineCompanionTrust.ENGINE_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
            return engine.applicationInfo != null && engine.applicationInfo.uid == callingUid
                    && exclusiveUid(pm, callingUid, EngineCompanionTrust.ENGINE_PACKAGE)
                    && signers(engine).size() == 1 && signers(engine).contains(EngineCompanionTrust.OFFICIAL_SIGNER);
        } catch (PackageManager.NameNotFoundException | RuntimeException | NoSuchAlgorithmException e) { return false; }
    }

    private static boolean exclusiveUid(PackageManager pm, int uid, String expected) {
        String[] packages = pm.getPackagesForUid(uid);
        return uid >= 0 && packages != null && packages.length == 1 && expected.equals(packages[0]);
    }
    @android.annotation.TargetApi(28)
    private static Set<String> signers(PackageInfo info) throws NoSuchAlgorithmException {
        Set<String> result = new HashSet<>();
        if (info.signingInfo == null) return result;
        Signature[] current = info.signingInfo.getApkContentsSigners();
        if (current == null || current.length != 1) return result;
        result.add(hex(MessageDigest.getInstance("SHA-256").digest(current[0].toByteArray())));
        return result;
    }
    private static String digestInstalledApk(String path) throws IOException, NoSuchAlgorithmException {
        if (path == null) throw new IOException("Missing installed APK");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (FileInputStream input = new FileInputStream(path)) {
            byte[] chunk = new byte[64 * 1024]; int n;
            while ((n = input.read(chunk)) != -1) {
                count += n;
                if (count > MAX_ENGINE_APK) throw new IOException("Unexpected APK size");
                digest.update(chunk, 0, n);
            }
        }
        if (count <= 0) throw new IOException("Empty APK");
        return hex(digest.digest());
    }
    private static String hex(byte[] bytes) {
        char[] result = new char[bytes.length * 2]; String digits = "0123456789abcdef";
        for (int i=0; i<bytes.length; i++) { int v = bytes[i] & 255;
            result[i*2] = digits.charAt(v >>> 4); result[i*2+1] = digits.charAt(v & 15); }
        return new String(result);
    }
}
