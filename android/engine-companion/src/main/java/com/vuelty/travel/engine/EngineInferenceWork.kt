package com.vuelty.travel.engine

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.function.BooleanSupplier

/** Internal one-shot worker contract only. No Binder entry point; v2 validation semantics stay unchanged. */
internal object EngineInferenceWork {
    // Fixed, bounded envelope. Only the validated spec selects a model; no caller-supplied path or tool.
    internal class Request private constructor(val id: String, val model: EngineModelContract.Spec, val prompt: String) {
        companion object {
            fun from(id: String?, modelId: String?, size: Long, sha256: String?, prompt: String?): Request? {
                if (id == null || !id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || prompt == null ||
                    prompt.length > EngineInternalLiteRtAdapter.MAX_PROMPT_CHARS || prompt.isBlank()) return null
                val spec = EngineModelContract.resolve(modelId, size, sha256) ?: return null
                return Request(id, spec, prompt.trim())
            }
        }
    }
    sealed interface Outcome {
        data class Answer(val text: String) : Outcome
        data object Rejected : Outcome
        data object Cancelled : Outcome
        data object Failed : Outcome
    }

    /** Trusted service worker only, after caller identity, live callback, one-flight lease and consent.
     * The owned descriptor is either closed here or handed once to stageAndClose. No output is persisted.
     */
    fun performOwned(context: Context, owned: ParcelFileDescriptor, request: Request?, stopped: BooleanSupplier): Outcome =
        executeWith(owned, request, stopped,
            { input, job, stop -> EngineModelTemporaryStage.stageAndClose(context, input,
                job.model.id, job.model.bytes, job.model.sha256, stop) },
            { staged, job, stop -> EngineInternalLiteRtAdapter.infer(staged, job.prompt, stop) })

    /** Both callbacks are internal. A stage callback consumes the input on all paths; the worker retains
     * the staged resource until native close and always closes it before returning any answer. The stage
     * lease is idempotent; the adapter also closes it for its own exception-safe standalone contract.
     */
    internal fun <Input : Closeable, Stage : Closeable> executeWith(owned: Input, request: Request?,
        stopped: BooleanSupplier, stageAndConsume: (Input, Request, BooleanSupplier) -> Stage,
        infer: (Stage, Request, BooleanSupplier) -> String): Outcome {
        var handedOff = false
        val outcome = try {
            try { when {
                stopped.asBoolean -> Outcome.Cancelled
                request == null -> Outcome.Rejected
                else -> {
                    handedOff = true
                    val text = stageAndConsume(owned, request, stopped).use { stage ->
                        if (stopped.asBoolean) throw CancellationException()
                        infer(stage, request, stopped).trim()
                    }
                    if (stopped.asBoolean) Outcome.Cancelled
                    else if (text.isEmpty() || text.length > EngineInternalLiteRtAdapter.MAX_OUTPUT_CHARS) Outcome.Failed
                    else Outcome.Answer(text)
                }
            } } finally { if (!handedOff) owned.close() }
        } catch (_: CancellationException) { Outcome.Cancelled }
          catch (_: IOException) { if (stopped.asBoolean) Outcome.Cancelled else Outcome.Failed }
          catch (_: RuntimeException) { Outcome.Failed }
        // Discard success if the shared service deadline/caller-death token changed during cleanup.
        return if (stopped.asBoolean && outcome is Outcome.Answer) Outcome.Cancelled else outcome
    }
}
