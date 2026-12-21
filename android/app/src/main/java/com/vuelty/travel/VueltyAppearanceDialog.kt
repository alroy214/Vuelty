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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.alroy.foundation.appearance.AppearancePanel
import com.alroy.foundation.appearance.AppearanceSettings
import com.alroy.foundation.appearance.PersonalPalette

/** An app-owned label and stable key; locale and theme effects are provided by the host. */
internal data class VueltyAppearanceOption(val key: String, val label: Int)

internal data class VueltyAppearanceBindings(
    val settings: AppearanceSettings,
    val change: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
    val personalPalette: PersonalPalette,
    val languageOptions: List<VueltyAppearanceOption>,
    val activeLanguage: String,
    val selectLanguage: (String) -> Unit,
)

@Composable
internal fun VueltyAppearanceDialog(bindings: VueltyAppearanceBindings, dismiss: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.appearance_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppearanceOptions(R.string.appearance_language_title, "appearance-language", bindings.languageOptions, bindings.activeLanguage) {
                    dismiss()
                    bindings.selectLanguage(it)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                AppearancePanel(
                    state = bindings.settings,
                    strings = vueltyAppearanceStrings(),
                    change = bindings.change,
                    palette = bindings.personalPalette,
                )
                if (context.packageName == "com.vuelty.travel.preview") {
                    val packages = remember(appContext) { VueltyPreviewPackages(appContext) }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    VueltyPreviewCheckCard(
                        supported = true,
                        download = { offer, checkActive, progress ->
                            packages.verifyDownloaded(offer, VueltyPreviewInstaller.staging(appContext), checkActive, progress)
                        },
                        install = { VueltyPreviewInstaller.open(context, it) },
                    ) {
                        VueltyPreviewDiscovery.find(packages.installed())
                    }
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
