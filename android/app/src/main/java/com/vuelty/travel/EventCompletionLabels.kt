package com.vuelty.travel

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.ConfigurationCompat

// Vuelty keeps feature-local language variants without declaring partially translated app locales.
internal enum class CompletionLabel(val english: Int, val hebrew: Int, val spanish: Int) {
    ORIGINAL(R.string.event_completion_original, R.string.event_completion_original_he, R.string.event_completion_original_es),
    CURRENT(R.string.event_completion_current, R.string.event_completion_current_he, R.string.event_completion_current_es),
    UNKNOWN(R.string.event_completion_unknown, R.string.event_completion_unknown_he, R.string.event_completion_unknown_es),
    CURRENT_UNKNOWN(R.string.event_completion_current_unknown, R.string.event_completion_current_unknown_he, R.string.event_completion_current_unknown_es),
    RECORDED(R.string.event_completion_recorded, R.string.event_completion_recorded_he, R.string.event_completion_recorded_es),
    PLANNED(R.string.event_completion_planned, R.string.event_completion_planned_he, R.string.event_completion_planned_es),
    NO_CLOCKS(R.string.event_completion_no_clocks, R.string.event_completion_no_clocks_he, R.string.event_completion_no_clocks_es),
    ACTUAL_SAME(R.string.event_completion_actual_same, R.string.event_completion_actual_same_he, R.string.event_completion_actual_same_es),
    ACTUAL_DATES(R.string.event_completion_actual_dates, R.string.event_completion_actual_dates_he, R.string.event_completion_actual_dates_es),
    READ_ERROR(R.string.event_completion_read_error, R.string.event_completion_read_error_he, R.string.event_completion_read_error_es),
    OPEN(R.string.event_completion_open, R.string.event_completion_open_he, R.string.event_completion_open_es),
    EDIT(R.string.event_completion_edit, R.string.event_completion_edit_he, R.string.event_completion_edit_es),
    HELP(R.string.event_completion_help, R.string.event_completion_help_he, R.string.event_completion_help_es),
    START_DATE(R.string.event_completion_start_date, R.string.event_completion_start_date_he, R.string.event_completion_start_date_es),
    START(R.string.event_completion_start, R.string.event_completion_start_he, R.string.event_completion_start_es),
    END_DATE(R.string.event_completion_end_date, R.string.event_completion_end_date_he, R.string.event_completion_end_date_es),
    END(R.string.event_completion_end, R.string.event_completion_end_he, R.string.event_completion_end_es),
    INVALID(R.string.event_completion_invalid, R.string.event_completion_invalid_he, R.string.event_completion_invalid_es),
    CLEAR(R.string.event_completion_clear, R.string.event_completion_clear_he, R.string.event_completion_clear_es),
    SAVE_ERROR(R.string.event_completion_save_error, R.string.event_completion_save_error_he, R.string.event_completion_save_error_es),
    SAVE(R.string.event_completion_save, R.string.event_completion_save_he, R.string.event_completion_save_es),
    CANCEL(R.string.event_completion_cancel, R.string.event_completion_cancel_he, R.string.event_completion_cancel_es),
}

@Composable
internal fun eventCompletionText(label: CompletionLabel, vararg values: Any): String {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val language = ConfigurationCompat.getLocales(configuration)[0]?.language
    return completionResourceText(context, label, language, values)
}

internal fun eventCompletionText(context: Context, label: CompletionLabel, vararg values: Any): String =
    completionResourceText(context, label,
        ConfigurationCompat.getLocales(context.resources.configuration)[0]?.language, values)

private fun completionResourceText(
    context: Context, label: CompletionLabel, language: String?, values: Array<out Any>,
): String {
    val id = when (language) {
        "he", "iw" -> label.hebrew
        "es" -> label.spanish
        else -> label.english
    }
    return if (values.isEmpty()) context.getString(id) else context.getString(id, *values)
}
