package com.vuelty.travel

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only the explicitly opted-in Preview review source set sees this entry. */
internal fun itineraryLanguageFeatureAvailable() = true

/** React to canonical trip table changes while TripHome is mounted, never polling. */
@Composable internal fun ItineraryLanguageCacheCleanup(context: Context) {
    LaunchedEffect(context) {
        val db = TravelDatabase.get(context)
        val store = PrivateItineraryLanguageStore(File(context.noBackupFilesDir, "itinerary-language"))
        try {
            db.invalidationTracker.createFlow("trips", emitInitialState = true).collect {
                withContext(Dispatchers.IO) {
                    // Full DAO query; never treat a filtered or failed read as an empty live set.
                    try { store.pruneForLiveTrips(db.travelDao().trips().map { it.id }.toSet()) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Private cache remains bounded on every write. */ }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* No canonical data is touched on failure. */ }
    }
}
// Do not change these gates until official unmodified badge, disclaimer, listing and merged manifest are verified.
private val tripLanguagePresentation = ItineraryMlKitPresentationGate()
@Composable private fun officialTripLanguageBadge(): Painter? = null

private data class LanguageTripView(
    val snapshot: TripTimelineSnapshot, val choice: ItineraryTripLanguageChoice, val owner: String,
    val source: ItineraryLanguageSource, val translator: MlKitItineraryTranslator, val controller: ItineraryLanguageController,
    val offer: ItineraryLanguageOffer, val derived: ItineraryTranslation?, val eligible: Boolean,
)
private data class LanguageTripLabels(val source: String, val unset: String, val refresh: String, val close: String,
    val error: String, val convertScope: String, val disable: String, val locked: String, val unavailable: String)
private fun tripLanguageLabels(locale: String) = when (ItineraryLanguage.fromTag(locale)) {
    ItineraryLanguage.HEBREW -> LanguageTripLabels("שפת המקור", "לא נקבעה", "רענן לו״ז", "סגור", "לא ניתן לטעון את הלו״ז", "רק כותרות כלליות מתאימות לתרגום כרגע. שמות מקומות, הערות ופריטים נעולים נשארים כפי שהם.", "כבה תרגום", "נעול", "תרגום לא זמין")
    ItineraryLanguage.SPANISH -> LanguageTripLabels("Idioma original", "Sin definir", "Actualizar itinerario", "Cerrar", "No se pudo cargar el itinerario", "Por ahora solo se traducen títulos genéricos. Los nombres, notas y elementos bloqueados mantienen el original.", "Desactivar traducción", "Bloqueado", "Traducción no disponible")
    else -> LanguageTripLabels("Source language", "Not set", "Refresh itinerary", "Close", "Could not load itinerary", "Only generic activity titles can be translated for now. Place names, notes and locked items remain unchanged.", "Disable translation", "Locked", "Translation unavailable")
}
private fun ItineraryLanguage.displayLabel() = when (this) {
    ItineraryLanguage.ENGLISH -> "English"
    ItineraryLanguage.HEBREW -> "עברית"
    ItineraryLanguage.SPANISH -> "Español"
}
private fun Category.languageLabel(language: ItineraryLanguage?) = when (language) {
    ItineraryLanguage.HEBREW -> listOf("לינה", "תחבורה", "אתרים ובילוי", "אוכל", "חברה", "אחר")[ordinal]
    ItineraryLanguage.SPANISH -> listOf("Alojamiento", "Transporte", "Visitas", "Comida", "Social", "Otros")[ordinal]
    else -> listOf("Stay", "Transport", "Sightseeing", "Food", "Social", "Other")[ordinal]
}
private suspend fun loadTripLanguage(context: Context, repository: TripRepository, tripUid: String,
    store: PrivateItineraryLanguageStore, appLocale: String): LanguageTripView = withContext(Dispatchers.IO) {
    val snapshot = checkNotNull(repository.timeline(tripUid))
    val choice = store.choice(tripUid)
    val owner = store.localOwnerOnOpen()
    val source = itinerarySourceForSnapshot(snapshot, choice.original)
    val translator = MlKitItineraryTranslator(owner, source, store::currentOwner, { store.consent(owner) }, {
        withContext(Dispatchers.IO) {
            itinerarySourceForSnapshot(checkNotNull(repository.timeline(tripUid)), store.choice(tripUid).original).identity
        }
    }, tripLanguagePresentation, GoogleItineraryOnDeviceModels(context))
    val controller = ItineraryLanguageController(store, translator)
    val offer = controller.offer(source, choice.target, appLocale)
    val eligible = choice.target?.let(translator::eligible) == true
    // Revocation always falls back to source; cache cannot render if provider/branding is no longer approved.
    val derived = if (eligible) controller.current(source, choice.target) else null
    val safeOffer = if (!eligible && offer.state == ItineraryLanguageState.READY) offer.copy(state = ItineraryLanguageState.UNAVAILABLE) else offer
    LanguageTripView(snapshot, choice, owner, source, translator, controller, safeOffer, derived, eligible)
}

/** Opened explicitly from the trip card menu; no onResume refresh, network, model download or translation on open. */
@Composable
internal fun ItineraryLanguageTripEntry(context: Context, repository: TripRepository, trip: Trip, onDismiss: () -> Unit) {
    val appLocale = LocalConfiguration.current.locales[0].toLanguageTag()
    val labels = tripLanguageLabels(appLocale)
    val store = remember(context, trip.id) { PrivateItineraryLanguageStore(File(context.noBackupFilesDir, "itinerary-language")) }
    val scope = rememberCoroutineScope()
    var state by remember(trip.id) { mutableStateOf<LanguageTripView?>(null) }
    var busy by remember(trip.id) { mutableStateOf(false) }
    var error by remember(trip.id) { mutableStateOf(false) }
    var consentOpen by remember(trip.id) { mutableStateOf(false) }
    var modelState by remember(trip.id) { mutableStateOf<ItineraryMlKitModels?>(null) }
    var sourceOpen by remember(trip.id) { mutableStateOf(false) }
    val badge = officialTripLanguageBadge()
    val reloadLock = remember(trip.id) { Mutex() }
    var observationHealthy by remember(trip.id) { mutableStateOf(false) }
    var suppressedSource by remember(trip.id) { mutableStateOf<ItinerarySourceKey?>(null) }
    var lastObservedSource by remember(trip.id) { mutableStateOf<ItinerarySourceKey?>(null) }
    suspend fun reload(explicitCreated: ItinerarySourceKey? = null) = reloadLock.withLock {
        val before = lastObservedSource
        val latest = loadTripLanguage(context, repository, trip.id, store, appLocale)
        val changed = before != null && before != latest.source.identity
        if (changed) { suppressedSource = latest.source.identity; modelState = null }
        if (explicitCreated == latest.source.identity && !changed) suppressedSource = null
        val derived = translationForObservedSnapshot(before, latest.source.identity, latest.derived,
            observationHealthy && latest.eligible && suppressedSource != latest.source.identity)
        val safeOffer = if (derived == null && latest.offer.state == ItineraryLanguageState.READY) {
            latest.offer.copy(state = if (latest.eligible && observationHealthy) ItineraryLanguageState.STALE else ItineraryLanguageState.UNAVAILABLE)
        } else latest.offer
        lastObservedSource = latest.source.identity
        state = latest.copy(derived = derived, offer = safeOffer)
    }
    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true; error = false
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    // Room delivers committed table invalidations only while this dialog is mounted. No timers, resume refresh, provider calls or downloads.
    LaunchedEffect(trip.id, context) {
        var first = true
        busy = true
        try {
            TravelDatabase.get(context).invalidationTracker.createFlow("trips", "events", "metadata", emitInitialState = true).collect {
                observationHealthy = true
                try { reload() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    // Missing/deleted or unreadable snapshot cannot retain previously translated rows.
                    observationHealthy = false; state = null; modelState = null; error = true
                }
                finally { if (first) { first = false; busy = false } }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { observationHealthy = false; state = null; modelState = null; error = true }
        finally { if (first) busy = false }
    }
    fun choose(choice: ItineraryTripLanguageChoice) = runAction {
        withContext(Dispatchers.IO) { store.saveChoice(trip.id, choice) }
        modelState = null; reload()
    }
    fun displayConsent(view: LanguageTripView) = runAction {
        withContext(Dispatchers.IO) { store.saveConsent(view.owner, true) }
        consentOpen = false; reload()
    }
    fun convert(view: LanguageTripView, target: ItineraryLanguage) = runAction {
        check(observationHealthy && tripLanguagePresentation.ready && badge != null && view.choice.target == target)
        // The only provider path: explicit button; check current snapshot before every operation.
        val result = withContext(Dispatchers.IO) { view.translator.prepareModelsOnTap(target, false) }
        modelState = result
        if (result == ItineraryMlKitModels.READY) {
            val translated = withContext(Dispatchers.IO) {
                view.controller.createOrRefreshOnTap(view.source, target) {
                    itinerarySourceForSnapshot(checkNotNull(repository.timeline(trip.id)), store.choice(trip.id).original).identity
                }
            }
            error = translated !is ItineraryLanguageResult.Ready
            reload(if (translated is ItineraryLanguageResult.Ready) translated.value.key.source else null)
        } else if (result == ItineraryMlKitModels.SOURCE_CHANGED) { error = true; reload() }
        else if (result == ItineraryMlKitModels.UNAVAILABLE) error = true
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(itineraryLanguageLabels(appLocale).title) }, text = {
        Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (error) Text(labels.error, color = MaterialTheme.colorScheme.error)
            state?.let { view ->
                Text(view.snapshot.trip.title, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(labels.source)
                    Box {
                        OutlinedButton(onClick = { sourceOpen = true }, enabled = !busy) { Text(view.choice.original?.displayLabel() ?: labels.unset) }
                        DropdownMenu(expanded = sourceOpen && !busy, onDismissRequest = { sourceOpen = false }) {
                            DropdownMenuItem(text = { Text(labels.unset) }, onClick = { sourceOpen = false; choose(view.choice.copy(original = null)) })
                            ItineraryLanguage.entries.forEach { selected ->
                                DropdownMenuItem(text = { Text(selected.displayLabel()) }, onClick = { sourceOpen = false; choose(view.choice.copy(original = selected)) })
                            }
                        }
                    }
                }
                // Recompute the suggestion from the current UI locale without modifying persisted choice or performing reads.
                val suggested = ItineraryLanguage.fromTag(appLocale)?.takeIf { it != view.choice.original && it != view.choice.target }
                ItinerarySubLanguageControl(view.offer.copy(suggested = suggested), appLocale, busy,
                    onSelect = { choose(view.choice.copy(target = it)) }, onCreateOrRefresh = { convert(view, it) }, showAction = false)
                Text(labels.convertScope, style = MaterialTheme.typography.bodySmall)
                val target = view.choice.target
                if (observationHealthy && tripLanguagePresentation.ready && badge != null && target != null && target != view.choice.original) {
                    if (!view.eligible && view.source.fragments.isNotEmpty()) {
                        TextButton(onClick = { consentOpen = true }, enabled = !busy) { Text(itineraryMlKitLabels(appLocale).allow) }
                    } else if (view.eligible) {
                        TextButton(enabled = !busy, onClick = { runAction {
                            suppressedSource = view.source.identity
                            state = view.copy(derived = null, eligible = false, offer = view.offer.copy(state = ItineraryLanguageState.UNAVAILABLE))
                            withContext(Dispatchers.IO) { store.saveConsent(view.owner, false) }; modelState = null; reload()
                        } }) { Text(labels.disable) }
                        if (view.derived == null) ItineraryMlKitAction(appLocale, tripLanguagePresentation, modelState, busy,
                            onTranslate = { convert(view, target) }, onConfirmedDownload = { runAction {
                                check(observationHealthy)
                                modelState = withContext(Dispatchers.IO) { view.translator.prepareModelsOnTap(target, true) }
                            } })
                    }
                }
                if (target != null && target != view.choice.original && !tripLanguagePresentation.ready) Text(labels.unavailable)
                val originalLanguage = view.choice.original ?: ItineraryLanguage.fromTag(appLocale)
                val derived = view.derived.takeIf { observationHealthy && view.eligible && suppressedSource != view.source.identity }
                if (derived != null) ItineraryMlKitAttributedBlock(appLocale, tripLanguagePresentation, badge,
                    original = { ItineraryLanguageRows(view.snapshot, view.source, null, originalLanguage, labels) },
                    translated = { ItineraryLanguageRows(view.snapshot, view.source, derived, target, labels) })
                else ItineraryLanguageRows(view.snapshot, view.source, null, originalLanguage, labels)
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(labels.close) } }, dismissButton = {
        TextButton(onClick = { runAction { modelState = null; reload() } }, enabled = !busy) { Text(labels.refresh) }
    })
    state?.let { view -> if (consentOpen && tripLanguagePresentation.ready && badge != null) {
        ItineraryMlKitConsentDialog(appLocale, { displayConsent(view) }, { consentOpen = false })
    } }
}

@Composable private fun ItineraryLanguageRows(snapshot: TripTimelineSnapshot, source: ItineraryLanguageSource,
    derived: ItineraryTranslation?, displayLanguage: ItineraryLanguage?, labels: LanguageTripLabels) {
    Text(snapshot.trip.destinations, style = MaterialTheme.typography.bodyMedium)
    if (snapshot.trip.budget.isNotBlank()) Text(snapshot.trip.budget + " " + snapshot.trip.currency)
    snapshot.entries.sortedWith(compareBy({ it.event.date }, { it.event.start }, { it.event.id })).forEach { entry ->
        val event = entry.event
        val title = derived?.render(itineraryTitleParts(event, source.originalLanguage), source.identity) ?: event.title
        Text(title, color = event.category.tint(), style = MaterialTheme.typography.titleSmall)
        Text(event.category.languageLabel(displayLanguage), style = MaterialTheme.typography.labelSmall)
        val timing = entry.timing
        if (timing is TravelIntervalStorage.Read.Resolved) {
            val s = timing.interval.start; val e = timing.interval.end
            Text(s.localTime.toString() + " " + s.zone.id + " " + s.offset.id + " → " + e.localTime.toString() + " " + e.zone.id + " " + e.offset.id)
        } else {
            // No fabricated offsets on legacy or invalid timing records.
            Text(event.date.toString() + " " + event.start.toString() + (event.end?.let { " – " + it } ?: ""))
        }
        if (event.location.isNotBlank()) Text(event.location)
        if (event.notes.isNotBlank()) Text(event.notes)
        if (event.locked) Text(labels.locked, style = MaterialTheme.typography.labelSmall)
    }
}
