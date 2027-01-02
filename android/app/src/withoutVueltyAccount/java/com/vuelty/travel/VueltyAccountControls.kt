package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun VueltyAccountControls() {
    Text(stringResource(R.string.vuelty_account_guest), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.vuelty_account_unavailable), style = MaterialTheme.typography.bodySmall)
}
