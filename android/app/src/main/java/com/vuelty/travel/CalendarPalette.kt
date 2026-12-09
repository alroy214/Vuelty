package com.vuelty.travel

import androidx.compose.ui.graphics.Color
import java.time.LocalTime

internal val navy=Color(0xFF0F172A)
internal val slate=Color(0xFF1E293B)
internal val muted=Color(0xFF94A3B8)
internal fun Category.tint()=when(this){Category.STAY->Color(0xFF6366F1);Category.TRANSIT->Color(0xFF3B82F6);Category.SIGHTSEEING->Color(0xFF14B8A6);Category.FOOD->Color(0xFFD97706);Category.SOCIAL->Color(0xFFC026D3);Category.OTHER->muted}
internal fun LocalTime.minutes()=hour*60+minute
