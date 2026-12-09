package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

enum class Category { STAY, TRANSIT, SIGHTSEEING, FOOD, SOCIAL, OTHER }
data class Event(val id: String = UUID.randomUUID().toString(), val title: String, val date: LocalDate, val start: LocalTime, val end: LocalTime?, val category: Category, val location: String = "", val notes: String = "", val locked: Boolean = false)
val referenceDate: LocalDate = LocalDate.of(2023, 6, 5)
fun demoEvents(): List<Event> {
    fun e(id: String, day: Long, start: String, end: String, title: String, category: Category, location: String = "", locked: Boolean = false) = Event(id, title, referenceDate.plusDays(day), LocalTime.parse(start), LocalTime.parse(end), category, location, locked = locked)
    return listOf(
        e("1",0,"10:30","11:00","Checkout",Category.STAY),e("2",0,"12:00","16:30","Train EX357",Category.TRANSIT,"Munich → Prague",true),e("3",0,"18:30","19:00","Hostel check-in",Category.STAY,"Onefam Prague"),e("4",0,"20:00","22:00","Bar crawl",Category.SOCIAL),
        e("5",1,"11:00","13:30","Old Town walking tour",Category.SIGHTSEEING),e("6",1,"14:00","15:00","Lunch",Category.FOOD),e("7",1,"15:30","18:00","Prague Castle",Category.SIGHTSEEING),e("8",1,"20:00","21:30","Hostel dinner",Category.FOOD),
        e("9",2,"11:30","14:00","Jewish Museum guided tour",Category.SIGHTSEEING),e("10",2,"18:00","18:45","Metro to O2",Category.TRANSIT),e("11",2,"19:30","22:00","Deep Purple concert",Category.SOCIAL,"O2 arena",true),
        e("12",3,"10:30","11:00","Checkout",Category.STAY),e("13",3,"13:00","17:30","Train RJ176",Category.TRANSIT,"Prague → Berlin",true),e("14",3,"18:00","18:30","Check-in",Category.STAY,"Berlin Hostel"),e("15",3,"21:00","22:00","Salsa night",Category.SOCIAL))
}
fun validate(event: Event, events: List<Event>): String? {
    if(event.title.isBlank()) return "Enter a title."
    if(event.end != null && event.end <= event.start) return "End must follow start (overnight support pending)."
    if(events.any { it.id != event.id && it.date == event.date && it.start == event.start && it.title.trim().equals(event.title.trim(),true) }) return "Possible duplicate. Edit the existing event instead."
    if(event.end != null && events.any { it.id != event.id && it.date == event.date && it.end != null && event.start < it.end && it.start < event.end }) return "This overlaps another scheduled event. Choose another time."
    return null
}
fun parseText(text: String, today: LocalDate): Event? {
    val time = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b").find(text) ?: return null
    val date = when { text.contains("tomorrow",true) -> today.plusDays(1); text.contains("today",true) -> today; else -> Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b").find(text)?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null }
    val title = text.substringBefore(time.value).replace(Regex("(?i)\\s*(tomorrow|today|\\d{4}-\\d{2}-\\d{2})\\s*(at)?\\s*$"), "").trim().replace(Regex("(?i)\\s+at$"), "")
    if(title.isBlank()) return null
    val category = when { Regex("(?i)train|flight|bus|metro").containsMatchIn(title) -> Category.TRANSIT; Regex("(?i)hostel|hotel").containsMatchIn(title) -> Category.STAY; Regex("(?i)coffee|dinner|lunch").containsMatchIn(title) -> Category.FOOD; Regex("(?i)salsa|concert|party").containsMatchIn(title) -> Category.SOCIAL; else -> Category.OTHER }
    return Event(title=title,date=date,start=LocalTime.of(time.groupValues[1].toInt(),time.groupValues[2].toInt()),end=null,category=category, location=Regex("(?i)\\bto (.+)$").find(title)?.groupValues?.get(1).orEmpty())
}
