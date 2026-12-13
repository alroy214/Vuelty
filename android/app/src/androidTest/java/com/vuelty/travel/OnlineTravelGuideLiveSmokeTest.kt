package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Live-provider smoke only. No user account, bookings, or saved trip data. */
@RunWith(AndroidJUnit4::class)
class OnlineTravelGuideLiveSmokeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun realNonPilotSearchShowsASourcedActivityInTheInstalledApp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vueltyLiveGuide") == "true")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        fun await(text: String) {
            compose.waitUntil(25_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.setContent {
            MaterialTheme {
                OnlineTravelGuideCard("Tel Aviv, Israel", TravelGuideKind.Activities)
            }
        }
        compose.onNodeWithText(target.getString(R.string.travel_guide_find_activities)).performClick()
        await("Tel Aviv/Jaffa")
        compose.onNodeWithText("Tel Aviv/Jaffa").performClick()
        await("Jaffa Clock Tower")
        await(target.getString(R.string.travel_guide_verify))
    }
}
