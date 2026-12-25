package com.vuelty.travel;

import static org.junit.Assert.*;
import org.junit.Test;

public class EngineInferenceClientBindingTest {
    private static final String NONCE = "public-synthetic-1";
    private static EngineInferenceClientBinding.Result decode(String id,int status,String answer,boolean trusted,boolean stopped) {
        return EngineInferenceClientBinding.decode(NONCE,id,status,answer,trusted,stopped);
    }
    @Test public void fixedOffAndNoOfficialRelease() {
        assertFalse(EngineInferenceClientBinding.enabled());
        assertNull(EngineCompanionTrust.officialRelease());
    }
    @Test public void boundedPrompts() {
        assertFalse(EngineInferenceClientBinding.validPrompt(null));
        assertFalse(EngineInferenceClientBinding.validPrompt(" "));
        assertTrue(EngineInferenceClientBinding.validPrompt(repeat(600)));
        assertFalse(EngineInferenceClientBinding.validPrompt(repeat(601)));
    }
    @Test public void trustedExactNonceAndBoundedAnswer() {
        assertEquals(EngineInferenceClientBinding.Status.ANSWER,decode(NONCE,0,repeat(4096),true,false).status);
        assertEquals("Kyoto",decode(NONCE,0,"Kyoto",true,false).answer);
        rejected(decode(NONCE,0,repeat(4097),true,false));
        rejected(decode(NONCE,0," ",true,false));
        rejected(decode(NONCE,0,null,true,false));
    }
    @Test public void forgedUidAndStaleNonceNeverReturnAnswer() {
        rejected(decode(NONCE,0,"Kyoto",false,false));
        rejected(decode("stale",0,"Kyoto",true,false));
    }
    @Test public void stoppedWinsEvenIfTrustedAnswerAlreadyArrived() {
        EngineInferenceClientBinding.Result result=decode(NONCE,0,"Kyoto",true,true);
        assertEquals(EngineInferenceClientBinding.Status.CANCELLED,result.status);
        assertEquals("",result.answer);
    }
    @Test public void typedFailuresCarryNoPayload() {
        assertEquals(EngineInferenceClientBinding.Status.CANCELLED,decode(NONCE,2,"",true,false).status);
        assertEquals(EngineInferenceClientBinding.Status.FAILED,decode(NONCE,3,"",true,false).status);
        rejected(decode(NONCE,1,"",true,false));
        rejected(decode(NONCE,2,"unexpected",true,false));
        rejected(decode(NONCE,3,"unexpected",true,false));
        rejected(decode(NONCE,99,"",true,false));
    }
    private static void rejected(EngineInferenceClientBinding.Result result) {
        assertEquals(EngineInferenceClientBinding.Status.REJECTED,result.status);
        assertEquals("",result.answer);
    }
    private static String repeat(int n) {
        StringBuilder value = new StringBuilder(n);
        for (int i=0;i<n;i++) value.append('a');
        return value.toString();
    }
}
