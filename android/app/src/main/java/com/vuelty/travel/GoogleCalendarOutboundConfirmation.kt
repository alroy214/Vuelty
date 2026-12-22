package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

@Composable
internal fun GoogleCalendarOutboundConfirmation(
    review: GoogleCalendarOutboundReview, account: String, enabled: Boolean, onCancel: () -> Unit,
    onSend: () -> Unit, allowCancel: Boolean = true,
) {
    val event = review.event
    Text(stringResource(R.string.google_calendar_outbound_review), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.google_calendar_outbound_destination, account))
    Text(event.title, style = MaterialTheme.typography.labelLarge)
    Text(stringResource(R.string.google_calendar_outbound_slot, event.date.toString(),
        event.start.toString(), event.end.toString(), review.zone.id))
    Text(stringResource(R.string.google_calendar_outbound_summary))
    TextButton(enabled = enabled, onClick = onSend, modifier = Modifier.testTag("google-outbound-confirm")) {
        Text(stringResource(R.string.google_calendar_outbound_send))
    }
    TextButton(enabled = allowCancel, onClick = onCancel, modifier = Modifier.testTag("google-outbound-cancel")) {
        Text(stringResource(android.R.string.cancel))
    }
}
