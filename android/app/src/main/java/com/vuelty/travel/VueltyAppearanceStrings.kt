package com.vuelty.travel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.alroy.foundation.appearance.AppearanceStrings
import com.alroy.foundation.appearance.AppearanceText

@Composable
internal fun vueltyAppearanceStrings(): AppearanceStrings {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        AppearanceStrings { key, args ->
            val id = when (key) {
                AppearanceText.THEME_APPLY_REPLACE_WALLPAPER -> R.string.shared_appearance_theme_apply_replace_wallpaper
                AppearanceText.THEME_APPLY_PALETTE -> R.string.shared_appearance_theme_apply_palette
                AppearanceText.UI_APPLY_THEME -> R.string.shared_appearance_ui_apply_theme
                AppearanceText.UI_CANCEL -> R.string.shared_appearance_ui_cancel
                AppearanceText.UI_THEME -> R.string.shared_appearance_ui_theme
                AppearanceText.UI_WALLPAPER_COLORS_REQUIRE_ANDROID_12_OR_LATER -> R.string.shared_appearance_ui_wallpaper_colors_require_android_12_or_later
                AppearanceText.UI_CUSTOM_COLORS -> R.string.shared_appearance_ui_custom_colors
                AppearanceText.THEME_SAVED_CUSTOM_COLORS -> R.string.shared_appearance_theme_saved_custom_colors
                AppearanceText.UI_ACCENT -> R.string.shared_appearance_ui_accent
                AppearanceText.UI_BACKGROUND -> R.string.shared_appearance_ui_background
                AppearanceText.UI_TEXT -> R.string.shared_appearance_ui_text
                AppearanceText.APPEARANCE_DEFAULT -> R.string.shared_appearance_appearance_default
                AppearanceText.APPEARANCE_CUSTOM -> R.string.shared_appearance_appearance_custom
                AppearanceText.UI_WALLPAPER_COLORS -> R.string.shared_appearance_ui_wallpaper_colors
                AppearanceText.PALETTE_GLACIER -> R.string.shared_appearance_palette_glacier
                AppearanceText.PALETTE_LAVENDER -> R.string.shared_appearance_palette_lavender
                AppearanceText.PALETTE_MATCHA -> R.string.shared_appearance_palette_matcha
                AppearanceText.PALETTE_MIDNIGHT -> R.string.shared_appearance_palette_midnight
                AppearanceText.PALETTE_OBSIDIAN -> R.string.shared_appearance_palette_obsidian
                AppearanceText.PALETTE_DEEP_OCEAN -> R.string.shared_appearance_palette_deep_ocean
                AppearanceText.UI_SUGGESTED_THEMES -> R.string.shared_appearance_ui_suggested_themes
                AppearanceText.DIALOG_COLOR_TITLE -> R.string.shared_appearance_dialog_color_title
                AppearanceText.UI_USE_DEFAULT -> R.string.shared_appearance_ui_use_default
                AppearanceText.UI_APPLY_COLOR -> R.string.shared_appearance_ui_apply_color
                AppearanceText.A11Y_HUE_SATURATION -> R.string.shared_appearance_a11y_hue_saturation
                AppearanceText.A11Y_BRIGHTNESS -> R.string.shared_appearance_a11y_brightness
                AppearanceText.A11Y_SELECTED_COLOR -> R.string.shared_appearance_a11y_selected_color
                AppearanceText.A11Y_ORIGINAL_COLOR -> R.string.shared_appearance_a11y_original_color
                AppearanceText.UI_HEX -> R.string.shared_appearance_ui_hex
                AppearanceText.UI_PRESET_COLORS -> R.string.shared_appearance_ui_preset_colors
                AppearanceText.A11Y_COLOR_HEX -> R.string.shared_appearance_a11y_color_hex
                AppearanceText.UI_MY_COLORS -> R.string.shared_appearance_ui_my_colors
                AppearanceText.A11Y_SAVED_COLOR_HEX -> R.string.shared_appearance_a11y_saved_color_hex
                AppearanceText.A11Y_REMOVE_SAVED_COLOR -> R.string.shared_appearance_a11y_remove_saved_color
                AppearanceText.A11Y_SAVE_COLOR -> R.string.shared_appearance_a11y_save_color
                AppearanceText.SAVED_COLOR_REMOVE_HINT -> R.string.shared_appearance_ui_hold_a_saved_color_to_remove_it
                AppearanceText.UI_RESTORE_DEFAULTS -> R.string.shared_appearance_ui_restore_defaults
                AppearanceText.UI_RESTORE_DEFAULTS_F21743C4 -> R.string.shared_appearance_ui_restore_defaults_f21743c4
                AppearanceText.DIALOG_RESET_SECTION_BODY -> R.string.shared_appearance_dialog_reset_section_body
                AppearanceText.A11Y_RESET_SECTION -> R.string.shared_appearance_a11y_reset_section
                AppearanceText.THEME_SYSTEM -> R.string.shared_appearance_theme_system
                AppearanceText.THEME_LIGHT -> R.string.shared_appearance_theme_light
                AppearanceText.THEME_DARK -> R.string.shared_appearance_theme_dark
            }
            if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
        }
    }
}
