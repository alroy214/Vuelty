package com.vuelty.travel;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EngineCompanionDistributionTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private static final String DIGEST=repeat('a',64), HEAD=repeat('b',40);
    private static final Set<String> SIGNERS=Collections.singleton(EngineCompanionTrust.OFFICIAL_SIGNER);
    private static final EngineCompanionTrust.ReleasePin PIN=new EngineCompanionTrust.ReleasePin(2,"synthetic-engine",DIGEST);
    private static final EngineCompanionDistribution.Record RECORD=new EngineCompanionDistribution.Record(PIN,49_000_000,HEAD);
    private static final EngineCompanionTrust.ServiceEvidence SERVICE=new EngineCompanionTrust.ServiceEvidence(EngineCompanionTrust.ENGINE_PACKAGE,EngineCompanionTrust.ENGINE_SERVICE,EngineCompanionTrust.ENGINE_PERMISSION,true,true);
    @Test public void debugBuildNeverMakesOfficialOffer() {
        assertNull(EngineCompanionDistribution.officialRecord()); assertNull(EngineCompanionTrust.officialRelease());
        assertFalse(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,null));
    }
    @Test public void exactSignedV3NormalPreviewReceiptAndVariantIsolation() {
        String base=EngineCompanionTrust.BASE_PACKAGE;
        EngineCompanionDistribution.Record record=EngineCompanionDistribution.reviewedRecord(base,false,false);
        assertNotNull(record);
        EngineCompanionTrust.ReleasePin pin=EngineCompanionTrust.reviewedRelease(base,false,false);
        assertTrue(EngineCompanionDistribution.samePin(record,pin));
        assertEquals(2L,pin.versionCode);
        assertEquals("0.2.0-runtime-preview",pin.versionName);
        assertEquals("6d9ff37458567fe6af7ea4aeb173e6edaef821f66ab69591833250b39079e6b3",pin.apkSha256);
        assertEquals(49199222L,record.bytes);
        assertEquals("12a98fabe77959b1f395200a2e9cfcad57cf789c",record.sourceCommit);
        assertEquals("engine-preview-2",record.tag);
        assertEquals("vuelty-engine-preview-2.apk",record.assetName);
        assertEquals("https://github.com/alroy214/Vuelty/releases/download/engine-preview-2/vuelty-engine-preview-2.apk",record.assetUri().toASCIIString());
        assertNull(EngineCompanionDistribution.reviewedRecord(base,true,false));
        assertNull(EngineCompanionDistribution.reviewedRecord(base,false,true));
        assertNull(EngineCompanionDistribution.reviewedRecord("com.vuelty.travel",false,false));
        assertNull(EngineCompanionDistribution.reviewedRecord("com.vuelty.travel.engine.preview",false,false));
        assertTrue(EngineCompanionTrust.supportsAbi(new String[]{"arm64-v8a"}));
        assertTrue(EngineCompanionTrust.supportsAbi(new String[]{"x86_64"}));
        assertFalse(EngineCompanionTrust.supportsAbi(new String[]{"x86","armeabi-v7a"}));
        assertFalse(EngineCompanionTrust.supportsAbi(new String[]{}));
        assertFalse(EngineCompanionTrust.supportsAbi(null));
        EngineCompanionTrust.ApkEvidence exact=new EngineCompanionTrust.ApkEvidence(EngineCompanionTrust.ENGINE_PACKAGE,
                pin.versionCode,pin.versionName,pin.apkSha256,SIGNERS,false,true);
        assertFalse(EngineCompanionDistribution.matchesArchive(false,base,SIGNERS,record,pin,record.bytes,exact,SERVICE,true));
        assertTrue(EngineCompanionDistribution.matchesArchive(true,base,SIGNERS,record,pin,record.bytes,exact,SERVICE,true));
        assertFalse(EngineCompanionDistribution.matchesArchive(true,base,SIGNERS,record,pin,49194994L,exact,SERVICE,true));
        EngineCompanionTrust.ApkEvidence unsigned=new EngineCompanionTrust.ApkEvidence(EngineCompanionTrust.ENGINE_PACKAGE,
                pin.versionCode,pin.versionName,"80021ebd5577afad81edef80ccee2bc0542ca7db95254a5eac0a28aaeb0523ed",SIGNERS,false,true);
        assertFalse(EngineCompanionDistribution.matchesArchive(true,base,SIGNERS,record,pin,record.bytes,unsigned,SERVICE,true));
    }
    @Test public void distinctImmutableAssetNameAndOrigin() {
        String url="https://github.com/alroy214/Vuelty/releases/download/engine-preview-2/vuelty-engine-preview-2.apk";
        assertEquals(url,RECORD.assetUri().toASCIIString()); assertTrue(RECORD.acceptsAsset(url));
        assertFalse(RECORD.acceptsAsset(url+"?x=1")); assertFalse(RECORD.acceptsAsset(url.replace("github.com","github.com.evil.test")));
        assertFalse(RECORD.acceptsAsset(url.replace("engine-preview-2","preview-2"))); assertFalse(RECORD.acceptsAsset(url.replace("vuelty-engine-preview","vuelty-preview")));
    }
    @Test public void boundedRecordAndImmutableSource() {
        assertThrows(IllegalArgumentException.class,()->new EngineCompanionDistribution.Record(PIN,0,HEAD));
        assertThrows(IllegalArgumentException.class,()->new EngineCompanionDistribution.Record(PIN,128L*1024*1024+1,HEAD));
        assertThrows(IllegalArgumentException.class,()->new EngineCompanionDistribution.Record(PIN,10,"main"));
    }
    @Test public void requiresExplicitActionBaseIdentityAndMatchingRelease() {
        assertTrue(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,PIN));
        assertFalse(EngineCompanionDistribution.mayStage(false,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,PIN));
        assertFalse(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,RECORD,PIN));
        assertFalse(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.BASE_PACKAGE,Collections.emptySet(),RECORD,PIN));
        assertFalse(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,new EngineCompanionTrust.ReleasePin(3,"synthetic-engine",DIGEST)));
    }
    @Test public void archiveMustBeExactPackageSignerSizeDigestAndNonDebugSingleApk() {
        assertTrue(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,DIGEST,false,true),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.BASE_PACKAGE,SIGNERS,DIGEST,false,true),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,Collections.emptySet(),DIGEST,false,true),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,repeat('c',64),false,true),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,DIGEST,true,true),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,DIGEST,false,false),RECORD.bytes,SERVICE,true));
        assertFalse(accepted(archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,DIGEST,false,true),RECORD.bytes+1,SERVICE,true));
    }
    @Test public void rejectsUnexpectedServiceAndNonisolatedManifest() {
        EngineCompanionTrust.ApkEvidence candidate=archive(EngineCompanionTrust.ENGINE_PACKAGE,SIGNERS,DIGEST,false,true);
        assertFalse(accepted(candidate,RECORD.bytes,SERVICE,false));
        assertFalse(accepted(candidate,RECORD.bytes,new EngineCompanionTrust.ServiceEvidence(EngineCompanionTrust.ENGINE_PACKAGE,"other",EngineCompanionTrust.ENGINE_PERMISSION,true,true),true));
        assertFalse(accepted(candidate,RECORD.bytes,new EngineCompanionTrust.ServiceEvidence(EngineCompanionTrust.ENGINE_PACKAGE,EngineCompanionTrust.ENGINE_SERVICE,"other",true,true),true));
    }
    @Test public void stageSeparateFromUpdaterAndRejectsSymlink() throws Exception {
        File root=temp.newFolder(), directory=new File(root.getCanonicalFile(),EngineCompanionDistribution.STAGING_DIR);
        File expected=EngineCompanionDistribution.expectedStagedPath(root,RECORD);
        assertEquals(new File(new File(directory,RECORD.assetName+".slot"),RECORD.assetName),expected); assertFalse(directory.exists());
        Files.createSymbolicLink(directory.toPath(),temp.newFolder().toPath());
        assertThrows(IOException.class,()->EngineCompanionDistribution.expectedStagedPath(root,RECORD));
    }
    @Test public void preservesLegacyExactPathAndFailsClosedOnAmbiguousOrSymlinkSlot() throws Exception {
        File root=temp.newFolder(), directory=new File(root.getCanonicalFile(),EngineCompanionDistribution.STAGING_DIR);
        assertTrue(directory.mkdir()); File legacy=new File(directory,RECORD.assetName), slot=new File(directory,RECORD.assetName+".slot");
        assertTrue(legacy.createNewFile()); assertEquals(legacy,EngineCompanionDistribution.expectedStagedPath(root,RECORD));
        assertTrue(slot.mkdir()); assertThrows(IOException.class,()->EngineCompanionDistribution.expectedStagedPath(root,RECORD));
        assertTrue(legacy.exists()); assertTrue(slot.delete()); assertTrue(legacy.delete());
        Files.createSymbolicLink(slot.toPath(),temp.newFolder().toPath());
        assertThrows(IOException.class,()->EngineCompanionDistribution.expectedStagedPath(root,RECORD));
    }
    private static boolean accepted(EngineCompanionTrust.ApkEvidence archive,long bytes,EngineCompanionTrust.ServiceEvidence service,boolean isolated) {
        return EngineCompanionDistribution.matchesArchive(true,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,PIN,bytes,archive,service,isolated);
    }
    private static EngineCompanionTrust.ApkEvidence archive(String pkg,Set<String> signer,String digest,boolean debug,boolean single) {
        return new EngineCompanionTrust.ApkEvidence(pkg,2,"synthetic-engine",digest,signer,debug,single);
    }
    private static String repeat(char ch,int count) { StringBuilder b=new StringBuilder(); for(int i=0;i<count;i++)b.append(ch);return b.toString(); }
}
