package com.vuelty.travel

import android.app.LocaleManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.util.Log
import android.os.Build
import android.os.LocaleList
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.alroy.foundation.appearance.PersonalPalette
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceSettingsUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun settingsUsesFullScreenWithPersistentHeaderAndScrollableContent() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("appearance-open").performClick()
            compose.onNodeWithTag("appearance-settings-screen").assertIsDisplayed()
            compose.onNodeWithTag("appearance-settings-content").assertIsDisplayed()
            compose.onNodeWithTag("appearance-language-card").assertIsDisplayed()
            compose.onNodeWithTag("appearance-settings-done").assertIsDisplayed()
            compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
            if (context.packageName == "com.vuelty.travel.preview" || BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) {
                compose.onNodeWithTag("appearance-ai-settings-open").performScrollTo().performClick()
                compose.onNodeWithTag("ai-offline-settings").assertIsDisplayed()
                compose.onNodeWithTag("calendar-assistant-input").assertDoesNotExist()
                compose.onNodeWithTag("calendar-assistant-send").assertDoesNotExist()
                compose.onNodeWithTag("ai-offline-settings-done").performClick()
                compose.onNodeWithTag("ai-offline-settings").assertDoesNotExist()
            }
            compose.onNodeWithTag("appearance-settings-done").assertIsDisplayed().performClick()
            compose.onNodeWithTag("appearance-settings-screen").assertDoesNotExist()
            compose.onNodeWithTag("appearance-open").assertIsDisplayed()
        }
    }

    @Test fun actualPortraitSettingsDialogReachesEntireLastUpdateAction() {
        // Real Preview window, including the backup card introduced in 1224.
        assumeTrue("Preview has the final update action", context.packageName == "com.vuelty.travel.preview")
        fun displayed(tag: String, stage: String = tag) = compose.onNodeWithTag(tag).let { node ->
            val geometry = runCatching {
                node.fetchSemanticsNode().let { "size=${it.size} bounds=${it.boundsInRoot}" }
            }.getOrDefault("geometry-unavailable")
            Log.i("SettingsViewportQA", "stage=$stage tag=$tag $geometry")
            try {
                node.assertIsDisplayed()
            } catch (failure: AssertionError) {
                throw AssertionError("SettingsViewportQA stage=$stage tag=$tag $geometry not displayed", failure)
            }
        }
        val updates = context.getSharedPreferences("system_updates", 0)
        val hadAutomatic = updates.contains("automatic_update_check")
        val previousAutomatic = updates.getBoolean("automatic_update_check", false)
        // Never initiate network discovery while measuring layout; restore fixture afterward.
        check(updates.edit().putBoolean("automatic_update_check", false).commit())
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                compose.waitUntil(10_000) { context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
                scenario.onActivity { activity ->
                    assertEquals(Configuration.ORIENTATION_PORTRAIT, activity.resources.configuration.orientation)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                displayed("appearance-settings-screen", "opened-dialog")
                val header = displayed("appearance-settings-done", "initial-header")
                val initialHeader = header.fetchSemanticsNode().boundsInRoot
                val body = displayed("appearance-settings-content", "initial-body")
                val range = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                compose.onNodeWithTag("appearance-backup-card").assertExists()
                val initialMax = compose.runOnIdle { range.maxValue() }
                Log.i("SettingsViewportQA", "stage=before-scroll max=$initialMax")
                repeat(16) {
                    if (compose.runOnIdle { range.maxValue() - range.value() > 1f }) {
                        body.performTouchInput { swipeUp() }
                        compose.waitForIdle()
                    }
                }
                val remaining = compose.runOnIdle { range.maxValue() - range.value() }
                val finalMax = compose.runOnIdle { range.maxValue() }
                Log.i("SettingsViewportQA", "stage=after-scroll max=$finalMax remaining=$remaining")
                assertTrue("Physical swipes did not reach actual Settings limit: $remaining px", remaining <= 1f)
                val bodyBounds = body.fetchSemanticsNode().boundsInRoot
                Log.i("SettingsViewportQA", "stage=bottom-viewport body=$bodyBounds")
                var nativeOrigin: IntArray? = null
                var nativeVisible: Rect? = null
                if (Build.VERSION.SDK_INT >= 29) {
                    scenario.onActivity { activity ->
                        val root = checkNotNull(WindowInspector.getGlobalWindowViews().singleOrNull {
                            it !== activity.window.decorView && it.isShown && it.hasWindowFocus()
                        }) { "Expected one real focused Settings Dialog window" }
                        val origin = IntArray(2).also(root::getLocationOnScreen)
                        val visible = Rect().also(root::getWindowVisibleDisplayFrame)
                        val nativeBounds = Rect(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height)
                        Log.i("SettingsViewportQA", "stage=native-frame root=$nativeBounds visible=$visible")
                        if (Build.VERSION.SDK_INT >= 30) {
                            val metrics = activity.windowManager.currentWindowMetrics
                            val systemBars = metrics.windowInsets.getInsets(WindowInsets.Type.systemBars())
                            val cutout = metrics.windowInsets.getInsets(WindowInsets.Type.displayCutout())
                            val bars = metrics.windowInsets.getInsets(
                                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                            )
                            val safe = Rect(metrics.bounds).apply {
                                this.left += bars.left; this.top += bars.top; this.right -= bars.right; this.bottom -= bars.bottom
                            }
                            Log.i("SettingsViewportQA", "stage=native-metrics bounds=${metrics.bounds} bars=$systemBars cutout=$cutout safe=$safe")
                            assertTrue("Dialog and activity safe region do not intersect", visible.intersect(safe))
                        }
                        Log.i("SettingsViewportQA", "stage=native-safe visible=$visible")
                        nativeOrigin = origin
                        nativeVisible = visible
                    }
                }
                val button = displayed("preview-update-check", "final-update-action").assertIsEnabled()
                    .fetchSemanticsNode()
                val bottom = displayed("appearance-settings-bottom", "final-bottom-spacer").fetchSemanticsNode()
                val buttonRect = button.boundsInRoot
                val bottomRect = bottom.boundsInRoot
                val buttonSize = button.size
                val bottomSize = bottom.size
                // assertIsDisplayed allows a clipped sliver; require actual complete bounds.
                assertTrue("Last update action vertically clipped: $buttonRect vs $buttonSize",
                    buttonRect.height + 1f >= buttonSize.height)
                assertTrue("Last update action horizontally clipped: $buttonRect vs $buttonSize",
                    buttonRect.width + 1f >= buttonSize.width)
                assertTrue("Last action outside scroll viewport: $buttonRect vs $bodyBounds",
                    buttonRect.top >= bodyBounds.top - 1f && buttonRect.bottom <= bodyBounds.bottom + 1f)
                assertTrue("Bottom spacer clipped: $bottomRect vs $bottomSize",
                    bottomRect.height + 1f >= bottomSize.height && bottomRect.bottom <= bodyBounds.bottom + 1f)
                assertEquals(initialHeader, displayed("appearance-settings-done", "final-header").fetchSemanticsNode().boundsInRoot)
                Log.i("SettingsViewportQA", "remaining=$remaining body=$bodyBounds button=$buttonRect bottom=$bottomRect")
                if (Build.VERSION.SDK_INT >= 29) {
                    val inWindow = button.boundsInWindow
                    val origin = checkNotNull(nativeOrigin)
                    val visible = checkNotNull(nativeVisible)
                    val screenLeft = origin[0] + inWindow.left
                    val screenTop = origin[1] + inWindow.top
                    val screenRight = origin[0] + inWindow.right
                    val screenBottom = origin[1] + inWindow.bottom
                    Log.i("SettingsViewportQA", "safe=$visible last=[$screenLeft,$screenTop,$screenRight,$screenBottom]")
                    assertTrue("Last action is in obscured system-bar/cutout area: safe=$visible, bottom=$screenBottom",
                        screenLeft >= visible.left - 1f && screenTop >= visible.top - 1f &&
                            screenRight <= visible.right + 1f && screenBottom <= visible.bottom + 1f)
                }
                header.performClick()
                compose.onNodeWithTag("appearance-settings-screen").assertDoesNotExist()
                displayed("appearance-open", "closed-dialog")
            }
        } finally {
            check(updates.edit().apply {
                if (hadAutomatic) putBoolean("automatic_update_check", previousAutomatic)
                else remove("automatic_update_check")
            }.commit())
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactSettingsTouchScrollReachesBottomAndKeepsThemeStripIndependent() {
        for ((language, rtl) in listOf("en-US" to false, "he-IL" to true)) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val settings = AppearancePreferences(activity).settings
                    activity.setContent {
                        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 440.dp))) {
                            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(ComposeLocaleList(language))) {
                                MaterialTheme {
                                    VueltyAppearanceScreen(
                                        VueltyAppearanceBindings(settings, change = { error("No appearance change expected") },
                                            personalPalette = PersonalPalette(colors = emptyList(), add = {}, remove = {}),
                                            languageOptions = listOf(VueltyAppearanceOption("en", R.string.appearance_language_english),
                                                VueltyAppearanceOption("he", R.string.appearance_language_hebrew)),
                                            activeLanguage = if (rtl) "he" else "en", selectLanguage = { error("No language change expected") }),
                                        dismiss = {}, openAiSettings = { error("No AI settings activation expected") },
                                    )
                                }
                            }
                        }
                    }
                }
                val done = compose.onNodeWithTag("appearance-settings-done").assertIsDisplayed()
                val headerBounds = done.fetchSemanticsNode().boundsInRoot
                val body = compose.onNodeWithTag("appearance-settings-content").assertIsDisplayed()
                val vScroll = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                val strip = compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
                val hScroll = strip.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
                val (verticalBefore, horizontalBefore) = compose.runOnIdle { vScroll.value() to hScroll.value() }
                compose.runOnIdle { assertTrue("Compact theme strip must overflow horizontally", hScroll.maxValue() > 0f) }
                strip.performTouchInput { if (rtl) swipeRight() else swipeLeft() }
                compose.waitForIdle()
                compose.runOnIdle {
                    assertTrue("Horizontal theme swipe must move its own strip", hScroll.value() > horizontalBefore)
                    assertTrue("Horizontal theme swipe moved vertical settings", kotlin.math.abs(vScroll.value() - verticalBefore) <= 1f)
                }
                repeat(5) {
                    val remaining = compose.runOnIdle { vScroll.maxValue() - vScroll.value() }
                    if (remaining > 1f) {
                        body.performTouchInput { swipeUp() }
                        compose.waitForIdle()
                    }
                }
                compose.runOnIdle {
                    assertTrue("Compact settings must overflow vertically", vScroll.maxValue() > 0f)
                    assertTrue("Physical vertical swipes never reached the final settings", vScroll.maxValue() - vScroll.value() <= 1f)
                }
                val bottom = compose.onNodeWithTag("appearance-settings-bottom").assertIsDisplayed()
                assertTrue(bottom.fetchSemanticsNode().boundsInRoot.bottom <= body.fetchSemanticsNode().boundsInRoot.bottom + 1f)
                assertEquals(headerBounds, done.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
                if (context.packageName == "com.vuelty.travel.preview") {
                    compose.onNodeWithTag("automatic-update-check").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag("preview-update-check").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }

    @Test fun legacyAppearanceAndChangesSurviveActivityRelaunch() {
        val state = context.getSharedPreferences("vuelty_appearance", 0)
        val original = state.all
        val keys = listOf("dark_mode", "color_mode", "theme_mode", "appearance_accent",
            "appearance_surface", "appearance_foreground")
        state.edit().apply { keys.forEach { remove(it) } }.putBoolean("dark_mode", false).commit()
        lateinit var lightLabel: String
        lateinit var darkLabel: String
        lateinit var systemLabel: String
        lateinit var cancelLabel: String
        lateinit var applyLabel: String
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    lightLabel = activity.getString(R.string.shared_appearance_theme_light)
                    darkLabel = activity.getString(R.string.shared_appearance_theme_dark)
                    systemLabel = activity.getString(R.string.shared_appearance_theme_system)
                    cancelLabel = activity.getString(R.string.shared_appearance_ui_cancel)
                    applyLabel = activity.getString(R.string.shared_appearance_ui_apply_theme)
                    assertTrue(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithText(lightLabel).performScrollTo().assertIsSelected()
                compose.onNodeWithText(darkLabel).performScrollTo().performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("dark", AppearancePreferences(context).settings.theme.wireValue()) }
                if (Build.VERSION.SDK_INT >= 31) {
                    clickVisibleThemeTile("Wallpaper")
                    compose.onNodeWithTag("theme-Wallpaper").assertIsSelected()
                    compose.runOnIdle { assertTrue(AppearancePreferences(context).settings.dynamic) }
                }
                clickVisibleThemeTile("Glacier")
                compose.onNodeWithText(cancelLabel).performClick()
                compose.runOnIdle { assertNull(AppearancePreferences(context).settings.appearance.accent) }
                clickVisibleThemeTile("Glacier")
                compose.onNodeWithText(applyLabel).performClick()
                compose.runOnIdle {
                    val saved = AppearancePreferences(context).settings
                    assertEquals(0xff245da4.toInt(), saved.appearance.accent)
                    assertFalse(saved.dynamic)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertFalse(WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .isAppearanceLightStatusBars)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.onNodeWithText(darkLabel).performScrollTo().assertIsSelected()
                compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("theme-Glacier").performScrollTo().assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText(systemLabel).performScrollTo().performClick().assertIsSelected()
                compose.runOnIdle { assertEquals("system", AppearancePreferences(context).settings.theme.wireValue()) }
            }
        } finally {
            val editor = state.edit()
            for (key in keys) {
                when (val value = original[key]) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    is Int -> editor.putInt(key, value)
                    else -> editor.remove(key)
                }
            }
            editor.commit()
        }
    }

    @Test fun appLanguageChangesHomeTextAndDirectionAndSurvivesReopen() {
        val originalTag = currentVueltyLanguage(context)
        val nativeLocales = if (Build.VERSION.SDK_INT >= 33) {
            checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales
        } else null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                chooseLanguage("he")
                waitForTitle("הטיולים שלך")
                scenario.onActivity { activity ->
                    assertEquals(View.LAYOUT_DIRECTION_RTL, activity.resources.configuration.layoutDirection)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForTitle("הטיולים שלך")
                chooseLanguage("es", expectedCurrent = "he" to "עברית")
                waitForTitle("Tus viajes")
                scenario.onActivity { activity ->
                    assertEquals(View.LAYOUT_DIRECTION_LTR, activity.resources.configuration.layoutDirection)
                }
                chooseLanguage("en", expectedCurrent = "es" to "Español")
                waitForTitle("Your trips")
                chooseLanguage("system", expectedCurrent = "en" to "English")
                compose.waitUntil(10_000) { currentVueltyLanguage(context).isEmpty() }
            }
        } finally {
            if (Build.VERSION.SDK_INT >= 33) {
                checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales = nativeLocales ?: LocaleList.getEmptyLocaleList()
            } else {
                AppearancePreferences(context).languageTag = originalTag
            }
        }
    }

    @Test fun hebrewManualColorsPersistSeparatelyAndResetAfterReopen() {
        val originalTag = currentVueltyLanguage(context)
        val nativeLocales = if (Build.VERSION.SDK_INT >= 33) {
            checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales
        } else null
        val prefs = context.getSharedPreferences("vuelty_appearance", 0)
        val keys = listOf("dark_mode", "color_mode", "theme_mode", "appearance_accent",
            "appearance_surface", "appearance_foreground")
        val original = prefs.all
        prefs.edit().apply { keys.forEach { remove(it) } }.commit()
        val colors = listOf(
            R.string.shared_appearance_ui_accent to "3B82F6",
            R.string.shared_appearance_ui_background to "0F172A",
            R.string.shared_appearance_ui_text to "CBD5E1",
        )
        fun assertPalette(manual: Boolean) {
            val saved = AppearancePreferences(context).settings
            assertFalse(saved.dynamic)
            val values = listOf(saved.appearance.accent, saved.appearance.surface, saved.appearance.foreground)
            assertEquals(
                colors.map { (_, hex) -> if (manual) (0xff000000L or hex.toLong(16)).toInt() else null },
                values,
            )
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                chooseLanguage("he")
                waitForTitle("הטיולים שלך")
                lateinit var labels: List<Pair<String, String>>
                lateinit var apply: String
                scenario.onActivity { activity ->
                    assertEquals(View.LAYOUT_DIRECTION_RTL, activity.resources.configuration.layoutDirection)
                    apply = activity.getString(R.string.shared_appearance_ui_apply_color)
                    labels = colors.map { (id, hex) ->
                        activity.getString(id) to activity.getString(R.string.shared_appearance_a11y_color_hex, hex)
                    }
                }
                compose.onNodeWithTag("appearance-open").performClick()
                if (Build.VERSION.SDK_INT >= 31) {
                    clickVisibleThemeTile("Wallpaper")
                    compose.runOnIdle { assertTrue(AppearancePreferences(context).settings.dynamic) }
                }
                labels.forEach { (label, preset) ->
                    compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
                    compose.onNodeWithContentDescription(preset).performScrollTo().assertIsDisplayed().performClick()
                    compose.onNodeWithText(apply).assertIsDisplayed().performClick()
                }
                compose.runOnIdle { assertPalette(manual = true) }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForTitle("הטיולים שלך")
                lateinit var reset: String
                lateinit var confirm: String
                scenario.onActivity { activity ->
                    val section = activity.getString(R.string.shared_appearance_ui_theme)
                    reset = activity.getString(R.string.shared_appearance_a11y_reset_section, section)
                    confirm = activity.getString(R.string.shared_appearance_ui_restore_defaults_f21743c4)
                }
                compose.onNodeWithTag("appearance-open").performClick()
                compose.runOnIdle { assertPalette(manual = true) }
                compose.onNodeWithContentDescription(reset).performScrollTo().assertIsDisplayed().performClick()
                compose.onNodeWithText(confirm).assertIsDisplayed().performClick()
                compose.runOnIdle { assertPalette(manual = false) }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForTitle("הטיולים שלך")
                compose.runOnIdle { assertPalette(manual = false) }
            }
        } finally {
            prefs.edit().apply {
                for (key in keys) {
                    when (val value = original[key]) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
            if (Build.VERSION.SDK_INT >= 33) {
                checkNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales =
                    nativeLocales ?: LocaleList.getEmptyLocaleList()
            } else {
                AppearancePreferences(context).languageTag = originalTag
            }
        }
    }

    private fun clickVisibleThemeTile(name: String) {
        // First scroll the dialog vertically to the strip, then scroll the strip horizontally.
        // Scrolling only to the child finds its nearest (horizontal) ancestor and leaves it clipped.
        compose.onNodeWithTag("suggested-themes-strip").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("theme-$name").performScrollTo().assertIsDisplayed().performClick()
    }

    private fun chooseLanguage(tag: String, expectedCurrent: Pair<String, String>? = null) {
        compose.onNodeWithTag("appearance-open").performClick()
        compose.onNodeWithTag("appearance-settings-screen").assertIsDisplayed()
        compose.onNodeWithTag("appearance-settings-done").assertIsDisplayed()
        compose.onNodeWithTag("appearance-language-card").assertIsDisplayed()
        compose.onNodeWithTag("appearance-language-$tag").assertDoesNotExist()
        val picker = compose.onNodeWithTag("appearance-language-picker").performScrollTo()
        expectedCurrent?.let { (_, label) -> picker.assertTextContains(label) }
        picker.performClick()
        expectedCurrent?.let { (selectedTag, _) ->
            compose.onNodeWithTag("appearance-language-$selectedTag").assertIsSelected()
        }
        compose.onNodeWithTag("appearance-language-$tag").assertIsDisplayed().performClick()
    }

    private fun waitForTitle(title: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
