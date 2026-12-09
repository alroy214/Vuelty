package com.vuelty.travel

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appearance = AppearancePreferences(this)
        setSystemBars(appearance.darkMode)
        setContent {
            var darkMode by remember { mutableStateOf(appearance.darkMode) }
            VueltyTheme(dark = darkMode) {
                TripHome(this, darkMode) { enabled ->
                    appearance.darkMode = enabled
                    darkMode = enabled
                    setSystemBars(enabled)
                }
            }
        }
    }

    private fun setSystemBars(darkMode: Boolean) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkMode },
            navigationBarStyle = SystemBarStyle.auto(0xE6FFFFFF.toInt(), 0x801B1B1B.toInt()) { darkMode },
        )
    }
}
