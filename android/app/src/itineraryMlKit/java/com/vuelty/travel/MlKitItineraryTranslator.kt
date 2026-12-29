package com.vuelty.travel

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKit
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val ITINERARY_MLKIT_DISCLOSURE_VERSION = 1
internal data class ItineraryMlKitConsent(val ownerKey: String, val disclosureVersion: Int, val enabled: Boolean)

/** Build/release owners must separately verify all four before enabling any user operation. */
internal data class ItineraryMlKitPresentationGate(
    val mergedManifestWithoutAutoInit: Boolean = false,
    val officialAdjacentBadgeVerified: Boolean = false,
    val dataDisclosureAndHelpPublished: Boolean = false,
    val requiredDisclaimerPublished: Boolean = false,
) {
    val ready: Boolean get() = mergedManifestWithoutAutoInit && officialAdjacentBadgeVerified &&
        dataDisclosureAndHelpPublished && requiredDisclaimerPublished
}
internal enum class ItineraryMlKitModels { READY, DOWNLOAD_REQUIRED, WIFI_REQUIRED, UNAVAILABLE, SOURCE_CHANGED }

/** Test seam; the real implementation below never calls a cloud translation endpoint. */
internal interface ItineraryOnDeviceModels {
    fun initializeAfterConsent()
    fun connectedWifi(): Boolean
    suspend fun downloaded(language: ItineraryLanguage): Boolean
    suspend fun downloadOnWifi(language: ItineraryLanguage)
    fun localSession(source: ItineraryLanguage, target: ItineraryLanguage): ItineraryOnDeviceSession
}
internal interface ItineraryOnDeviceSession : AutoCloseable {
    suspend fun translate(text: String): String
}

/** One process initializer; auto-init provider is removed by manifest merge. No initialization on construction. */
private object ItineraryMlKitStartup {
    private var initialized = false
    @Synchronized fun initialize(context: Context) {
        if (!initialized) {
            MlKit.initialize(context.applicationContext)
            initialized = true
        }
    }
}
internal class GoogleItineraryOnDeviceModels(context: Context) : ItineraryOnDeviceModels {
    private val app = context.applicationContext
    override fun initializeAfterConsent() = ItineraryMlKitStartup.initialize(app)
    override fun connectedWifi(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
    private fun remote(language: ItineraryLanguage): TranslateRemoteModel {
        require(language != ItineraryLanguage.ENGLISH) // English is built into SDK.
        return TranslateRemoteModel.Builder(language.tag).build()
    }
    override suspend fun downloaded(language: ItineraryLanguage): Boolean =
        language == ItineraryLanguage.ENGLISH || RemoteModelManager.getInstance().isModelDownloaded(remote(language)).awaitLocal()
    override suspend fun downloadOnWifi(language: ItineraryLanguage) {
        require(language != ItineraryLanguage.ENGLISH && connectedWifi())
        // No downloadModelIfNeeded on translation; only this explicit, missing-model route may download.
        RemoteModelManager.getInstance().download(remote(language), DownloadConditions.Builder().requireWifi().build()).awaitLocal()
    }
    override fun localSession(source: ItineraryLanguage, target: ItineraryLanguage): ItineraryOnDeviceSession {
        require(source != target)
        val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(source.tag).setTargetLanguage(target.tag).build())
        return object : ItineraryOnDeviceSession {
            override suspend fun translate(text: String): String = client.translate(text).awaitLocal()
            override fun close() = client.close()
        }
    }
}
private suspend fun <T> Task<T>.awaitLocal(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (continuation.isActive) {
            if (task.isSuccessful) continuation.resume(task.result)
            else if (task.isCanceled) continuation.cancel()
            else continuation.resumeWithException(IllegalStateException("On-device translation unavailable"))
        }
    }
}

/** The source, owner and reviewed text set are frozen for one controller instance. No unknown/mixed language guesses.
 * UI can call eligible freely; only explicit on-tap methods initiate SDK access. Consent is read on every operation.
 */
