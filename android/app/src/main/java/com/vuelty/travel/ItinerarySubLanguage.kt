package com.vuelty.travel

import java.util.Locale

/** Second itinerary language, never the app's interface locale or a source trip. */
internal enum class ItineraryLanguage(val tag: String) {
    ENGLISH("en"), HEBREW("he"), SPANISH("es");
    companion object {
        fun fromTag(tag: String): ItineraryLanguage? {
            // Android/Java may expose the historic ISO code iw even for a BCP-47 he tag.
            val language = Locale.forLanguageTag(tag.replace('_', '-')).language.lowercase(Locale.ROOT)
            val canonical = if (language == "iw") "he" else language
            return entries.firstOrNull { it.tag == canonical }
        }
    }
}

/** Source identity must come from the same atomic canonical read as the displayed trip. */
internal data class ItinerarySourceKey(val tripUid: String, val revision: Long, val digest: String) {
    init { require(tripUid.isNotBlank() && revision >= 0 && digest.matches(Regex("[a-f0-9]{64}"))) }
}
internal data class ItineraryLanguageKey(val source: ItinerarySourceKey, val target: ItineraryLanguage)
internal data class ItineraryTextId(val eventUid: String, val field: String, val part: Int) {
    init { require(eventUid.isNotBlank() && field.isNotBlank() && part >= 0) }
}

/** The source adapter must identify safe natural-language fragments; ambiguous fields stay Literal.
 * Never give a whole unstructured title, booking, location, URL, identifier, amount, time or name to a provider.
 */
internal sealed interface ItineraryTextPart {
    val text: String
    data class Literal(override val text: String) : ItineraryTextPart
    data class ReviewedProse(val id: ItineraryTextId, override val text: String) : ItineraryTextPart {
        init { require(text.isNotBlank() && text.length <= 4096) }
    }
}
internal data class ItineraryLanguageSource(
    val identity: ItinerarySourceKey,
    val originalLanguage: ItineraryLanguage?, // null means unknown/mixed, not a guessed language.
    val fragments: List<ItineraryTextPart.ReviewedProse>,
) {
    init { require(fragments.size <= 2000 && fragments.map { it.id }.toSet().size == fragments.size && fragments.sumOf { it.text.length } <= 200000) }
}

/** Only translation overrides; never duplicate canonical events or write source fields. */
internal data class ItineraryTranslation(val key: ItineraryLanguageKey, val prose: Map<ItineraryTextId, String>) {
    fun render(parts: List<ItineraryTextPart>, current: ItinerarySourceKey): String = parts.joinToString("") { part ->
        when (part) {
            is ItineraryTextPart.Literal -> part.text
            is ItineraryTextPart.ReviewedProse -> if (key.source == current) prose[part.id] ?: part.text else part.text
        }
    }
}

/** Private cache contract. Implementations must not upload, sync, or add a second trip.
 * A stale view is never current; no eviction of historic exported documents is implied.
 */
internal interface ItineraryTranslationCache {
    fun exact(key: ItineraryLanguageKey): ItineraryTranslation?
    fun hasEarlier(source: ItinerarySourceKey, target: ItineraryLanguage): Boolean
    fun store(value: ItineraryTranslation)
}
internal class InMemoryItineraryTranslationCache : ItineraryTranslationCache {
    private val entries = linkedMapOf<ItineraryLanguageKey, ItineraryTranslation>()
    @Synchronized override fun exact(key: ItineraryLanguageKey) = entries[key]
    @Synchronized override fun hasEarlier(source: ItinerarySourceKey, target: ItineraryLanguage) = entries.keys.any {
        it.target == target && it.source.tripUid == source.tripUid && it.source != source
    }
    @Synchronized override fun store(value: ItineraryTranslation) {
        entries[value.key] = value.copy(prose = value.prose.toMap())
        while (entries.size > 12) entries.remove(entries.keys.first())
    }
}

/** Invoked only from an explicit create/refresh action. No default provider, network or download. */
internal interface ApprovedLocalItineraryTranslator {
    fun eligible(target: ItineraryLanguage): Boolean
    suspend fun translate(target: ItineraryLanguage, reviewedProse: Map<ItineraryTextId, String>): Map<ItineraryTextId, String>
}
internal enum class ItineraryLanguageState { ORIGINAL, CREATE, READY, STALE, UNAVAILABLE, NOTHING_REVIEWED }
internal data class ItineraryLanguageOffer(
    val selected: ItineraryLanguage?, val suggested: ItineraryLanguage?, val state: ItineraryLanguageState,
)
internal sealed interface ItineraryLanguageResult {
    data class Ready(val value: ItineraryTranslation) : ItineraryLanguageResult
    data object Original : ItineraryLanguageResult
    data object Unavailable : ItineraryLanguageResult
    data object NoReviewedProse : ItineraryLanguageResult
    data object InvalidResult : ItineraryLanguageResult
    data object SourceChanged : ItineraryLanguageResult
}

