package com.vuelty.travel

import android.app.UiAutomation
import android.content.ContentValues
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 35)
class NativeIcsPickerSmokeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun localFilesPickerReturnsSelectedCalendarToInstalledVuelty() {
        assumeTrue("Only run when the native picker smoke is explicitly enabled",
            InstrumentationRegistry.getArguments().getString("nativeIcsPicker") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val fileName = "Vuelty picker proof.ics"
        val day = LocalDate.of(2026, 12, 11)
        val trip = Trip("native-picker-ics", "Disposable native picker trip", "Paris, France", day, day)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/calendar")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        val database = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val contents = listOf(
                "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Vuelty disposable test//EN", "BEGIN:VEVENT",
                "UID:fixture-only", "DTSTAMP:20261201T120000Z", "DTSTART:20261211T101500Z",
                "DTEND:20261211T110000Z", "SUMMARY:Native picker appointment", "END:VEVENT", "END:VCALENDAR",
            ).joinToString("\r\n", postfix = "\r\n")
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(contents.toByteArray()) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null, null) == 1)
            val dao = database.travelDao()
            val booking = EventRow(trip.id, "locked-fixture", "Confirmed fixture row", day.toString(), "12:00", "13:00",
                Category.TRANSIT.name, "", "Keep", true, "1|${day}T12:00|UTC|Z|${day}T13:00|UTC|Z")
            dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), day.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(booking), emptyList())
            val repository = TripRepository(dao)
            val scenario = ActivityScenario.launch(ComponentActivity::class.java)
            try {
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            // Normal registry owner and resolver. No substitute activity result is installed.
                            TripCalendar(activity, repository, trip, onTrips = {})
                        }
                    }
                }
                val automation = instrumentation.uiAutomation
                fun label(id: Int) = compose.onNodeWithText(context.getString(id))
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText("Import").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Import").performClick()
                label(R.string.booking_ics_pick).performScrollTo().performClick()
                pickFromRealDocumentsUi(automation, fileName)
                compose.waitUntil(timeoutMillis = 12_000) {
                    compose.onAllNodesWithText(context.getString(R.string.booking_ics_source))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                label(R.string.booking_ics_source).performScrollTo().assertIsDisplayed()
                assertTrue(resolver.persistedUriPermissions.none { it.uri == uri })
                label(R.string.booking_text_review_add).performScrollTo().performClick()
                val details = context.getString(R.string.booking_text_confirm_details, trip.title,
                    "Native picker appointment", day.toString(), "10:15", "11:00", "UTC")
                compose.onNodeWithText(details).assertIsDisplayed()
                label(R.string.booking_text_confirm_cancel).performClick()
                assertEquals(listOf(booking), dao.events(trip.id))
                assertEquals(0L, dao.trip(trip.id)?.revision)
                android.util.Log.i("VueltyIcsPicker", "Actual Android DocumentsUI file selection returned the local .ics to native review; Cancel left Room unchanged")
            } finally {
                scenario.close()
            }
        } finally {
            database.close()
            resolver.delete(uri, null, null)
        }
    }

    private fun pickFromRealDocumentsUi(automation: UiAutomation, fileName: String) {
        val deadline = SystemClock.elapsedRealtime() + 16_000
        var navOpened = false
        var downloadsOpened = false
        var lastState = "no accessibility root"
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = automation.rootInActiveWindow
            if (root != null) {
                val pkg = root.packageName.toString().lowercase(Locale.ROOT)
                lastState = pkg
                if (pkg == "com.android.documentsui" || pkg == "com.google.android.documentsui") {
                    val target = findNode(root) { it.text?.toString() == fileName }
                    if (target != null && clickWithinParents(target)) {
                        android.util.Log.i("VueltyIcsPicker", "Selected disposable Download in $pkg")
                        return
                    }
                    if (!downloadsOpened) {
                        val downloads = findNode(root) { it.text?.toString() == "Downloads" }
                        if (navOpened && downloads != null && clickWithinParents(downloads)) {
                            downloadsOpened = true
                        } else if (!navOpened) {
                            val nav = findNode(root) {
                                it.contentDescription?.toString()?.lowercase(Locale.ROOT) in
                                    setOf("show roots", "show locations", "open navigation drawer") ||
                                    it.viewIdResourceName?.endsWith(":id/toolbar_nav") == true
                            }
                            if (nav != null) navOpened = clickWithinParents(nav)
                        }
                    }
                }
            }
            SystemClock.sleep(200)
        }
        error("Actual DocumentsUI did not expose the disposable Downloads file; active package=$lastState")
    }

    private fun findNode(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (index in 0 until node.childCount) {
            val matchInChild = node.getChild(index)?.let { findNode(it, match) }
            if (matchInChild != null) return matchInChild
        }
        return null
    }

    private fun clickWithinParents(start: AccessibilityNodeInfo): Boolean {
        var node: AccessibilityNodeInfo? = start
        repeat(5) {
            val current = node ?: return false
            if (current.isClickable && current.isEnabled && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            node = current.parent
        }
        return false
    }
}
