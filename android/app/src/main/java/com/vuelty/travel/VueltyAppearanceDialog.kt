package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** An app-owned label and stable key; locale and theme effects are provided by the host. */
internal data class VueltyAppearanceOption(val key: String, val label: Int)

internal data class VueltyAppearanceBindings(
    val themeOptions: List<VueltyAppearanceOption>,
    val activeTheme: String,
    val selectTheme: (String) -> Unit,
    val wallpaperSupported: Boolean,
    val wallpaperEnabled: Boolean,
    val setWallpaperEnabled: (Boolean) -> Unit,
    val languageOptions: List<VueltyAppearanceOption>,
    val activeLanguage: String,
    val selectLanguage: (String) -> Unit,
)

@Composable
internal fun VueltyAppearanceDialog(bindings: VueltyAppearanceBindings, dismiss: () -> Unit) {
    val wallpaperLabel = stringResource(R.string.appearance_wallpaper_colors)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.appearance_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppearanceOptions(R.string.appearance_theme_title, "appearance-theme", bindings.themeOptions, bindings.activeTheme, bindings.selectTheme)
                if (bindings.wallpaperSupported) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(wallpaperLabel, modifier = Modifier.weight(1f))
                        Switch(
                            checked = bindings.wallpaperEnabled,
                            onCheckedChange = bindings.setWallpaperEnabled,
                            modifier = Modifier.testTag("appearance-wallpaper")
                                .semantics { contentDescription = wallpaperLabel },
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                AppearanceOptions(R.string.appearance_language_title, "appearance-language", bindings.languageOptions, bindings.activeLanguage) {
                    dismiss()
                    bindings.selectLanguage(it)
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.appearance_done)) } },
    )
}

@Composable
private fun AppearanceOptions(
    title: Int,
    tagPrefix: String,
    options: List<VueltyAppearanceOption>,
    activeKey: String,
    select: (String) -> Unit,
) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    Column(Modifier.selectableGroup()) {
        options.forEach { option ->
            val selected = activeKey == option.key
            Row(
                modifier = Modifier.fillMaxWidth()
                    .testTag("$tagPrefix-${option.key.ifEmpty { "system" }}")
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { select(option.key) })
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
                Text(stringResource(option.label))
            }
        }
    }
}
