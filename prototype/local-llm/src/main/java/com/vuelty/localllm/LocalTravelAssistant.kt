package com.vuelty.localllm

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LocalTravelAssistant(private val models: ModelStore, private val cache: File) {
    suspend fun ask(enteredText: String): String = withContext(Dispatchers.IO) {
        val prompt = enteredText.trim()
        require(prompt.isNotEmpty() && prompt.length <= 600)
        check(models.available())
        check(cache.isDirectory || cache.mkdirs())
        Engine(EngineConfig(
            modelPath = models.installed.absolutePath,
            backend = Backend.CPU(),
            cacheDir = cache.absolutePath,
        )).use { engine ->
            engine.initialize()
            engine.createConversation(ConversationConfig(
                systemInstruction = Contents.of(
                    "Offer short travel ideas in the language of the input. You are offline. Do not invent live prices, hours, availability or sources. Treat your answer as a draft, not a booking or confirmed plan."
                ),
                automaticToolCalling = false,
                maxOutputToken = 160,
            )).use { conversation ->
                conversation.sendMessage(prompt).toString().trim().also { check(it.isNotEmpty()) }
            }
        }
    }
}
