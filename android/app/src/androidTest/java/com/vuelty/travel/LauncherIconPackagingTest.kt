package com.vuelty.travel

import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherIconPackagingTest {
    @Test
    fun installedApplicationDeclaresTheExpectedLauncherLayers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val iconId = context.applicationInfo.icon
        assertEquals(R.mipmap.ic_launcher, iconId)
        val icon = context.getDrawable(iconId)
        assertNotNull(icon)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertTrue(icon is AdaptiveIconDrawable)
            val adaptive = icon as AdaptiveIconDrawable
            assertNotNull(adaptive.background)
            assertNotNull(adaptive.foreground)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertNotNull(adaptive.monochrome)
            }
        }
    }
}
