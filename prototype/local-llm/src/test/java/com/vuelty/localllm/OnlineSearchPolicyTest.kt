package com.vuelty.localllm

import org.junit.Assert.*
import org.junit.Test

class OnlineSearchPolicyTest {
    @Test fun validPublicDestinationNeedsExplicitOnlineSwitch() {
        assertNull(approvedOnlineDestination(false, "Lisbon"))
        assertNull(approvedOnlineDestination(true, ""))
        assertNull(approvedOnlineDestination(true, "name@example.org"))
        assertNull(approvedOnlineDestination(true, "Lisbon\nprivate note"))
        assertEquals("Lisbon", approvedOnlineDestination(true, " Lisbon "))
        assertEquals("ליסבון", approvedOnlineDestination(true, "ליסבון"))
    }

    @Test fun onlyExactSingleDecisionRequestsSearch() {
        assertTrue(modelRequestsOnlineSearch(" SEARCH "))
        assertFalse(modelRequestsOnlineSearch("OFFLINE"))
        assertFalse(modelRequestsOnlineSearch("SEARCH\nSearch for the entire question"))
    }
}
