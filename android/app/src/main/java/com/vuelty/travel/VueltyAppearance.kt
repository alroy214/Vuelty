package com.vuelty.travel

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val localDarkAppearance = staticCompositionLocalOf { false }

internal val vueltyLightScheme=lightColorScheme(
    primary=Color(0xFF006F74),onPrimary=Color.White,
    primaryContainer=Color(0xFFD6F0ED),onPrimaryContainer=Color(0xFF203C40),
    surfaceContainer=Color(0xFFEDF5F4),surfaceContainerHigh=Color(0xFFEDF5F4),surfaceContainerHighest=Color(0xFFEDF5F4),
    background=Color(0xFFF7FAF9),onBackground=Color(0xFF203C40),
    surface=Color.White,onSurface=Color(0xFF203C40),
    surfaceVariant=Color(0xFFEDF5F4),onSurfaceVariant=Color(0xFF4B6669),
    outline=Color(0xFF6E8587),outlineVariant=Color(0xFFD9E5E4),
    secondary=Color(0xFF984C25),onSecondary=Color.White,
    error=Color(0xFFB3261E)
)
internal val vueltyDarkScheme=darkColorScheme(
    primary=Color(0xFF79DAD2),onPrimary=Color(0xFF003733),
    primaryContainer=Color(0xFF214443),onPrimaryContainer=Color(0xFFE0F7F3),
    surfaceContainer=Color(0xFF1C2B2D),surfaceContainerHigh=Color(0xFF253538),surfaceContainerHighest=Color(0xFF2F4042),
    background=Color(0xFF101B1D),onBackground=Color(0xFFE1EFEE),
    surface=Color(0xFF142224),onSurface=Color(0xFFE1EFEE),
    surfaceVariant=Color(0xFF233637),onSurfaceVariant=Color(0xFFB3C8C9),
    outline=Color(0xFF80999B),outlineVariant=Color(0xFF35494A),
    secondary=Color(0xFFFFB78D),onSecondary=Color(0xFF502509),
    error=Color(0xFFFFB4AB)
)

@Composable
internal fun VueltyAppearance(
    dark: Boolean,
    scheme: ColorScheme = if (dark) vueltyDarkScheme else vueltyLightScheme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(localDarkAppearance provides dark) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

@Composable
internal fun Category.tint(): Color = categoryTint(this, localDarkAppearance.current)

internal fun categoryTint(category: Category, dark: Boolean): Color = when (category) {
    Category.STAY -> if (dark) Color(0xFFC3B8FC) else Color(0xFF6154A9)
    Category.TRANSIT -> if (dark) Color(0xFF90CCFF) else Color(0xFF1E63A3)
    Category.SIGHTSEEING -> if (dark) Color(0xFF74DFCD) else Color(0xFF086E66)
    Category.FOOD -> if (dark) Color(0xFFFFB681) else Color(0xFF984E12)
    Category.SOCIAL -> if (dark) Color(0xFFF5A9D0) else Color(0xFF98446E)
    Category.OTHER -> if (dark) vueltyDarkScheme.onSurfaceVariant else vueltyLightScheme.onSurfaceVariant
}
