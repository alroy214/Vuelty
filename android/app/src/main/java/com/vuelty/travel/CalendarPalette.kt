package com.vuelty.travel

import androidx.compose.ui.graphics.Color
import java.time.LocalTime

internal val navy=VueltyColors.Background
internal val slate=VueltyColors.Line
internal val muted=VueltyColors.Secondary
internal fun Category.tint()=when(this){Category.STAY->Color(0xFF6559B5);Category.TRANSIT->Color(0xFF246EB1);Category.SIGHTSEEING->Color(0xFF087F75);Category.FOOD->Color(0xFFA95816);Category.SOCIAL->Color(0xFFA54D79);Category.OTHER->muted}
internal fun LocalTime.minutes()=hour*60+minute
