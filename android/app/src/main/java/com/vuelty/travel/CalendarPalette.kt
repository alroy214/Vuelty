package com.vuelty.travel

import androidx.compose.ui.graphics.Color
import java.time.LocalTime

internal val navy=VueltyColors.Background
internal val slate=VueltyColors.Line
internal val muted=VueltyColors.Secondary
internal fun Category.tint()=when(this){Category.STAY->Color(0xFFACA9FF);Category.TRANSIT->Color(0xFF83B8FF);Category.SIGHTSEEING->Color(0xFF6EDBC5);Category.FOOD->Color(0xFFFFC47D);Category.SOCIAL->Color(0xFFF0A6DD);Category.OTHER->muted}
internal fun LocalTime.minutes()=hour*60+minute
