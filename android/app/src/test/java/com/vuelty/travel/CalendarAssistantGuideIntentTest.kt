package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarAssistantGuideIntentTest {
    @Test fun routesNaturalBrowsingRequests() {
        listOf("Find things to do", "  Search  online for activities! ", "What can we do?", "חפשי לי פעילויות")
            .forEach { assertEquals(it, TravelGuideKind.Activities, calendarAssistantGuideIntent(it)) }
        listOf("Browse hotels", "Search online for places to stay", "חפש באינטרנט מקומות לינה",
            "Find me a hotel", "Find a place to stay", "Where can I sleep?", "תציע לי מקום לישון", "איפה אפשר לישון?")
            .forEach { assertEquals(it, TravelGuideKind.Lodging, calendarAssistantGuideIntent(it)) }
    }

    @Test fun doesNotTurnDateBasedPlanningOrAnotherCityIntoDestinationWideBrowsing() {
        listOf("Find activities next week", "What can we do tomorrow?", "Search for activities in Paris",
            "Find a place to stay tomorrow", "Find me a hotel in Paris", "Where can I sleep tonight?",
            "תמצא לי מלון בפריז", "Plan my day", "Add an activity at 10:00", "Find\nthings to do",
            "Find things to do" + " ".repeat(180))
            .forEach { assertNull(it, calendarAssistantGuideIntent(it)) }
    }
}
