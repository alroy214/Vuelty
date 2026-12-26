package com.vuelty.travel;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Looper;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Set;

/** Standalone engine distribution qualification only. No network, install, signing or publication. */
final class EngineCompanionDistribution {
    static final String STAGING_DIR = "verified-engine-components";
    private static final long MAX_APK_BYTES = 128L * 1024 * 1024;
    private static final String ASSET_ORIGIN = "https://github.com/alroy214/Vuelty/releases/download/";
    private EngineCompanionDistribution() {}

    /** Immutable release record, sourced from separately authorized signed package provenance, never a feed claim. */
    static final class Record {
        final EngineCompanionTrust.ReleasePin pin;
        final long bytes;
        final String sourceCommit, tag, assetName;
        Record(EngineCompanionTrust.ReleasePin pin,long bytes,String exactSourceCommit) {
            if (pin == null || pin.versionCode > 999_999_999L || bytes <= 0 || bytes > MAX_APK_BYTES
                    || exactSourceCommit == null || !exactSourceCommit.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("Invalid engine distribution record");
            this.pin=pin; this.bytes=bytes; this.sourceCommit=exactSourceCommit;
            tag="engine-preview-"+pin.versionCode;
            assetName="vuelty-engine-preview-"+pin.versionCode+".apk";
        }
        URI assetUri() { return URI.create(ASSET_ORIGIN+tag+"/"+assetName); }
        boolean acceptsAsset(String asset) { return asset != null && assetUri().toASCIIString().equals(asset); }
    }
    /** Public engine-preview-2 receipt; verified manifest SHA256 6c96fc979adbb9fb01949ee921f337ea9bd37fa45766a07b1fd77a5c2ab1a428. */
    static Record reviewedRecord(String applicationId, boolean debug, boolean embeddedRuntime) {
        EngineCompanionTrust.ReleasePin approved = EngineCompanionTrust.reviewedRelease(applicationId, debug, embeddedRuntime);
        return approved == null ? null : new Record(approved, 49199222L,
                "12a98fabe77959b1f395200a2e9cfcad57cf789c");
    }
    static Record officialRecord() {
        return reviewedRecord(BuildConfig.APPLICATION_ID, BuildConfig.DEBUG, BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE);
    }
    static boolean samePin(Record record,EngineCompanionTrust.ReleasePin approved) {
        return record != null && approved != null && record.pin.versionCode == approved.versionCode
                && record.pin.versionName.equals(approved.versionName) && record.pin.apkSha256.equals(approved.apkSha256);
    }
    static boolean mayStage(boolean explicitUserAction,String basePackage,Set<String> signers,Record record,EngineCompanionTrust.ReleasePin approved) {
        return explicitUserAction && samePin(record,approved) && EngineCompanionTrust.officialBase(basePackage,signers);
    }
    static boolean matchesArchive(boolean explicitUserAction,String basePackage,Set<String> baseSigners,Record record,
            EngineCompanionTrust.ReleasePin approved,long bytes,EngineCompanionTrust.ApkEvidence archive,
            EngineCompanionTrust.ServiceEvidence service,boolean isolatedManifest) {
        return mayStage(explicitUserAction,basePackage,baseSigners,record,approved) && bytes==record.bytes && isolatedManifest
                && EngineCompanionTrust.mayOfferInstaller(true,basePackage,baseSigners,approved,archive)
                && EngineCompanionTrust.availability(basePackage,baseSigners,approved,archive,service)==EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE;
    }
    /** Canonical exact cache filename; never reuses the base APK updater directory. Does not create or delete anything. */
    static File expectedStagedPath(File cacheRoot,Record record) throws IOException {
        if (cacheRoot==null || record==null) throw new IOException("Engine release unavailable");
        File root=cacheRoot.getCanonicalFile(), directory=new File(root,STAGING_DIR);
        File legacy=new File(directory,record.assetName), slot=new File(directory,record.assetName+".slot"), target=new File(slot,record.assetName);
        for (File path : new File[]{directory,legacy,slot,target}) {
            if (Files.isSymbolicLink(path.toPath()) || !path.equals(path.getCanonicalFile())) throw new IOException("Unexpected engine stage");
        }
        // Preserve an existing flat verified staging candidate; never replace it or resolve an ambiguous pair.
        if (Files.exists(legacy.toPath(),LinkOption.NOFOLLOW_LINKS)) {
            if (Files.exists(slot.toPath(),LinkOption.NOFOLLOW_LINKS)) throw new IOException("Ambiguous engine stage");
            return legacy;
        }
        return target;
    }
    /** Exact installed base and engine preflight; no file or network operation. */
    static boolean baseCanStage(Context caller,boolean explicitUserAction) {
        Record record=officialRecord(); EngineCompanionTrust.ReleasePin approved=EngineCompanionTrust.officialRelease();
        if (!explicitUserAction || !samePin(record,approved) || caller==null || Build.VERSION.SDK_INT<30
                || !EngineCompanionTrust.supportsAbi(Build.SUPPORTED_ABIS)
                || Looper.myLooper()==Looper.getMainLooper()) return false;
        try {
            PackageManager pm=caller.getPackageManager();
            PackageInfo base=pm.getPackageInfo(caller.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            return base.applicationInfo!=null && (base.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE)==0
                    && mayStage(true,base.packageName,signers(base),record,approved)
                    && installedAllowsUpdate(pm,record);
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException | RuntimeException e) { return false; }
    }
    static boolean isNewSlotTarget(File target) {
        return target!=null && target.getParentFile()!=null && target.getParentFile().getParentFile()!=null
                && target.getParentFile().getName().equals(target.getName()+".slot");
    }
    static boolean isFreshTemporary(File exactFinal,File candidate) throws IOException {
        return exactFinal!=null && candidate!=null && isNewSlotTarget(exactFinal)
                && exactFinal.getParentFile().getParentFile().equals(candidate.getParentFile())
                && candidate.getName().matches("engine-stage-[0-9a-f]{32}\\.apk")
                && !Files.isSymbolicLink(candidate.toPath()) && candidate.equals(candidate.getCanonicalFile());
    }
    /** Verify the exact already-staged APK for a later explicit install action. No installer is opened. */
    static boolean verifyStaged(Context caller,boolean explicitUserAction) {
        return verifyCandidate(caller,explicitUserAction,null);
    }
    /** Reuse the exact archive qualifier before atomic create-only publication of our fresh private inode. */
    static boolean verifyFreshTemporary(Context caller,boolean explicitUserAction,File candidate) {
        return candidate!=null && verifyCandidate(caller,explicitUserAction,candidate);
    }
    // Emit only fixed archive classifications for a fresh explicitly selected download,
    // never periodic status inspection, a file path, package details or exception text.
    private enum ArchiveStep { PRECONDITIONS, BASE_IDENTITY, PATH_AND_SIZE, DIGEST, PACKAGE_PARSE,
        MANIFEST_SCOPE, APK_OR_SERVICE_TRUST, CURRENT_FENCE, FINAL_DIGEST }
    private enum ArchiveCategory { REJECTED, PACKAGE_LOOKUP, IO, CRYPTO, RUNTIME }
    private static boolean rejectFresh(File temporary, ArchiveStep step, ArchiveCategory category) {
        if (temporary != null) android.util.Log.w("VueltyEngineDownload",
                "archive="+step.name()+" category="+category.name());
        return false;
    }
    private static boolean verifyCandidate(Context caller,boolean explicitUserAction,File temporary) {
        ArchiveStep step=ArchiveStep.PRECONDITIONS;
        Record record=officialRecord(); EngineCompanionTrust.ReleasePin approved=EngineCompanionTrust.officialRelease();
        if (!explicitUserAction || !samePin(record,approved) || caller==null || Build.VERSION.SDK_INT<30
                || !EngineCompanionTrust.supportsAbi(Build.SUPPORTED_ABIS)
                || Looper.myLooper()==Looper.getMainLooper()) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
        try {
            step=ArchiveStep.BASE_IDENTITY;
            PackageManager pm=caller.getPackageManager();
            PackageInfo base=pm.getPackageInfo(caller.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            Set<String> baseSigners=signers(base);
            if (base.applicationInfo==null || (base.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE)!=0
                    || !mayStage(explicitUserAction,base.packageName,baseSigners,record,approved)) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.PATH_AND_SIZE;
            File target=expectedStagedPath(caller.getCacheDir(),record);
            if (temporary!=null && !isFreshTemporary(target,temporary)) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            File expected=temporary==null?target:temporary;
            if (!Files.isRegularFile(expected.toPath(),LinkOption.NOFOLLOW_LINKS) || expected.length()!=record.bytes) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.DIGEST;
            String digest=digest(expected,record.bytes);
            step=ArchiveStep.PACKAGE_PARSE;
            PackageInfo archive=pm.getPackageArchiveInfo(expected.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES|PackageManager.GET_SERVICES|PackageManager.GET_PERMISSIONS|PackageManager.GET_ACTIVITIES|PackageManager.GET_RECEIVERS|PackageManager.GET_PROVIDERS);
            if (archive==null || archive.applicationInfo==null || archive.services==null || archive.services.length!=1) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.MANIFEST_SCOPE;
            ApplicationInfo app=archive.applicationInfo; ServiceInfo service=archive.services[0];
            boolean isolated=(archive.requestedPermissions==null || archive.requestedPermissions.length==0)
                    && (archive.activities==null || archive.activities.length==0)
                    && (archive.receivers==null || archive.receivers.length==0)
                    && (archive.providers==null || archive.providers.length==0)
                    && archive.permissions!=null && archive.permissions.length==1
                    && EngineCompanionTrust.ENGINE_PERMISSION.equals(archive.permissions[0].name)
                    && archive.permissions[0].getProtection()==PermissionInfo.PROTECTION_SIGNATURE;
            if (!isolated) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.APK_OR_SERVICE_TRUST;
            EngineCompanionTrust.ApkEvidence candidate=new EngineCompanionTrust.ApkEvidence(archive.packageName,archive.getLongVersionCode(),archive.versionName,digest,signers(archive),(app.flags & ApplicationInfo.FLAG_DEBUGGABLE)!=0,archive.splitNames==null || archive.splitNames.length==0);
            EngineCompanionTrust.ServiceEvidence svc=new EngineCompanionTrust.ServiceEvidence(service.packageName,service.name,service.permission,service.exported,service.enabled);
            if (!matchesArchive(explicitUserAction,base.packageName,baseSigners,record,approved,expected.length(),candidate,svc,isolated)) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.CURRENT_FENCE;
            if (!installedAllowsUpdate(pm,record) || !target.equals(expectedStagedPath(caller.getCacheDir(),record))
                    || (temporary!=null && !isFreshTemporary(target,temporary))) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            step=ArchiveStep.FINAL_DIGEST;
            if (!Files.isRegularFile(expected.toPath(),LinkOption.NOFOLLOW_LINKS)
                    || !digest(expected,record.bytes).equals(record.pin.apkSha256)) return rejectFresh(temporary,step,ArchiveCategory.REJECTED);
            return true;
        } catch (PackageManager.NameNotFoundException e) { return rejectFresh(temporary,step,ArchiveCategory.PACKAGE_LOOKUP); }
          catch (IOException e) { return rejectFresh(temporary,step,ArchiveCategory.IO); }
          catch (NoSuchAlgorithmException e) { return rejectFresh(temporary,step,ArchiveCategory.CRYPTO); }
          catch (RuntimeException e) { return rejectFresh(temporary,step,ArchiveCategory.RUNTIME); }
    }
    @android.annotation.TargetApi(28)
    private static boolean installedAllowsUpdate(PackageManager pm,Record record) throws NoSuchAlgorithmException {
        try {
            PackageInfo installed=pm.getPackageInfo(EngineCompanionTrust.ENGINE_PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES);
            return signers(installed).equals(Collections.singleton(EngineCompanionTrust.OFFICIAL_SIGNER))
                    && installed.getLongVersionCode()<record.pin.versionCode;
        } catch (PackageManager.NameNotFoundException notInstalled) { return true; }
    }
    @android.annotation.TargetApi(28)
    private static Set<String> signers(PackageInfo info) throws NoSuchAlgorithmException {
        Signature[] current=info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
        if (current==null || current.length!=1) return Collections.emptySet();
        return Collections.singleton(hex(MessageDigest.getInstance("SHA-256").digest(current[0].toByteArray())));
    }
    private static String digest(File file,long bytes) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest=MessageDigest.getInstance("SHA-256"); long count=0;
        try(FileInputStream input=new FileInputStream(file)) {
            byte[] chunk=new byte[64*1024]; int n;
            while ((n=input.read(chunk))!=-1) { count+=n; if (count>bytes) throw new IOException("Unexpected engine size"); digest.update(chunk,0,n); }
        }
        if (count!=bytes) throw new IOException("Unexpected engine size");
        return hex(digest.digest());
    }
    private static String hex(byte[] bytes) {
        char[] out=new char[bytes.length*2]; String digits="0123456789abcdef";
        for(int i=0;i<bytes.length;i++){ int value=bytes[i]&255; out[i*2]=digits.charAt(value>>>4); out[i*2+1]=digits.charAt(value&15); }
        return new String(out);
    }
}
