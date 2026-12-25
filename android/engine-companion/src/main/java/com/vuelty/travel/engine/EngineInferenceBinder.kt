package com.vuelty.travel.engine

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import java.util.function.IntPredicate
import java.util.function.IntSupplier

/** Dormant v3 service integration. The default-off source gate is checked on every transaction. */
internal class EngineInferenceBinder(private val context: Context,
    private val gate: EngineModelValidationGate, private val worker: ExecutorService,
    private val authenticatedCaller: IntSupplier, private val currentTrustedUid: IntPredicate) : IVueltyEngineInference.Stub() {

    override fun getProtocolVersion(): Int {
        authenticatedCaller.asInt
        EngineInferenceServicePolicy.requireEnabled()
        return EngineInferenceWireContract.VERSION
    }

    override fun cancelInference(requestId: String?): Boolean {
        val uid = authenticatedCaller.asInt
        EngineInferenceServicePolicy.requireEnabled()
        return gate.cancelInference(uid, requestId)
    }

    override fun submitInference(requestId: String?, modelId: String?, declaredBytes: Long,
        declaredSha256: String?, prompt: String?, incoming: ParcelFileDescriptor?, callback: IEngineInferenceCallback?): Int {
        var duplicate: ParcelFileDescriptor? = null
        var lease: EngineModelValidationGate.Lease? = null
        var tracked: IBinder? = null
        var death: IBinder.DeathRecipient? = null
        var linked = false
        var submitted = false
        try {
            val uid = authenticatedCaller.asInt
            EngineInferenceServicePolicy.requireEnabled()
            if (Build.VERSION.SDK_INT < 30 || incoming == null || callback == null) return 1
            val request = EngineInferenceWork.Request.from(requestId, modelId, declaredBytes, declaredSha256, prompt) ?: return 1
            val callbackBinder = callback.asBinder() ?: return 1
            tracked = callbackBinder
            if (!callbackBinder.isBinderAlive) return 1
            val accepted = gate.beginInference(uid, request.id, callbackBinder) ?: return 1
            lease = accepted
            val owned = ParcelFileDescriptor.dup(incoming.fileDescriptor)
            duplicate = owned
            val dead = AtomicBoolean(false)
            val recipient = IBinder.DeathRecipient {
                dead.set(true)
                gate.cancelInference(accepted, callbackBinder)
            }
            death = recipient
            callbackBinder.linkToDeath(recipient, 0)
            linked = true
            worker.execute { runOwned(uid, request, accepted, owned, callback, callbackBinder, recipient, dead) }
            submitted = true
            return 0
        } catch (_: IOException) { return 1 }
          catch (_: RemoteException) { return 1 }
          catch (_: RejectedExecutionException) { return 1 }
        finally {
            closeQuietly(incoming)
            if (!submitted) {
                if (linked) unlinkQuietly(tracked, death)
                closeQuietly(duplicate)
                if (lease != null) gate.finishInference(lease, tracked)
            }
        }
    }

    private fun runOwned(uid: Int, request: EngineInferenceWork.Request, lease: EngineModelValidationGate.Lease,
        owned: ParcelFileDescriptor, callback: IEngineInferenceCallback, callbackBinder: IBinder,
        death: IBinder.DeathRecipient, dead: AtomicBoolean) {
        var outcome: EngineInferenceWork.Outcome = EngineInferenceWork.Outcome.Failed
        var inputHandedOff = false
        try {
            if (!EngineInferenceServicePolicy.enabled() || !currentTrustedUid.test(uid) || dead.get()) {
                gate.cancelInference(lease, callbackBinder)
            } else {
                inputHandedOff = true
                outcome = EngineInferenceWork.performOwned(context, owned, request, BooleanSupplier {
                    gate.shouldStop(lease) || dead.get() || !callbackBinder.isBinderAlive
                })
            }
        } catch (_: RuntimeException) { /* fixed typed failure; do not log prompt or errors */ }
        finally {
            if (!inputHandedOff) closeQuietly(owned)
            // Worker owns all descriptor and native resources until this completion point.
            val completion = gate.finishInference(lease, callbackBinder)
            try {
                if (EngineInferenceServicePolicy.enabled() && !dead.get() && callbackBinder.isBinderAlive && currentTrustedUid.test(uid)) {
                    val receipt = EngineInferenceWireContract.encode(request.id, completion, outcome)
                    if (receipt != null) callback.onResult(receipt.requestId, receipt.status, receipt.answer)
                }
            } catch (_: RemoteException) { /* dead callback; no retry or retained work */ }
              catch (_: RuntimeException) { /* invalid callback; no retained work */ }
            finally { unlinkQuietly(callbackBinder, death) }
        }
    }

    private fun closeQuietly(fd: ParcelFileDescriptor?) {
        try { fd?.close() } catch (_: IOException) { /* invalid/closed */ }
    }
    private fun unlinkQuietly(binder: IBinder?, death: IBinder.DeathRecipient?) {
        if (binder != null && death != null) try { binder.unlinkToDeath(death, 0) } catch (_: RuntimeException) { /* detached */ }
    }
}
