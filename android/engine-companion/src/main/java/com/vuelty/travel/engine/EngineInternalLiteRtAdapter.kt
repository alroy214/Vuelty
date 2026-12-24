package com.vuelty.travel.engine

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier

/** Internal worker-only adapter. No Binder entry point, path input, persistence, or network. */
internal object EngineInternalLiteRtAdapter {
    const val MAX_PROMPT_CHARS = 600
    const val MAX_OUTPUT_CHARS = 4096
    private const val CONTEXT_TOKENS = 1280
    private const val OUTPUT_TOKENS = 160
    private const val SYSTEM = "You are a concise travel assistant. Use only the information available to you. If uncertain, say so."

    /** Consumes the authenticated, engine-private snapshot. Never accepts a caller path. */
    fun infer(lease: EngineModelTemporaryStage.Lease, prompt: String, cancelled: BooleanSupplier): String =
        inferWith(lease, prompt, cancelled, ::generate)

    // Injectable only inside this private module for deterministic lifecycle tests.
    internal fun inferWith(lease: EngineModelTemporaryStage.Lease, prompt: String,
        cancelled: BooleanSupplier, generate: (File, String, BooleanSupplier) -> String): String = lease.use {
        val started = System.nanoTime()
        val stop = BooleanSupplier {
            cancelled.asBoolean || System.nanoTime() - started >= TimeUnit.MINUTES.toNanos(2)
        }
        ensureRunning(stop)
        val question = prompt.trim()
        require(question.isNotEmpty() && prompt.length <= MAX_PROMPT_CHARS) { "Invalid prompt length" }
        val answer = generate(it.modelFile(), question, stop).trim()
        ensureRunning(stop)
        if (answer.isEmpty() || answer.length > MAX_OUTPUT_CHARS) throw IOException("Invalid generated answer")
        answer
    }

    private fun ensureRunning(stop: BooleanSupplier) {
        if (stop.asBoolean) throw CancellationException("Inference cancelled or expired")
    }

    private fun generate(file: File, prompt: String, stop: BooleanSupplier): String {
        ensureRunning(stop)
        val config = EngineConfig(modelPath = file.absolutePath, backend = Backend.CPU(),
            maxNumTokens = CONTEXT_TOKENS, cacheDir = ":nocache")
        return Engine(config).use { engine ->
            // initialize is synchronous; never claim immediate cancellation during initialization.
            engine.initialize()
            ensureRunning(stop)
            engine.createConversation(ConversationConfig(systemInstruction = Contents.of(SYSTEM),
                automaticToolCalling = false, maxOutputToken = OUTPUT_TOKENS)).use { conversation ->
                ensureRunning(stop)
                val lock = Any()
                var active = true
                val monitor = Executors.newSingleThreadScheduledExecutor { runnable ->
                    Thread(runnable, "engine-inference-cancel").apply { isDaemon = true }
                }
                try {
                    // A periodic check also handles cancellation just before synchronous send starts.
                    monitor.scheduleWithFixedDelay({
                        synchronized(lock) {
                            if (active && stop.asBoolean) {
                                try { conversation.cancelProcess() } catch (_: Exception) { /* worker still owns close */ }
                            }
                        }
                    }, 0L, 100L, TimeUnit.MILLISECONDS)
                    ensureRunning(stop)
                    val answer = conversation.sendMessage(prompt).toString()
                    ensureRunning(stop)
                    answer
                } finally {
                    // A cancel call may already be running. Never close a native conversation under it.
                    synchronized(lock) { active = false }
                    monitor.shutdownNow()
                }
            }
        }
    }
}
