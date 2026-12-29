package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
