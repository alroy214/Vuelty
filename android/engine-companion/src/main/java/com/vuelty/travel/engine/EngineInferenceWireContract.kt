package com.vuelty.travel.engine

/** Review-only v3 result contract. No app sends this yet, and no service exports v3. */
internal object EngineInferenceWireContract {
    const val VERSION = 3
    const val ANSWER = 0
    const val REJECTED = 1
    const val CANCELLED = 2
    const val FAILED = 3
    data class Receipt(val requestId: String, val status: Int, val answer: String)

    /** Called only after trusted caller/callback identity, gate completion and all resource cleanup. */
    fun encode(id: String, completion: EngineModelValidationGate.InferenceCompletion,
        outcome: EngineInferenceWork.Outcome): Receipt? {
        if (!validId(id) || completion == EngineModelValidationGate.InferenceCompletion.STALE) return null
        if (completion == EngineModelValidationGate.InferenceCompletion.CANCELLED) return Receipt(id, CANCELLED, "")
        return when (outcome) {
            is EngineInferenceWork.Outcome.Answer -> if (validAnswer(outcome.text)) Receipt(id, ANSWER, outcome.text)
                else Receipt(id, FAILED, "")
            EngineInferenceWork.Outcome.Rejected -> Receipt(id, REJECTED, "")
            EngineInferenceWork.Outcome.Cancelled -> Receipt(id, CANCELLED, "")
            EngineInferenceWork.Outcome.Failed -> Receipt(id, FAILED, "")
        }
    }

    /** Strict receipt shape for a future client, after exact service signer & callback UID checks.
     * No mismatched nonce, unknown status, error text, path or oversized result accepted.
     */
    fun validReceipt(expectedId: String, id: String?, status: Int, answer: String?): Boolean {
        if (!validId(expectedId) || id != expectedId || answer == null) return false
        return when (status) {
            ANSWER -> validAnswer(answer)
            REJECTED, CANCELLED, FAILED -> answer.isEmpty()
            else -> false
        }
    }

    private fun validId(id: String) = id.matches(Regex("[A-Za-z0-9_-]{1,64}"))
    private fun validAnswer(answer: String) = answer.isNotBlank() && answer.length <= EngineInternalLiteRtAdapter.MAX_OUTPUT_CHARS
}
