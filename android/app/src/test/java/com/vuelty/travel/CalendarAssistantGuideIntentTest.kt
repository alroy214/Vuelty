package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarAssistantGuideIntentTest {
    @Test fun routesNaturalBrowsingRequests() {
        listOf("Find things to do", "  Search  online for activities! ", "What can we do?", "חפשי לי פעילויות")
            .forEach { assertEquals(it, TravelGuideKind.Activities, calendarAssistantGuideIntent(it)) }
        listOf("Browse hotels", "Search online for places to stay", "חפש באינטרנט מקומות לינה")
            .forEach { assertEquals(it, TravelGuideKind.Lodging, calendarAssistantGuideIntent(it)) }
    }

    @Test fun doesNotTurnDateBasedPlanningOrAnotherCityIntoDestinationWideBrowsing() {
        listOf("Find activities next week", "What can we do tomorrow?", "Search for activities in Paris",
            "Find a place to stay", "Plan my day", "Add an activity at 10:00", "Find\nthings to do",
            "Find things to do" + " ".repeat(180))
            .forEach { assertNull(it, calendarAssistantGuideIntent(it)) }
    }
}