/** Read-only UI state; changing the app locale never invokes translation or selects a sub-language. */
internal class ItineraryLanguageController(
    private val cache: ItineraryTranslationCache,
    private val translator: ApprovedLocalItineraryTranslator? = null,
) {
    fun offer(source: ItineraryLanguageSource, selected: ItineraryLanguage?, appLocale: String): ItineraryLanguageOffer {
        val suggestion = ItineraryLanguage.fromTag(appLocale)?.takeIf { it != source.originalLanguage && it != selected }
        val state = when {
            selected == null || selected == source.originalLanguage -> ItineraryLanguageState.ORIGINAL
            validCached(source, selected) != null -> ItineraryLanguageState.READY
            source.fragments.isEmpty() -> ItineraryLanguageState.NOTHING_REVIEWED
            translator?.eligible(selected) != true -> ItineraryLanguageState.UNAVAILABLE
            cache.hasEarlier(source.identity, selected) -> ItineraryLanguageState.STALE
            else -> ItineraryLanguageState.CREATE
        }
        return ItineraryLanguageOffer(selected, suggestion, state)
    }
    fun current(source: ItineraryLanguageSource, selected: ItineraryLanguage?): ItineraryTranslation? =
        selected?.takeIf { it != source.originalLanguage }?.let { validCached(source, it) }

    private fun validCached(source: ItineraryLanguageSource, target: ItineraryLanguage): ItineraryTranslation? {
        val key = ItineraryLanguageKey(source.identity, target)
        return cache.exact(key)?.takeIf { it.key == key && validOutput(source, it.prose) }
    }

    /** Only the button handler calls this method. Caller must re-read source atomically before use/export.
     * Revision check before and after inference; do not publish a result for a newer source or silently retry.
     */
    suspend fun createOrRefreshOnTap(
        source: ItineraryLanguageSource, target: ItineraryLanguage?,
        currentSource: suspend () -> ItinerarySourceKey,
    ): ItineraryLanguageResult {
        if (target == null || target == source.originalLanguage) return ItineraryLanguageResult.Original
        if (currentSource() != source.identity) return ItineraryLanguageResult.SourceChanged
        val prior = validCached(source, target)
        if (prior != null) return ItineraryLanguageResult.Ready(prior)
        if (source.fragments.isEmpty()) return ItineraryLanguageResult.NoReviewedProse
        val local = translator?.takeIf { it.eligible(target) } ?: return ItineraryLanguageResult.Unavailable
        val input = source.fragments.associate { it.id to it.text }
        val result = try { local.translate(target, input).toMap() }
            catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
            catch (_: Exception) { return ItineraryLanguageResult.Unavailable }
        if (currentSource() != source.identity) return ItineraryLanguageResult.SourceChanged
        if (!local.eligible(target)) return ItineraryLanguageResult.Unavailable
        if (!validOutput(source, result)) return ItineraryLanguageResult.InvalidResult
        val derived = ItineraryTranslation(ItineraryLanguageKey(source.identity, target), result)
        cache.store(derived)
        return ItineraryLanguageResult.Ready(derived)
    }
    private fun validOutput(source: ItineraryLanguageSource, result: Map<ItineraryTextId, String>): Boolean =
        result.keys == source.fragments.map { it.id }.toSet() && result.values.all { value ->
            value.isNotBlank() && value.length <= 16384 && value.none { it == '\u0000' }
        } && result.values.sumOf { it.length } <= 800000
}

/** Localized trip-context labels, independent of translation-provider availability. */
internal data class ItineraryLanguageLabels(val title: String, val original: String, val create: String,
    val refresh: String, val unavailable: String, val ready: String, val nothingReviewed: String)
internal fun itineraryLanguageLabels(appLocale: String): ItineraryLanguageLabels = when (ItineraryLanguage.fromTag(appLocale)) {
    ItineraryLanguage.HEBREW -> ItineraryLanguageLabels("תת־שפה", "מקור", "צור/המר לו״ז בשפה זו",
        "עדכן את הלו״ז בשפה זו", "תרגום אינו זמין", "לו״ז מעודכן", "אין טקסט מתאים לתרגום")
    ItineraryLanguage.SPANISH -> ItineraryLanguageLabels("Idioma secundario", "Original", "Crear/convertir itinerario en este idioma",
        "Actualizar itinerario en este idioma", "Traducción no disponible", "Itinerario actualizado", "No hay texto apto para traducir")
    else -> ItineraryLanguageLabels("Secondary language", "Original", "Create/convert itinerary in this language",
        "Refresh itinerary in this language", "Translation unavailable", "Itinerary up to date", "No suitable text to translate")
}

/** A new observed source never inherits an old derived result, even if an exact cache for it happens to exist.
 * Initial opening may reuse an exact cache; subsequent mismatches require an explicit user action.
 */
internal fun translationForObservedSnapshot(previous: ItinerarySourceKey?, latest: ItinerarySourceKey,
    candidate: ItineraryTranslation?, eligible: Boolean): ItineraryTranslation? {
    if (!eligible || (previous != null && previous != latest)) return null
    return candidate?.takeIf { it.key.source == latest }
}
