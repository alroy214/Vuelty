package com.vuelty.travel

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EngineManagerCardPolicyTest {
    @Test fun noOfficialPinNeverExposesInstallOrDownloadEvenWithOtherPositiveFlags() {
        assertNull(EngineCompanionDistribution.officialRecord())
        assertNull(EngineCompanionTrust.officialRelease())
        val state=engineCardState(true,false,true,true,true,true)
        assertEquals(EngineCardState.NOT_RELEASED,state)
        assertFalse(state.canDownload()); assertFalse(state.canInstall())
    }
    @Test fun onlyAvailableCanDownloadAndOnlyVerifiedStagedCanInstall() {
        val available=engineCardState(true,true,false,true,false,false)
        assertEquals(EngineCardState.DOWNLOAD_AVAILABLE,available)
        assertTrue(available.canDownload()); assertFalse(available.canInstall())
        val staged=engineCardState(true,true,false,true,true,true)
        assertEquals(EngineCardState.READY_TO_INSTALL,staged)
        assertFalse(staged.canDownload()); assertTrue(staged.canInstall())
        assertTrue(EngineCardState.values().filter { it.canDownload() } == listOf(available))
        assertTrue(EngineCardState.values().filter { it.canInstall() } == listOf(staged))
    }
    @Test fun existingInvalidOrUntrustedNotExposedAsInstalledOrDownloadable() {
        assertEquals(EngineCardState.INVALID_STAGED,engineCardState(true,true,false,true,false,true))
        assertEquals(EngineCardState.BLOCKED,engineCardState(true,true,false,false,true,true))
        assertEquals(EngineCardState.UNSUPPORTED,engineCardState(false,true,true,true,true,true))
        assertEquals(EngineCardState.INSTALLED_VERIFIED,engineCardState(true,true,true,false,false,false))
    }
    @Test fun independentAskRequiresPolicyAndChoiceAndPassesOnlyExplicitText() = runBlocking {
        var calls = 0
        val fake: suspend (String) -> LocalAskResult = { raw ->
            calls++
            assertEquals("A synthetic public question", raw)
            LocalAskResult.Answer("Synthetic local result")
        }
        assertTrue(chosenIndependentAsk(false, true, "A synthetic public question", fake) is LocalAskResult.Unavailable)
        assertTrue(chosenIndependentAsk(true, false, "A synthetic public question", fake) is LocalAskResult.Unavailable)
        assertTrue(chosenIndependentAsk(true, true, " ", fake) is LocalAskResult.Unavailable)
        assertTrue(chosenIndependentAsk(true, true, "x".repeat(181), fake) is LocalAskResult.Unavailable)
        assertEquals(0, calls)
        assertEquals(LocalAskResult.Answer("Synthetic local result"),
            chosenIndependentAsk(true, true, " A synthetic public question ", fake))
        assertEquals(1, calls)
        assertFalse(EngineInferenceClientBinding.enabled())
        assertNull(EngineCompanionTrust.officialRelease())
    }
    @Test fun progressCappedUntilQualifiedStage() {
        assertEquals(0,engineDownloadPercent(-1,100))
        assertEquals(50,engineDownloadPercent(50,100))
        assertEquals(99,engineDownloadPercent(100,100))
        assertEquals(99,engineDownloadPercent(Long.MAX_VALUE,100))
        assertEquals(0,engineDownloadPercent(10,0))
        assertEquals(0,engineDownloadPercent(Long.MAX_VALUE,Long.MAX_VALUE))
    }
}
