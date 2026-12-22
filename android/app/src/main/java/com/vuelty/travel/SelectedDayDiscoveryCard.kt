package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter

@Composable
internal fun SelectedDayDiscoveryCard(items: List<TitledDiscoveryOccurrence>) {
    if (items.isEmpty()) return
    val clock = DateTimeFormatter.ofPattern("HH:mm XXX")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.discovery_published_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        Text(stringResource(R.string.discovery_not_a_plan), style = MaterialTheme.typography.bodySmall)
        items.forEach { (title, event) ->
            val zone = event.key.zone
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.discovery_published_hours,
                        event.startsAt.atZone(zone).format(clock), event.endsAt.atZone(zone).format(clock), zone.id))
                    Text(stringResource(when (event.reservation) {
                        DiscoveryReservation.Required -> R.string.discovery_reservation_required
                        DiscoveryReservation.NotStated -> R.string.discovery_reservation_unknown
                    }))
                    event.ticketCutoff?.let { cutoff ->
                        Text(stringResource(R.string.discovery_published_cutoff, cutoff.atZone(zone).format(clock)))
                    }
                    Text(stringResource(R.string.discovery_availability_unverified), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
