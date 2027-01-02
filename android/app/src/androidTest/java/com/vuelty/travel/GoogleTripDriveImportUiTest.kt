package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.alroy.foundation.appearance.PersonalPalette
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** No AccountPicker or OAuth launcher action: test source menu cancel and local-data boundary only. */
@RunWith(AndroidJUnit4::class)
class GoogleTripDriveImportUiTest {
    @get:Rule val compose=createComposeRule()
    @Test fun homeHasOnlyDirectLocalImportAndGoogleIsOptionalInSettings(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val repo=TripRepository(db.travelDao())
            compose.setContent{MaterialTheme{
                TripHome(context, repo, VueltyAppearanceBindings(
                    AppearancePreferences(context).settings, change={error("Unexpected setting change")},
                    personalPalette=PersonalPalette(colors=emptyList(),add={},remove={}),
                    languageOptions=listOf(VueltyAppearanceOption("en",R.string.appearance_language_english)),
                    activeLanguage="en",selectLanguage={error("Unexpected language change")}))
            }}
            compose.waitUntil(10_000){compose.onAllNodes(androidx.compose.ui.test.hasTestTag("trip-home-import-workbook")).fetchSemanticsNodes().size==1}
            compose.onNodeWithTag("trip-home-import-workbook").assertIsDisplayed()
            compose.onNodeWithTag("trip-home-import-google").assertDoesNotExist()
            compose.onNodeWithTag("appearance-open").performClick()
            compose.onNodeWithTag("appearance-connections-card").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("trip-home-import-google").performScrollTo().performClick()
            compose.onNodeWithTag("google-trip-source-chooser").assertIsDisplayed()
            compose.onNodeWithTag("google-trip-source-cancel").performClick()
            compose.onNodeWithTag("appearance-settings-done").performClick()
            compose.onNodeWithTag("trip-home-import-workbook").assertIsDisplayed()
            compose.onNodeWithTag("trip-home-import-google").assertDoesNotExist()
            assertTrue(repo.storedTripsWithoutCleanup().isEmpty())
        }finally{db.close()}
    }

    @Test fun openingAndCancellingSourceMenuDoesNotCreateTrip(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val db=Room.inMemoryDatabaseBuilder(context,TravelDatabase::class.java).build()
        try{
            val repo=TripRepository(db.travelDao())
            compose.setContent{MaterialTheme{
                GoogleTripDriveImportEntry(context,repo,true,onWorkingChanged={},onImported={error("Unexpected import")})
            }}
            compose.onNodeWithTag("trip-home-import-google").assertIsDisplayed().performClick()
            compose.onNodeWithTag("google-trip-source-chooser").assertIsDisplayed()
            compose.onNodeWithTag("google-trip-source-cancel").assertIsDisplayed().performClick()
            compose.onNodeWithTag("trip-home-import-google").assertIsDisplayed()
            assertTrue(repo.storedTripsWithoutCleanup().isEmpty())
        }finally{db.close()}
    }
}
