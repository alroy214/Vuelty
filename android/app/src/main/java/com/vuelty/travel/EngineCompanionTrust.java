package com.vuelty.travel;

import java.util.Set;
import java.util.HashSet;
import java.util.Collections;

/** Exact official Preview engine provenance and pure preflight; no I/O or installation. */
final class EngineCompanionTrust {
    static final String BASE_PACKAGE = "com.vuelty.travel.preview";
    static final String ENGINE_PACKAGE = "com.vuelty.travel.engine.preview";
    static final String ENGINE_SERVICE = "com.vuelty.travel.engine.EngineHandshakeService";
    static final String ENGINE_PERMISSION = ENGINE_PACKAGE + ".permission.BIND_ENGINE";
    // Existing official Preview certificate pin: scripts/vuelty_signed_ai_acceptance.py.
    static final String OFFICIAL_SIGNER = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa";

    private EngineCompanionTrust() {}

    enum Availability { NOT_RELEASED, UNTRUSTED_BASE, NOT_INSTALLED, UNTRUSTED_ENGINE, HANDSHAKE_ELIGIBLE }

    /** Signed engine-preview-2, protected run 51800572103; public immutable release receipt. */
    static ReleasePin reviewedRelease(String applicationId, boolean debug, boolean embeddedRuntime) {
        if (!BASE_PACKAGE.equals(applicationId) || debug || embeddedRuntime) return null;
        return new ReleasePin(2, "0.2.0-runtime-preview",
                "6d9ff37458567fe6af7ea4aeb173e6edaef821f66ab69591833250b39079e6b3");
    }
    static boolean supportsAbi(String[] abis) {
        if (abis == null) return false;
        for (String abi : abis) if ("arm64-v8a".equals(abi) || "x86_64".equals(abi)) return true;
        return false;
    }
    static ReleasePin officialRelease() {
        return reviewedRelease(BuildConfig.APPLICATION_ID, BuildConfig.DEBUG, BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE);
    }

    /** Input must come from a separately reviewed immutable official release record, not user links or feed claims. */
    static final class ReleasePin {
        final long versionCode;
        final String versionName;
        final String apkSha256;
        ReleasePin(long code, String name, String digest) {
            if (code <= 0 || name == null || name.isEmpty() || name.length() > 80 || !validDigest(digest)) {
                throw new IllegalArgumentException("Invalid engine release record");
            }
            this.versionCode = code;
            this.versionName = name;
            this.apkSha256 = digest;
        }
    }

    /** Future Android adapter obtains these values from PackageManager/current signers and hashing exact APK bytes. */
    static final class ApkEvidence {
        final String packageName;
        final long versionCode;
        final String versionName;
        final String apkSha256;
        final Set<String> currentSigners;
        final boolean debuggable;
        final boolean singleApk;
        ApkEvidence(String packageName, long versionCode, String versionName, String apkSha256,
                Set<String> currentSigners, boolean debuggable, boolean singleApk) {
            this.packageName = packageName;
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkSha256 = apkSha256;
            this.currentSigners = currentSigners == null ? Collections.emptySet() : Collections.unmodifiableSet(new HashSet<>(currentSigners));
            this.debuggable = debuggable;
            this.singleApk = singleApk;
        }
    }

    static final class ServiceEvidence {
        final String packageName, className, permission;
        final boolean exported, enabled;
        ServiceEvidence(String packageName, String className, String permission, boolean exported, boolean enabled) {
            this.packageName = packageName;
            this.className = className;
            this.permission = permission;
            this.exported = exported;
            this.enabled = enabled;
        }
    }

    private static boolean validDigest(String digest) { return digest != null && digest.matches("[a-f0-9]{64}"); }
    private static boolean officialSigner(Set<String> signers) {
        return signers != null && signers.size() == 1 && signers.contains(OFFICIAL_SIGNER);
    }
    static boolean officialBase(String packageName, Set<String> currentSigners) {
        return BASE_PACKAGE.equals(packageName) && officialSigner(currentSigners);
    }
    private static boolean matchesEngine(ReleasePin pin, ApkEvidence apk) {
        return pin != null && apk != null && ENGINE_PACKAGE.equals(apk.packageName)
            && officialSigner(apk.currentSigners) && !apk.debuggable && apk.singleApk
            && pin.versionCode == apk.versionCode && pin.versionName.equals(apk.versionName)
            && pin.apkSha256.equals(apk.apkSha256);
    }
    /** Consent is required for staging and for Android's installation prompt; this only checks evidence. */
    static boolean mayOfferInstaller(boolean explicitUserAction, String basePackage, Set<String> baseSigners,
            ReleasePin pin, ApkEvidence verifiedArchive) {
        return explicitUserAction && officialBase(basePackage, baseSigners) && matchesEngine(pin, verifiedArchive);
    }
    /** A positive result permits only an explicit handshake, not inference, download, or automatic binding. */
    static Availability availability(String basePackage, Set<String> baseSigners, ReleasePin pin,
            ApkEvidence installedEngine, ServiceEvidence service) {
        if (!officialBase(basePackage, baseSigners)) return Availability.UNTRUSTED_BASE;
        if (pin == null) return Availability.NOT_RELEASED;
        if (installedEngine == null) return Availability.NOT_INSTALLED;
        if (!matchesEngine(pin, installedEngine) || service == null || !ENGINE_PACKAGE.equals(service.packageName)
                || !ENGINE_SERVICE.equals(service.className) || !ENGINE_PERMISSION.equals(service.permission)
                || !service.exported || !service.enabled) return Availability.UNTRUSTED_ENGINE;
        return Availability.HANDSHAKE_ELIGIBLE;
    }
}
