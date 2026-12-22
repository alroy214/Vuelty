package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuideBrowserSearchUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewsOnlyTheEnteredCityAndOpensOneUriPerExplicitTap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened = mutableListOf<String>()
        val guide = OnlineTravelGuide { error("External search must not run the guide provider") }
        val links = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        val kind = TravelGuideKind.Activities
        val expected = checkNotNull(guideBrowserSearchLinks("Málaga", kind))
        val folder = context.noBackupFilesDir.resolve("guide-browser-links-" + java.util.UUID.randomUUID())
        val store = SavedTravelGuideStore(folder)
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalOnlineTravelGuide provides guide,
                    LocalSavedTravelGuideStore provides store,
                    LocalUriHandler provides links,
                ) {
                    MaterialTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            OnlineTravelGuideCard("Dublin, synthetic booking reference", kind)
                        }
                    }
                }
            }
            compose.onNodeWithTag("guide-browser-search-toggle").performClick()
            compose.onNodeWithTag("guide-browser-search-query").assertDoesNotExist()
            val city = compose.onNodeWithTag("guide-browser-search-city")
            city.performTextReplacement("Málaga, synthetic note")
            compose.onNodeWithTag("guide-browser-search-google").assertDoesNotExist()
            city.performTextReplacement("Málaga")
            compose.onNodeWithText(context.getString(R.string.guide_browser_search_query, expected.query)).assertExists()
            compose.runOnIdle { assertEquals(emptyList<String>(), opened) }
            compose.onNodeWithTag("guide-browser-search-google").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(expected.google), opened) }
            compose.onNodeWithTag("guide-browser-search-reddit").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(expected.google, expected.reddit), opened) }
        } finally {
            folder.deleteRecursively()
        }
    }
}
