package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Trip-context control; mount only with an atomic source snapshot and owner-scoped cache.
 * Selection changes only preference. Translation is exclusively the explicit button callback.
 * No effects, calendar interactions, network, persistence, or provider are started here.
 */
@Composable
internal fun ItinerarySubLanguageControl(
    offer: ItineraryLanguageOffer,
    appLocale: String,
    busy: Boolean,
    onSelect: (ItineraryLanguage?) -> Unit,
    onCreateOrRefresh: (ItineraryLanguage) -> Unit,
    modifier: Modifier = Modifier,
    showAction: Boolean = true,
) {
    val labels = itineraryLanguageLabels(appLocale)
    var expanded by remember { mutableStateOf(false) }
    val selected = offer.selected
    Column(modifier.fillMaxWidth().testTag("itinerary-sub-language"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(labels.title, style = MaterialTheme.typography.titleSmall)
            Box {
                OutlinedButton(onClick = { expanded = true }, enabled = !busy,
                    modifier = Modifier.testTag("itinerary-sub-language-select")) {
                    Text(selected?.nativeLabel() ?: labels.original)
                }
                DropdownMenu(expanded = expanded && !busy, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text(labels.original) }, onClick = { expanded = false; onSelect(null) })
                    ItineraryLanguage.entries.forEach { target ->
                        DropdownMenuItem(text = { Text(target.nativeLabel()) }, onClick = { expanded = false; onSelect(target) })
                    }
                }
            }
        }
        val suggestion = offer.suggested
        if (selected == null && suggestion != null) {
            // Suggestion picks a language, never translates on a locale change or picks it automatically.
            TextButton(onClick = { onSelect(suggestion) }, enabled = !busy,
                modifier = Modifier.testTag("itinerary-sub-language-suggested")) { Text(suggestion.nativeLabel()) }
        }
        when (offer.state) {
            ItineraryLanguageState.CREATE, ItineraryLanguageState.STALE -> if (showAction && selected != null) {
                Button(onClick = { onCreateOrRefresh(selected) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("itinerary-sub-language-convert")) {
                    Text(if (offer.state == ItineraryLanguageState.STALE) labels.refresh else labels.create)
                }
            }
            ItineraryLanguageState.READY -> Text(labels.ready, style = MaterialTheme.typography.bodySmall)
            ItineraryLanguageState.UNAVAILABLE -> Text(labels.unavailable, style = MaterialTheme.typography.bodySmall)
            ItineraryLanguageState.NOTHING_REVIEWED -> Text(labels.nothingReviewed, style = MaterialTheme.typography.bodySmall)
            ItineraryLanguageState.ORIGINAL -> Unit
        }
    }
}
private fun ItineraryLanguage.nativeLabel() = when (this) {
    ItineraryLanguage.ENGLISH -> "English"
    ItineraryLanguage.HEBREW -> "עברית"
    ItineraryLanguage.SPANISH -> "Español"
}
