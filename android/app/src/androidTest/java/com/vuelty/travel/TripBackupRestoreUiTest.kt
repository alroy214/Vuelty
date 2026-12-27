package com.vuelty.travel

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.alroy.foundation.appearance.PersonalPalette
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class TripBackupRestoreUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun settingsPreviewAndCancelAreReadOnlyThenConfirmationRestoresToANewTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val fixtureId = UUID.randomUUID()
        val day = LocalDate.of(2026, 12, 15)
        val title = "Synthetic trip restore fixture"
        val backup = TripBackupV1(title, "Paris", day, day, listOf(
            BackupEventV1(0, "Local plan", day, LocalTime.NOON, LocalTime.of(13, 0), Category.FOOD, null),
        ))
        val picked = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "vuelty-restore-fixture-$fixtureId.vueltybackup")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        val stores = TripTicketStores(context.noBackupFilesDir)
        val refreshStarted = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        val holdRefresh = AtomicBoolean(true)
        val pickerLaunches = AtomicInteger(0)
        try {
            checkNotNull(resolver.openOutputStream(picked)).use { it.write(TripBackupCodec.encode(backup)) }
            val dao = database.travelDao()
            // Keep the emulator's normal trip preferences and on-disk wallet unrelated to this test.
            val repository = TripRepository(dao)
            val localTrips = object : TripHomeRepository {
                override fun load() = repository.trips().also { trips ->
                    if (trips.isNotEmpty() && holdRefresh.getAndSet(false)) {
                        refreshStarted.countDown()
                        check(releaseRefresh.await(20, TimeUnit.SECONDS))
                    }
                }
                override fun create(trip: Trip) = repository.create(trip)
                override fun edit(trip: Trip) = repository.edit(trip)
                override fun delete(id: String) = repository.delete(id)
                override fun demo() = repository.demo()
            }
            val localSelection = object : TripSelection {
                override fun read(): String? = null
                override fun write(id: String?) = Unit
            }
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val request = contract.createIntent(context, input)
                        check(request.action == Intent.ACTION_OPEN_DOCUMENT)
                        check(request.type == "application/octet-stream")
                        check(request.hasCategory(Intent.CATEGORY_OPENABLE))
                        check(request.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                        if (pickerLaunches.incrementAndGet() == 1) {
                            dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                        } else {
                            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(picked))
                        }
                    }
                }
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    ViewModelProvider(activity, object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T {
                            require(modelClass == TripHomeViewModel::class.java)
                            return TripHomeViewModel(localTrips, localSelection) as T
                        }
                    })[TripHomeViewModel::class.java]
                    activity.setContent {
                        MaterialTheme {
                            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                                TripHome(activity, repository, VueltyAppearanceBindings(
                                    settings = AppearancePreferences(activity).settings,
                                    change = { error("No appearance change expected") },
                                    personalPalette = PersonalPalette(colors = emptyList(), add = {}, remove = {}),
                                    languageOptions = listOf(VueltyAppearanceOption("en", R.string.appearance_language_english)),
                                    activeLanguage = "en", selectLanguage = { error("No language change expected") },
                                ))
                            }
                        }
                    }
                }
                fun awaitCount(text: String, count: Int = 1) {
                    compose.waitUntil(12_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == count }
                }
                fun review() {
                    compose.onNodeWithText("Open trip backup").performScrollTo().performClick()
                    awaitCount("Trip backup preview")
                    awaitCount(context.getString(R.string.trip_backup_plan_counts, 1, 1))
                    compose.onNodeWithText("Review restore").performClick()
                    awaitCount("Restore as a new trip?")
                    awaitCount(context.getString(R.string.trip_backup_restore_disclosure, 1))
                }
                fun openSettings() {
                    compose.onNodeWithTag("appearance-open").performClick()
                    compose.onNodeWithTag("appearance-backup-card").performScrollTo()
                    awaitCount("Backup & restore")
                    awaitCount("Open trip backup")
                }
                fun closeSettings() {
                    compose.onNodeWithTag("appearance-settings-done").performClick()
                    awaitCount("Open trip backup", 0)
                }
                awaitCount("Your trips")
                compose.waitUntil(12_000) {
                    compose.onAllNodesWithTag("trip-home-create").fetchSemanticsNodes().size == 1
                }
                awaitCount("Open trip backup", 0)
                awaitCount("Preview trip backup", 0)
                openSettings()
                assertEquals(0, pickerLaunches.get())
                assertTrue(dao.trips().isEmpty())
                compose.onNodeWithText("Open trip backup").performScrollTo().performClick()
                assertEquals(1, pickerLaunches.get())
                awaitCount("Trip backup preview", 0)
                assertTrue(dao.trips().isEmpty())
                review()
                assertTrue(dao.trips().isEmpty())
                compose.onNodeWithText("Cancel").performClick()
                awaitCount("Restore as a new trip?", 0)
                assertTrue(dao.trips().isEmpty())

                review()
                assertTrue(dao.trips().isEmpty())
                compose.onNodeWithText("Create new trip").performClick()
                assertTrue(refreshStarted.await(12, TimeUnit.SECONDS))
                val completion = context.getString(R.string.trip_backup_restored)
                try {
                    awaitCount(completion)
                } finally {
                    releaseRefresh.countDown()
                }
                awaitCount(completion)
                closeSettings()
                awaitCount(title)
                assertEquals(3, pickerLaunches.get())
                val first = dao.trips().single()
                val saved = dao.events(first.id).single()
                assertFalse(saved.locked)
                assertEquals("Local plan", saved.title)

                openSettings()
                assertEquals(3, pickerLaunches.get())
                review()
                assertEquals(listOf(first), dao.trips())
                compose.onNodeWithText("Create new trip").performClick()
                awaitCount(completion)
                closeSettings()
                awaitCount(title, 2)
                assertEquals(4, pickerLaunches.get())
                val second = dao.trips().single { it.id != first.id }
                assertEquals(first, dao.trip(first.id))
                assertEquals(listOf(saved), dao.events(first.id))
                assertNotEquals(saved.id, dao.events(second.id).single().id)
                for (id in listOf(first.id, second.id)) {
                    assertTrue(stores.forTrip(id).list().isEmpty())
                    assertTrue(stores.notesForTrip(id).read().empty)
                    assertTrue(dao.stays(id).isEmpty())
                }
            }
        } finally {
            releaseRefresh.countDown()
            resolver.delete(picked, null, null)
            database.close()
        }
    }
}
