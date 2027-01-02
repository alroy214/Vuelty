package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Identity only; trips and connections remain independent. */
@Composable
internal fun VueltyAccountEntry() {
    OutlinedCard(Modifier.fillMaxWidth().testTag("vuelty-account-card")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.vuelty_account_title), style = MaterialTheme.typography.titleSmall)
            VueltyAccountControls()
            Text(stringResource(R.string.vuelty_account_connections), style = MaterialTheme.typography.bodySmall)
        }
    }
}
