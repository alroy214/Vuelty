package com.vuelty.travel

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceContrastTest {
    @Test fun textRolesMeetMinimumContrastInBothThemes() {
        for (scheme in listOf(vueltyLightScheme, vueltyDarkScheme)) {
            checkContrast(scheme.onBackground, scheme.background)
            checkContrast(scheme.onSurface, scheme.surface)
            checkContrast(scheme.onSurfaceVariant, scheme.surfaceContainerHighest)
            checkContrast(scheme.onPrimary, scheme.primary)
            checkContrast(scheme.onPrimaryContainer, scheme.primaryContainer)
            checkContrast(scheme.primary, scheme.primaryContainer)
            checkContrast(scheme.secondary, scheme.background)
        }
    }

    @Test fun categoryTimesRemainLegibleOnTintedEventCards() {
        for (dark in listOf(false, true)) {
            val surface = if (dark) vueltyDarkScheme.background else vueltyLightScheme.background
            for (category in Category.entries) {
                val tint = categoryTint(category, dark)
                checkContrast(tint, tint.copy(alpha = .13f).compositeOver(surface))
            }
        }
    }

    private fun checkContrast(foreground: Color, background: Color) {
        val first = foreground.luminance()
        val second = background.luminance()
        val ratio = (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
        assertTrue("$foreground on $background has contrast $ratio", ratio >= 4.5f)
    }
}
