package com.vuelty.travel.engine;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class EngineModelTemporaryStageTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final byte[] ABC = new byte[]{97,98,99};
    private static final EngineModelContract.Spec SPEC = new EngineModelContract.Spec("synthetic",3,"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    private static EngineModelContract.PositionalReader reader(byte[] data) {
        return (buffer,count,offset) -> { if (offset >= data.length) return 0;
            int n = Math.min(count,data.length-(int)offset); System.arraycopy(data,(int)offset,buffer,0,n); return n; };
    }
    private static void expectFailure(Throwing action) throws Exception {
        try { action.run(); fail("expected IOException"); } catch (IOException expected) { }
    }
    private interface Throwing { void run() throws Exception; }
    @Test public void leaseExposesExactCopiedBytesAndDeletesOnClose() throws Exception {
        File dir = temp.newFolder(); File model;
        try (EngineModelTemporaryStage.Lease lease=EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(ABC),()->false)) {
            model=lease.modelFile(); assertArrayEquals(ABC,Files.readAllBytes(model.toPath()));
            assertEquals(3,model.length()); assertTrue(model.isFile());
        }
        assertFalse(model.exists()); assertEquals(0,dir.list().length);
    }
    @Test public void wrongDigestAndExtraByteLeaveNoPartialFile() throws Exception {
        File dir=temp.newFolder();
        expectFailure(()->EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(new byte[]{97,98,100}),()->false));
        assertEquals(0,dir.list().length);
        expectFailure(()->EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(new byte[]{97,98,99,100}),()->false));
        assertEquals(0,dir.list().length);
    }
    @Test public void cancelledCopyLeavesNoPartialFileAndReleasesLease() throws Exception {
        File dir=temp.newFolder(); AtomicBoolean cancel=new AtomicBoolean();
        expectFailure(()->EngineModelTemporaryStage.stageVerified(dir,SPEC,(buffer,count,offset)->{
            int n=reader(ABC).read(buffer,count,offset); cancel.set(true); return n;
        },cancel::get));
        assertEquals(0,dir.list().length);
        try (EngineModelTemporaryStage.Lease lease=EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(ABC),()->false)) {
            assertTrue(lease.modelFile().exists());
        }
    }
    @Test public void activeLeaseCannotBeRemovedBySecondRequest() throws Exception {
        File dir=temp.newFolder();
        try (EngineModelTemporaryStage.Lease lease=EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(ABC),()->false)) {
            expectFailure(()->EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(ABC),()->false));
            assertTrue(lease.modelFile().exists()); assertArrayEquals(ABC,Files.readAllBytes(lease.modelFile().toPath()));
        }
    }
    @Test public void crashCleanupOnlyRemovesOwnedPrefixNotOtherFilesOrDirectories() throws Exception {
        File dir=temp.newFolder(); File stale=new File(dir,"vuelty-model-123.litertlm"); File unrelated=new File(dir,"user-model.litertlm");
        File otherDir=new File(dir,"vuelty-model-keep.litertlm");
        assertTrue(stale.createNewFile()); assertTrue(unrelated.createNewFile()); assertTrue(otherDir.mkdir());
        try (EngineModelTemporaryStage.Lease lease=EngineModelTemporaryStage.stageVerified(dir,SPEC,reader(ABC),()->false)) {
            assertFalse(stale.exists()); assertTrue(unrelated.exists()); assertTrue(otherDir.isDirectory());
        }
        assertTrue(unrelated.exists()); assertTrue(otherDir.isDirectory());
    }
    @Test public void readExceptionCleansOwnedPartialSnapshot() throws Exception {
        File dir=temp.newFolder();
        expectFailure(()->EngineModelTemporaryStage.stageVerified(dir,SPEC,(b,c,o)->{throw new IOException("synthetic read failure");},()->false));
        assertEquals(0,dir.list().length);
    }
}
