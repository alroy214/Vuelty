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
    @Test public void draftNeverMakesOfficialOffer() {
        assertNull(EngineCompanionDistribution.officialRecord()); assertNull(EngineCompanionTrust.officialRelease());
        assertFalse(EngineCompanionDistribution.mayStage(true,EngineCompanionTrust.BASE_PACKAGE,SIGNERS,RECORD,null));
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
        assertEquals(new File(directory,RECORD.assetName),expected); assertFalse(directory.exists());
        Files.createSymbolicLink(directory.toPath(),temp.newFolder().toPath());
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
