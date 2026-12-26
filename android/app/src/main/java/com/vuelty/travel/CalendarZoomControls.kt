package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun CalendarZoomControls(zoom: Float, modifier: Modifier = Modifier.fillMaxWidth(), onZoom: (Float) -> Unit) {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val percentFormat = remember(locale) { NumberFormat.getPercentInstance(locale) }
    val percent = percentFormat.format(zoom)
    val reset = stringResource(R.string.calendar_zoom_reset, percent)
    Row(
        modifier.heightIn(min = 48.dp).testTag("calendar-zoom-controls"),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onZoom(scaleCalendarZoom(zoom, 1f / CALENDAR_ZOOM_STEP)) },
            enabled = zoom > CALENDAR_ZOOM_MIN,
            modifier = Modifier.testTag("calendar-zoom-out"),
        ) { Icon(Icons.Default.Remove, stringResource(R.string.calendar_zoom_out)) }
        TextButton(
            onClick = { onZoom(CALENDAR_ZOOM_DEFAULT) },
            enabled = zoom != CALENDAR_ZOOM_DEFAULT,
            modifier = Modifier.testTag("calendar-zoom-reset").semantics { contentDescription = reset },
        ) {
            Text(percent)
        }
        IconButton(
            onClick = { onZoom(scaleCalendarZoom(zoom, CALENDAR_ZOOM_STEP)) },
            enabled = zoom < CALENDAR_ZOOM_MAX,
            modifier = Modifier.testTag("calendar-zoom-in"),
        ) { Icon(Icons.Default.Add, stringResource(R.string.calendar_zoom_in)) }
    }
}
