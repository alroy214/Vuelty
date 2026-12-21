package com.vuelty.travel

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HostedGuideRankingTest {
    private val candidates = listOf(
        HostedGuideRanking.Candidate("Rovinj Heritage Museum", "https://en.wikipedia.org/wiki/Rovinj_Heritage_Museum"),
        HostedGuideRanking.Candidate("Church of St. Euphemia", "https://en.wikipedia.org/wiki/Church_of_St._Euphemia,_Rovinj"),
    )

    @Test fun noOptInOrInvalidSourcesNeverReachTransport() = runBlocking {
        var calls = 0
        val ranking = HostedGuideRanking { calls++; error("No request expected") }
        assertEquals(HostedGuideRanking.Outcome.Unavailable.NOT_OPTED_IN, ranking.rankAfterExplicitTap(
            false, "Rovinj", HostedGuideRanking.Category.CULTURE, candidates,
        ))
        assertEquals(HostedGuideRanking.Outcome.Unavailable.INVALID_INPUT, ranking.rankAfterExplicitTap(
            true, "Rovinj", HostedGuideRanking.Category.CULTURE,
            listOf(HostedGuideRanking.Candidate("Test", "https://en.wikipedia.org.evil.test/wiki/Rovinj")),
        ))
        assertEquals(0, calls)
    }

    @Test fun sendsOnlyBoundedPublicFactsToTheFreeRoute() = runBlocking {
        val ranking = HostedGuideRanking { body ->
            val request = JSONObject(body)
            assertEquals("openrouter/free", request.getString("model"))
            assertFalse(request.has("models"))
            assertFalse(request.has("tools"))
            assertFalse(request.has("plugins"))
            val provider = request.getJSONObject("provider")
            assertEquals("deny", provider.getString("data_collection"))
            assertEquals(true, provider.getBoolean("zdr"))
            assertEquals(0, provider.getJSONObject("max_price").getInt("completion"))
            val payload = JSONObject(request.getJSONArray("messages").getJSONObject(1).getString("content"))
            assertEquals(setOf("destination", "category", "sources"), payload.keys().asSequence().toSet())
            assertEquals("Rovinj", payload.getString("destination"))
            assertEquals(setOf("id", "title"), payload.getJSONArray("sources").getJSONObject(0).keys().asSequence().toSet())
            assertFalse(body.contains("wikipedia.org"))
            HostedGuideRanking.Reply(200, reply("2, 1"))
        }
        assertEquals(HostedGuideRanking.Outcome.Ranked(candidates.reversed()), ranking.rankAfterExplicitTap(
            true, "Rovinj", HostedGuideRanking.Category.CULTURE, candidates,
        ))
    }

    @Test fun quotaAndInventedItemsDoNotRetryOrProduceAPlan() = runBlocking {
        var calls = 0
        var response = HostedGuideRanking.Reply(429, "untrusted details")
        val ranking = HostedGuideRanking { calls++; response }
        suspend fun rank() = ranking.rankAfterExplicitTap(true, "Rovinj", HostedGuideRanking.Category.CULTURE, candidates)
        assertEquals(HostedGuideRanking.Outcome.Unavailable.QUOTA, rank())
        assertEquals(1, calls)
        for (bad in listOf("2, 2", "1, 3", "1", "1, 2, 3", "1, 2: details")) {
            response = HostedGuideRanking.Reply(200, reply(bad))
            assertEquals(HostedGuideRanking.Outcome.Unavailable.PROVIDER, rank())
        }
        assertEquals(6, calls)
    }

    private fun reply(content: String) = """{"choices":[{"finish_reason":"stop","message":{"content":"$content"}}]}"""
}
