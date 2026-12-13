package com.vuelty.travel

import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** Presentation only. Callers continue using LocalDate and ISO keys for storage and actions. */
internal class CalendarDisplayDates(
    val locale: Locale,
    shortDatePattern: String,
    yearDatePattern: String,
    shortDayPattern: String,
    longDayPattern: String,
) {
    private fun pattern(value: String) = DateTimeFormatter.ofPattern(value, locale)
        .withDecimalStyle(DecimalStyle.of(locale))

    private val shortDateLabel = pattern(shortDatePattern)
    private val yearDateLabel = pattern(yearDatePattern)
    private val shortDayLabel = pattern(shortDayPattern)
    private val longDayLabel = pattern(longDayPattern)
    private val fullDateLabel = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
        .withLocale(locale).withDecimalStyle(DecimalStyle.of(locale))

    fun shortDate(day: LocalDate): String = day.format(shortDateLabel)
    fun shortDay(day: LocalDate): String = day.format(shortDayLabel)
    fun longDay(day: LocalDate): String = day.format(longDayLabel)
    fun fullDate(day: LocalDate): String = day.format(fullDateLabel)
    fun weekday(day: LocalDate): String = day.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
    fun dayNumber(day: LocalDate): String = NumberFormat.getIntegerInstance(locale).format(day.dayOfMonth)

    fun range(first: LocalDate, last: LocalDate, showYear: Boolean = false): String {
        val crossesYear = first.year != last.year
        val firstLabel = if (crossesYear || first == last && showYear) first.format(yearDateLabel) else shortDate(first)
        if (first == last) return firstLabel
        val lastLabel = if (crossesYear || showYear) last.format(yearDateLabel) else shortDate(last)
        return "$firstLabel – $lastLabel"
    }
}
