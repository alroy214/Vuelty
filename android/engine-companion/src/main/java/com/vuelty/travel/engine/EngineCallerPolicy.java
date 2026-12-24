package com.vuelty.travel.engine;

import java.security.MessageDigest;
import java.util.Set;

/** Fail-closed identity policy for the independent Preview engine handshake. */
public final class EngineCallerPolicy {
    public static final String BASE_PACKAGE = "com.vuelty.travel.preview";
    public static final String ENGINE_PACKAGE = "com.vuelty.travel.engine.preview";
    public static final String BIND_PERMISSION = ENGINE_PACKAGE + ".permission.BIND_ENGINE";
    public static final int PROTOCOL_VERSION = 1;

    private EngineCallerPolicy() {}

    /**
     * Only the expected package may own the Binder calling UID. Each digest must
     * represent exactly one CURRENT signer, not signing-history certificates.
     * An Android adapter must resolve the caller UID and both identities via
     * PackageManager for every transaction; never trust data supplied by the caller.
     * A separately reviewed release must pin the official distribution signer too.
     */
    public static boolean allowsCaller(Set<String> uidPackages,
            byte[] callerCurrentSignerSha256, byte[] engineCurrentSignerSha256) {
        return uidPackages != null && uidPackages.size() == 1
                && uidPackages.contains(BASE_PACKAGE)
                && callerCurrentSignerSha256 != null && callerCurrentSignerSha256.length == 32
                && engineCurrentSignerSha256 != null && engineCurrentSignerSha256.length == 32
                && MessageDigest.isEqual(callerCurrentSignerSha256, engineCurrentSignerSha256);
    }
}
