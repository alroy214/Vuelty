package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TripDestinationEditorUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun newTripPreferencesAreOptionalAndRetainEditsWhileCollapsed() {
        val start = LocalDate.of(2026, 12, 11)
        val draft = Trip(title = "", destinations = "Nantes, France", start = start, end = start.plusDays(2))
        val saved = mutableListOf<Trip>()
        lateinit var clearEditorFocus: () -> Unit
        compose.setContent {
            val focusManager: FocusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            SideEffect {
                clearEditorFocus = {
                    focusManager.clearFocus(force = true)
                    keyboard?.hide()
                }
            }
            MaterialTheme {
                TripEditor(draft, busy = false, onDismiss = {}, onSave = { saved += it }, externalError = "")
            }
        }
        val interests = "Interests (optional)"
        fun togglePreferences(expectExpanded: Boolean) {
            compose.runOnIdle { clearEditorFocus() }
            val toggle = compose.onNodeWithText("Trip preferences (optional)")
            // Focus clearing can resize or re-scroll the viewport after the first scroll.
            // Wait for the actual control to be visible; do not click an off-screen node.
            compose.waitUntil(5_000) {
                toggle.performScrollTo()
                toggle.isDisplayed()
            }
            toggle.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(interests).fetchSemanticsNodes().isNotEmpty() == expectExpanded
            }
        }
        compose.onNodeWithText(interests).assertDoesNotExist()
        compose.onNodeWithText("Trip name").performScrollTo().performTextReplacement("Nantes weekend")
        togglePreferences(expectExpanded = true)
        compose.onNodeWithText(interests).performScrollTo().assertIsDisplayed().performTextReplacement("Museums")
        togglePreferences(expectExpanded = false)
        compose.onNodeWithText(interests).assertDoesNotExist()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText("Open trip calendar").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(draft.copy(title = "Nantes weekend", interests = "Museums")), saved)
        }
    }

    @Test fun blankTripNameUsesTheTrimmedDestinationOnlyOnSave() {
        val start = LocalDate.of(2026, 12, 11)
        val draft = Trip(title = "", destinations = "  Nantes, France  ", start = start, end = start.plusDays(2))
        val saved = mutableListOf<Trip>()
        compose.setContent {
            MaterialTheme {
                TripEditor(draft, busy = false, onDismiss = {}, onSave = { saved += it }, externalError = "")
            }
        }
        compose.onNodeWithText("Trip name").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText("Open trip calendar").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(draft.copy(title = "Nantes, France", destinations = "Nantes, France")), saved)
        }
    }

    @Test fun datePickerRequiresExplicitTripSave() {
        val start = LocalDate.of(2026, 12, 11)
        val draft = Trip(title = "Nantes weekend", destinations = "Nantes, France", start = start, end = start.plusDays(2))
        val saved = mutableListOf<Trip>()
        compose.setContent {
            MaterialTheme {
                TripEditor(draft, busy = false, onDismiss = {}, onSave = { saved += it }, externalError = "")
            }
        }
        compose.onNodeWithContentDescription("Choose start date").performScrollTo().performClick()
        compose.onNodeWithTag("trip-date-cancel").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Choose end date").performScrollTo().performClick()
        compose.onNodeWithTag("trip-date-confirm").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithText("Open trip calendar").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(draft), saved) }
    }

    @Test fun shortcutFillsOnlyAfterTapAndOtherDestinationsStayEditable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val label = context.getString(R.string.trip_destinations_label)
        val helper = context.getString(R.string.trip_use_paris_france)
        val edits = mutableListOf<String>()

        compose.setContent {
            MaterialTheme {
                var text by remember { mutableStateOf("") }
                Column {
                    TripDestinationField(text, enabled = true) { next -> text = next; edits += next }
                }
            }
        }
        compose.onNodeWithText(helper).assertIsDisplayed()
        compose.runOnIdle { assertTrue(edits.isEmpty()) }
        compose.onNodeWithText(helper).performClick()
        compose.runOnIdle {
            assertEquals(listOf(parisFranceDestination), edits)
            assertTrue(isExplicitParisFranceDestination(edits.last()))
        }
        compose.onNodeWithText(parisFranceDestination).performTextReplacement("Paris, Texas")
        compose.runOnIdle {
            assertEquals("Paris, Texas", edits.last())
            assertFalse(isExplicitParisFranceDestination(edits.last()))
        }
        assertTrue(compose.onAllNodesWithText(helper).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(label).assertIsDisplayed()
    }
}
