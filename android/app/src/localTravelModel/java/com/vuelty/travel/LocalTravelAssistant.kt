package com.vuelty.travel

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class LocalTravelAssistant(
    private val models: ModelStore,
    private val cache: File,
    private val qwenContext: Boolean = false,
) {
    suspend fun ask(enteredText: String): String = generate(enteredText.trim(), false)

    fun grounded(): GroundedTravelAssistant = GroundedTravelAssistant { generate(it, true) }

    suspend fun requestsSearch(question: String): Boolean {
        val prompt = "Does this travel question need current or destination-specific sources? Reply SEARCH or OFFLINE only. Question: " + question.take(550)
        return modelRequestsOnlineSearch(generate(prompt, false, true))
    }

    private suspend fun generate(prompt: String, grounded: Boolean, deciding: Boolean = false): String = withContext(Dispatchers.IO) {
        require(prompt.isNotEmpty() && prompt.length <= (if (grounded || deciding) 2_600 else 600))
        val artifact = models.verifiedForUse { ensureActive() }
        ensureActive()
        check(cache.isDirectory || cache.mkdirs())
        val config = if (qwenContext) EngineConfig(
            modelPath = artifact.absolutePath,
            backend = Backend.CPU(),
            maxNumTokens = 1280,
            cacheDir = cache.absolutePath,
        ) else EngineConfig(
            modelPath = artifact.absolutePath,
            backend = Backend.CPU(),
            cacheDir = cache.absolutePath,
        )
        Engine(config).use { engine ->
            engine.initialize()
            ensureActive()
            engine.createConversation(ConversationConfig(
                systemInstruction = Contents.of(
                    if (deciding) "Classify the question; reply exactly SEARCH or OFFLINE. Do not answer the question." else if (grounded) "Use only the supplied evidence records. Follow the requested output format. Do not include links or unsupported facts." else
                        "Offer short travel ideas in the language of the input. You are offline. Do not invent live prices, hours, availability or sources. Treat your answer as a draft, not a booking or confirmed plan."
                ),
                automaticToolCalling = false,
                maxOutputToken = 160,
            )).use { conversation ->
                conversation.sendMessage(prompt).toString().trim().also {
                    ensureActive()
                    check(it.isNotEmpty())
                }
            }
        }
    }
}
