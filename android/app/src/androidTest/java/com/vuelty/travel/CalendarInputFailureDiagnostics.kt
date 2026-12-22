package com.vuelty.travel

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

// Failure-only logging; the emulator workflow already retains per-test logcat on failure.
internal fun observeCalendarInputFailure(
    point: String,
    geometry: (() -> String)? = null,
    check: () -> Unit,
) {
    try {
        check()
    } catch (failure: Throwable) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val state = runCatching {
            var summary = ""
            instrumentation.runOnMainSync {
                summary = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .joinToString(separator = " | ") { activity ->
                        val decor = activity.window.decorView
                        val insets = ViewCompat.getRootWindowInsets(decor)
                        val frame = Rect().also(decor::getWindowVisibleDisplayFrame)
                        "activity=${activity.javaClass.simpleName} windowFocus=${decor.hasWindowFocus()} " +
                            "touchMode=${decor.isInTouchMode} imeVisible=${insets?.isVisible(WindowInsetsCompat.Type.ime())} " +
                            "imeBottom=${insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom} visibleFrame=$frame"
                    }
            }
            summary.ifEmpty { "no resumed activity" }
        }.getOrElse { "window snapshot unavailable: ${it.javaClass.simpleName}" }
        val bounds = runCatching { geometry?.invoke().orEmpty() }
            .getOrElse { "geometry unavailable: ${it.javaClass.simpleName}" }
        Log.w("CalendarInputProbe", "$point: $state $bounds")
        val keys = Regex("""(?:mCurrentFocus|mFocusedApp|mInputShown|mShowRequested|mImeWindowVis|mCurMethodId)\s*=""")
        for (command in listOf("dumpsys -t 2 window", "dumpsys -t 2 input_method")) {
            runCatching {
                val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
                val matched = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().useLines {
                    it.filter(keys::containsMatchIn).take(12).map { line -> line.trim().take(240) }.toList()
                }
                Log.w("CalendarInputProbe", "$point $command: ${matched.joinToString(" | ")}")
            }.onFailure { Log.w("CalendarInputProbe", "$point $command unavailable: ${it.javaClass.simpleName}") }
        }
        throw failure
    }
}
