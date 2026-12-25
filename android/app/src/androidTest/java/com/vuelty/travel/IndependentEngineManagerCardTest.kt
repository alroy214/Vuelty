package com.vuelty.travel

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IndependentEngineManagerCardTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun unsignedOfferCannotDisplayDownloadOrInstallActions() {
        assertNull(EngineCompanionDistribution.officialRecord())
        assertNull(EngineCompanionTrust.officialRelease())
        val status=if (Build.VERSION.SDK_INT>=30 && "arm64-v8a" in Build.SUPPORTED_ABIS) "not_released" else "unsupported"
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { MaterialTheme { IndependentEngineManagerCard() } } }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("independent-engine-"+status).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("independent-engine-state").assertIsDisplayed()
            compose.onNodeWithTag("independent-engine-"+status).assertIsDisplayed()
            compose.onNodeWithTag("engine-download").assertDoesNotExist()
            compose.onNodeWithTag("engine-install").assertDoesNotExist()
            compose.onNodeWithTag("engine-progress").assertDoesNotExist()
            compose.onNodeWithTag("engine-install-permission").assertDoesNotExist()
        }
    }
}
