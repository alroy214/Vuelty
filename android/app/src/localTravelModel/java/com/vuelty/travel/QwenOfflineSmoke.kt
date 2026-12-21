package com.vuelty.travel

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** An optional diagnostic, not a live Ask provider. No network or caller-supplied prompt. */
internal object QwenOfflineSmoke {
    private const val contextTokens = 1280
    private const val outputTokens = 16
    private const val prompt = "Reply with exactly this word and nothing else: VUELTY"

    suspend fun run(modelDir: File, cache: File): Boolean = withContext(Dispatchers.IO) {
        val artifact = QwenModelDownload.verifiedForInference(modelDir)
        ensureActive()
        check(cache.isDirectory || cache.mkdirs())
        Engine(EngineConfig(
            modelPath = artifact.absolutePath,
            backend = Backend.CPU(),
            maxNumTokens = contextTokens,
            cacheDir = cache.absolutePath,
        )).use { engine ->
            engine.initialize()
            ensureActive()
            engine.createConversation(ConversationConfig(
                automaticToolCalling = false,
                maxOutputToken = outputTokens,
            )).use { conversation ->
                val reply = conversation.sendMessage(prompt).toString()
                ensureActive()
                reply.trim().trimEnd('.', '!').equals("VUELTY", ignoreCase = true)
            }
        }
    }
}