internal class MlKitItineraryTranslator(
    private val ownerKey: String,
    private val source: ItineraryLanguageSource,
    private val currentOwnerKey: () -> String?,
    private val currentConsent: () -> ItineraryMlKitConsent?,
    private val currentSource: suspend () -> ItinerarySourceKey,
    private val presentationGate: ItineraryMlKitPresentationGate = ItineraryMlKitPresentationGate(),
    private val models: ItineraryOnDeviceModels,
) : ApprovedLocalItineraryTranslator {
    private val expected = source.fragments.associate { it.id to it.text }
    private val mutex = Mutex()
    override fun eligible(target: ItineraryLanguage): Boolean {
        val consent = currentConsent() ?: return false
        return presentationGate.ready && ownerKey.isNotBlank() && ownerKey == currentOwnerKey() && consent.ownerKey == ownerKey &&
            consent.enabled && consent.disclosureVersion == ITINERARY_MLKIT_DISCLOSURE_VERSION &&
            source.originalLanguage != null && source.originalLanguage != target && expected.isNotEmpty()
    }
    private suspend fun valid(target: ItineraryLanguage): Boolean {
        currentCoroutineContext().ensureActive()
        return eligible(target) && currentSource() == source.identity
    }
    private fun languages(target: ItineraryLanguage): List<ItineraryLanguage> =
        listOf(requireNotNull(source.originalLanguage), target).distinct().filter { it != ItineraryLanguage.ENGLISH }

    /** Call only following explicit user action. Checking models never downloads; a distinct confirmed download CTA is required. */
    suspend fun prepareModelsOnTap(target: ItineraryLanguage, confirmedDownload: Boolean = false): ItineraryMlKitModels = mutex.withLock {
        if (!eligible(target)) return@withLock ItineraryMlKitModels.UNAVAILABLE
        if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
        try {
            models.initializeAfterConsent()
            val missing = mutableListOf<ItineraryLanguage>()
            for (language in languages(target)) {
                if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
                if (!models.downloaded(language)) missing.add(language)
            }
            if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
            if (missing.isEmpty()) return@withLock ItineraryMlKitModels.READY
            if (!confirmedDownload) return@withLock ItineraryMlKitModels.DOWNLOAD_REQUIRED
            // Do not intentionally queue an offline or cellular model download.
            if (!models.connectedWifi()) return@withLock ItineraryMlKitModels.WIFI_REQUIRED
            for (language in missing) {
                if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
                if (!models.connectedWifi()) return@withLock ItineraryMlKitModels.WIFI_REQUIRED
                if (!models.downloaded(language)) {
                    if (!valid(target) || !models.connectedWifi()) return@withLock ItineraryMlKitModels.UNAVAILABLE
                    models.downloadOnWifi(language)
                }
            }
            if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
            for (language in languages(target)) {
                if (!valid(target)) return@withLock ItineraryMlKitModels.SOURCE_CHANGED
                if (!models.downloaded(language)) return@withLock ItineraryMlKitModels.DOWNLOAD_REQUIRED
            }
            if (valid(target)) ItineraryMlKitModels.READY else ItineraryMlKitModels.SOURCE_CHANGED
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ItineraryMlKitModels.UNAVAILABLE }
    }

    /** Explicit conversion callback only. No model downloads or retry. Source/owner/consent checked around each part. */
    override suspend fun translate(target: ItineraryLanguage, reviewedProse: Map<ItineraryTextId, String>): Map<ItineraryTextId, String> = mutex.withLock {
        val input = reviewedProse.toMap()
        check(input == expected && valid(target)) { "Translation scope unavailable" }
        models.initializeAfterConsent()
        for (language in languages(target)) {
            check(valid(target) && models.downloaded(language)) { "Approved model not available" }
        }
        check(valid(target)) { "Translation scope changed" }
        val session = models.localSession(requireNotNull(source.originalLanguage), target)
        try {
            val result = linkedMapOf<ItineraryTextId, String>()
            for ((id, text) in input) {
                check(valid(target)) { "Translation scope changed" }
                val translated = session.translate(text)
                check(valid(target) && translated.isNotBlank()) { "Translation unavailable" }
                result[id] = translated
            }
            check(valid(target)) { "Translation scope changed" }
            result.toMap()
        } finally { session.close() }
    }
}
