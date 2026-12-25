package com.vuelty.travel;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EngineSelectedModelCallerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void bothExplicitChoicesAndPinAreRequired() {
        assertTrue(EngineSelectedModelCaller.permitted(true,true,true,true));
        assertFalse(EngineSelectedModelCaller.permitted(false,true,true,true));
        assertFalse(EngineSelectedModelCaller.permitted(true,false,true,true));
        assertFalse(EngineSelectedModelCaller.permitted(true,true,false,true));
        assertFalse(EngineSelectedModelCaller.permitted(true,true,true,false));
        assertFalse(EngineSelectedModelCaller.permitted(EngineInferenceClientBinding.enabled(),true,true,EngineCompanionTrust.officialRelease()!=null));
    }
    @Test public void exactSelectionNoFallbackOrDirectoryCreation() throws Exception {
        File root=temporary.newFolder();
        File dir=new File(root.getCanonicalFile(),"travel-assistant-models");
        assertEquals(new File(dir,"qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm"),EngineSelectedModelCaller.selectedPath(root,EngineCompanionBinding.Model.QWEN));
        assertEquals(new File(dir,"gemma3-1b-it-int4.litertlm"),EngineSelectedModelCaller.selectedPath(root,EngineCompanionBinding.Model.GEMMA));
        assertFalse(dir.exists());
    }
    @Test(expected=IOException.class) public void missingSelectionRejected() throws Exception {
        EngineSelectedModelCaller.selectedPath(temporary.newFolder(),null);
    }
    @Test(expected=IOException.class) public void symlinkDirectoryRejected() throws Exception {
        File root=temporary.newFolder(), other=temporary.newFolder();
        Files.createSymbolicLink(new File(root,"travel-assistant-models").toPath(),other.toPath());
        EngineSelectedModelCaller.selectedPath(root,EngineCompanionBinding.Model.QWEN);
    }
    @Test(expected=IOException.class) public void symlinkModelRejected() throws Exception {
        File root=temporary.newFolder(), other=temporary.newFile();
        File dir=new File(root,"travel-assistant-models"); assertTrue(dir.mkdir());
        Files.createSymbolicLink(new File(dir,EngineCompanionBinding.Model.QWEN.id).toPath(),other.toPath());
        EngineSelectedModelCaller.selectedPath(root,EngineCompanionBinding.Model.QWEN);
    }
    @Test public void wrongSizeRegularIsRecoverableOnlyAfterConfirmation() throws Exception {
        File root=temporary.newFolder(), dir=new File(root,"travel-assistant-models"); assertTrue(dir.mkdir());
        File qwen=new File(dir,EngineCompanionBinding.Model.QWEN.id), gemma=new File(dir,EngineCompanionBinding.Model.GEMMA.id);
        Files.write(qwen.toPath(),new byte[]{1,2,3}); Files.write(gemma.toPath(),new byte[]{4,5});
        assertEquals(EngineSelectedModelCaller.Presence.INVALID_REGULAR,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertTrue(EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN).canRemove());
        assertThrows(IOException.class,()->EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,false));
        assertTrue(qwen.isFile());
        EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,true);
        assertEquals(EngineSelectedModelCaller.Presence.MISSING,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertArrayEquals(new byte[]{4,5},Files.readAllBytes(gemma.toPath()));
    }
    @Test public void unsafeDirectoryAndSymlinkAreNotRemovable() throws Exception {
        File root=temporary.newFolder(), dir=new File(root,"travel-assistant-models"); assertTrue(dir.mkdir());
        File qwen=new File(dir,EngineCompanionBinding.Model.QWEN.id); assertTrue(qwen.mkdir());
        assertEquals(EngineSelectedModelCaller.Presence.UNSAFE,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertFalse(EngineSelectedModelCaller.Presence.UNSAFE.canRemove());
        assertThrows(IOException.class,()->EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,true));
        assertTrue(qwen.isDirectory());
        assertTrue(qwen.delete());
        File other=temporary.newFile(); Files.write(other.toPath(),new byte[]{7});
        Files.createSymbolicLink(qwen.toPath(),other.toPath());
        assertEquals(EngineSelectedModelCaller.Presence.UNSAFE,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertThrows(IOException.class,()->EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,true));
        assertTrue(Files.isSymbolicLink(qwen.toPath())); assertArrayEquals(new byte[]{7},Files.readAllBytes(other.toPath()));
    }
    @Test public void danglingSymlinkIsUnsafeNotMissing() throws Exception {
        File root=temporary.newFolder(), dir=new File(root,"travel-assistant-models"); assertTrue(dir.mkdir());
        File qwen=new File(dir,EngineCompanionBinding.Model.QWEN.id);
        Files.createSymbolicLink(qwen.toPath(),new File(root,"missing").toPath());
        assertEquals(EngineSelectedModelCaller.Presence.UNSAFE,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertThrows(IOException.class,()->EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,true));
        assertTrue(Files.isSymbolicLink(qwen.toPath()));
    }
    @Test public void missingSlotDoesNotGrantRemoval() throws Exception {
        File root=temporary.newFolder();
        assertEquals(EngineSelectedModelCaller.Presence.MISSING,EngineSelectedModelCaller.presence(root,EngineCompanionBinding.Model.QWEN));
        assertFalse(EngineSelectedModelCaller.Presence.MISSING.canRemove());
        assertThrows(IOException.class,()->EngineSelectedModelCaller.removeConfirmed(root,EngineCompanionBinding.Model.QWEN,true));
        assertFalse(new File(root,"travel-assistant-models").exists());
    }
}
