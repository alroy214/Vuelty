package com.vuelty.travel

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceContrastTest {
    @Test fun textAndCalendarAccentsRemainReadableInBothModes() {
        for ((dark, scheme) in listOf(false to vueltyLightScheme, true to vueltyDarkScheme)) {
            contrast(scheme.onBackground, scheme.background)
            contrast(scheme.onSurface, scheme.surface)
            contrast(scheme.onSurfaceVariant, scheme.background)
            contrast(scheme.onSurfaceVariant, scheme.surfaceVariant)
            contrast(scheme.primary, scheme.background)
            contrast(scheme.onPrimary, scheme.primary)
            contrast(scheme.onPrimaryContainer, scheme.primaryContainer)
            for (category in Category.entries) {
                val tint = categoryTint(category, dark)
                contrast(tint, scheme.surface)
                for (alpha in listOf(.23f, .25f, .40f)) {
                    for (background in listOf(scheme.background, scheme.surface)) {
                        contrast(scheme.onSurface, tint.copy(alpha = alpha).compositeOver(background))
                    }
                }
            }
        }
    }

    private fun contrast(foreground: Color, background: Color) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
        assertTrue("Contrast ${ratio} for ${foreground} on ${background}", ratio >= 4.5)
    }
}
