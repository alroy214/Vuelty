package com.vuelty.travel

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression guard for blank calendar in Preview build 1231.
 * Root cause: rebuilt pager put Row Modifier.width(pageWidth * 3) inside
 * BoxWithConstraints (maxWidth = pageWidth), so Compose coerced Row to one
 * page wide, then offset(-widthPx) shifted that whole page off-screen.
 * Calendar restored exactly as before Google HorizontalPager swipe (#363). */
class CalendarNotBlankGuardTest {
    private fun mainDir(): File = listOf(
        "src/main/java/com/vuelty/travel",
        "app/src/main/java/com/vuelty/travel",
        "android/app/src/main/java/com/vuelty/travel",
    ).map(::File).firstOrNull { it.isDirectory } ?: error("source dir not found")

    @Test fun restoredPreGoogleCalendarGesturesArePresent() {
        val gestures = File(mainDir(), "CalendarGridGestures.kt")
        assertTrue(gestures.isFile)
        assertTrue(gestures.readText().contains("detectHorizontalDragGestures"))
    }

    @Test fun blankPagerPatternCannotReturn() {
        val sources = mainDir().walkTopDown().filter { it.extension == "kt" }.toList()
        assertFalse(sources.any { it.name == "CalendarHorizontalPager.kt" })
        for (source in sources) {
            val text = source.readText()
            assertFalse(source.name, text.contains("width(pageWidth * 3)"))
            assertFalse(source.name, text.contains("IntOffset(-widthPx"))
        }
    }
}
