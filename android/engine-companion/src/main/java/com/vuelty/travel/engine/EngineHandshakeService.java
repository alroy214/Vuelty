package com.vuelty.travel.engine;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;

/** Preview-only handshake service. No model access or inference in this stage. */
public final class EngineHandshakeService extends Service {
    private final IVueltyEngine.Stub binder = new IVueltyEngine.Stub() {
        @Override public int getProtocolVersion() {
            enforceTrustedCaller();
            return EngineCallerPolicy.PROTOCOL_VERSION;
        }
    };

    @Override public IBinder onBind(Intent intent) { return binder; }

    private void enforceTrustedCaller() {
        if (checkCallingPermission(EngineCallerPolicy.BIND_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Engine caller not trusted");
        }
        final int callingUid = Binder.getCallingUid();
        PackageManager pm = getPackageManager();
        try {
            String[] names = pm.getPackagesForUid(callingUid);
            if (pm.getApplicationInfo(EngineCallerPolicy.BASE_PACKAGE, 0).uid != callingUid
                    || names == null
                    || !EngineCallerPolicy.allowsCaller(new HashSet<>(Arrays.asList(names)),
                       signerDigest(pm, EngineCallerPolicy.BASE_PACKAGE), signerDigest(pm, getPackageName()))) {
                throw new SecurityException("Engine caller not trusted");
            }
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException ex) {
            throw new SecurityException("Engine caller not trusted");
        }
    }

    @SuppressWarnings("deprecation")
    private static byte[] signerDigest(PackageManager pm, String packageName)
            throws PackageManager.NameNotFoundException, NoSuchAlgorithmException {
        Signature[] current;
        if (Build.VERSION.SDK_INT >= 28) {
            PackageInfo info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
            current = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        } else {
            current = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures;
        }
        if (current == null || current.length != 1) return null;
        return MessageDigest.getInstance("SHA-256").digest(current[0].toByteArray());
    }
}
