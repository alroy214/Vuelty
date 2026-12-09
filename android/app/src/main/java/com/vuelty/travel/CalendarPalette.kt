package com.vuelty.travel

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import java.time.LocalTime

internal val navy: Color @Composable get() = VueltyColors.Background
internal val slate: Color @Composable get() = VueltyColors.Line
internal val muted: Color @Composable get() = VueltyColors.Secondary

@Composable internal fun Category.tint(): Color = categoryTint(this, LocalVueltyDark.current)
internal fun categoryTint(category: Category, dark: Boolean): Color = when (category) {
    Category.STAY -> if(dark) Color(0xFFC3B8FC) else Color(0xFF6154A9)
    Category.TRANSIT -> if(dark) Color(0xFF90CCFF) else Color(0xFF1E63A3)
    Category.SIGHTSEEING -> if(dark) Color(0xFF74DFCD) else Color(0xFF086E66)
    Category.FOOD -> if(dark) Color(0xFFFFB681) else Color(0xFF984E12)
    Category.SOCIAL -> if(dark) Color(0xFFF5A9D0) else Color(0xFF98446E)
    Category.OTHER -> if(dark) vueltyDarkScheme.onSurfaceVariant else vueltyLightScheme.onSurfaceVariant
}

internal fun LocalTime.minutes()=hour*60+minute
