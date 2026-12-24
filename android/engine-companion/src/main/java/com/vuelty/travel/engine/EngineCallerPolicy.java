package com.vuelty.travel.engine;

import java.security.MessageDigest;
import java.util.Set;

/** Fail-closed identity policy for the independent Preview engine handshake. */
public final class EngineCallerPolicy {
    public static final String BASE_PACKAGE = "com.vuelty.travel.preview";
    public static final String ENGINE_PACKAGE = "com.vuelty.travel.engine.preview";
    public static final String BIND_PERMISSION = ENGINE_PACKAGE + ".permission.BIND_ENGINE";
    public static final int PROTOCOL_VERSION = 1;
    // Public official Preview cert pin, independently used by scripts/vuelty_signed_ai_acceptance.py and #275.
    static final String OFFICIAL_SIGNER = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa";

    private EngineCallerPolicy() {}

    static byte[] pinnedSigner() {
        byte[] value = new byte[32];
        for (int i = 0; i < value.length; i++) {
            value[i] = (byte) Integer.parseInt(OFFICIAL_SIGNER.substring(i * 2, i * 2 + 2), 16);
        }
        return value;
    }

    /** Only exact package UID and a single CURRENT official signer on both ends. */
    public static boolean allowsCaller(Set<String> uidPackages,
            byte[] callerCurrentSignerSha256, byte[] engineCurrentSignerSha256) {
        if (uidPackages == null || uidPackages.size() != 1 || !uidPackages.contains(BASE_PACKAGE)
                || callerCurrentSignerSha256 == null || callerCurrentSignerSha256.length != 32
                || engineCurrentSignerSha256 == null || engineCurrentSignerSha256.length != 32) return false;
        byte[] official = pinnedSigner();
        return MessageDigest.isEqual(official, callerCurrentSignerSha256)
                && MessageDigest.isEqual(official, engineCurrentSignerSha256);
    }
}
