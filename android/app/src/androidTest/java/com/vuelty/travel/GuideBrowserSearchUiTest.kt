package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideBrowserSearchUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun opensExactlyOneExternalSearchPerTapAndNeverQueriesTheGuide() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened = mutableListOf<String>()
        val guide = OnlineTravelGuide { error("External search must not run the guide provider") }
        val links = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        val destination = "Málaga, España"
        val kind = TravelGuideKind.Activities
        val expected = checkNotNull(guideBrowserSearchLinks(destination, kind))
        val folder = context.noBackupFilesDir.resolve("guide-browser-links-${java.util.UUID.randomUUID()}")
        val store = SavedTravelGuideStore(folder)
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalOnlineTravelGuide provides guide,
                    LocalSavedTravelGuideStore provides store,
                    LocalUriHandler provides links,
                ) {
                    MaterialTheme { OnlineTravelGuideCard(destination, kind) }
                }
            }
            compose.runOnIdle { assertEquals(emptyList<String>(), opened) }
            compose.onNodeWithText(context.getString(R.string.guide_browser_search_google)).performClick()
            compose.runOnIdle { assertEquals(listOf(expected.google), opened) }
            compose.onNodeWithText(context.getString(R.string.guide_browser_search_reddit)).performClick()
            compose.runOnIdle { assertEquals(listOf(expected.google, expected.reddit), opened) }
        } finally {
            folder.deleteRecursively()
        }
    }
}
