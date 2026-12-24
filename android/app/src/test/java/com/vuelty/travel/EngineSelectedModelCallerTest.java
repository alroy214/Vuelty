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
}
