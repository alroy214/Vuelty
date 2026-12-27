package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
internal fun VueltyAppearanceDialog(
    bindings: VueltyAppearanceBindings,
    backupEntry: (@Composable () -> Unit)? = null,
    dismissEnabled: Boolean = true,
    dismiss: () -> Unit,
) {
    var aiSettingsOpen by remember { mutableStateOf(false) }
    Dialog(
        onDismissRequest = { if (dismissEnabled) dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            VueltyAppearanceScreen(
                bindings, dismiss, backupEntry = backupEntry, dismissEnabled = dismissEnabled,
                openAiSettings = { aiSettingsOpen = true },
            )
        }
    }
    if (aiSettingsOpen) AiOfflineSettingsDialog { aiSettingsOpen = false }
}

@Composable
internal fun VueltyAppearanceScreen(
    bindings: VueltyAppearanceBindings,
    dismiss: () -> Unit,
    backupEntry: (@Composable () -> Unit)? = null,
    dismissEnabled: Boolean = true,
    openAiSettings: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val vertical = rememberScrollState()
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("appearance-settings-screen"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.appearance_title),
                style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = dismiss, enabled = dismissEnabled, modifier = Modifier.testTag("appearance-settings-done")) {
                Text(stringResource(R.string.appearance_done))
            }
        }
        HorizontalDivider()
        // Only the bounded body scrolls, below the fixed header and above safe drawing insets.
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxSize().testTag("appearance-settings-content")
                    .verticalScroll(vertical).padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AppearanceLanguageCard(bindings.languageOptions, bindings.activeLanguage, enabled = dismissEnabled) {
                    if (dismissEnabled) {
                        dismiss()
                        bindings.selectLanguage(it)
                    }
                }
                AppearancePanel(
                    state = bindings.settings,
                    strings = vueltyAppearanceStrings(),
                    change = bindings.change,
                    palette = bindings.personalPalette,
                )
                if (context.packageName == "com.vuelty.travel.preview" || BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) {
                    OutlinedCard(Modifier.fillMaxWidth().testTag("appearance-ai-settings-card")) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.assistant_ai_settings), Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = openAiSettings,
                                modifier = Modifier.testTag("appearance-ai-settings-open")) {
                                Text(stringResource(R.string.local_model_open))
                            }
                        }
                    }
                }
                if (backupEntry != null) {
                    OutlinedCard(Modifier.fillMaxWidth().testTag("appearance-backup-card")) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(stringResource(R.string.trip_backup_settings_title),
                                style = MaterialTheme.typography.titleSmall)
                            backupEntry()
                        }
                    }
                }
                if (context.packageName == "com.vuelty.travel.preview") {
                    val packages = remember(appContext) { VueltyPreviewPackages(appContext) }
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
                // A final in-viewport spacer ensures the last action can clear the bottom edge.
                Spacer(Modifier.fillMaxWidth().height(12.dp).testTag("appearance-settings-bottom"))
            }
        }
    }
}

@Composable
private fun AppearanceLanguageCard(
    options: List<VueltyAppearanceOption>,
    activeKey: String,
    enabled: Boolean = true,
    select: (String) -> Unit,
) {
    val current = options.firstOrNull { it.key == activeKey }
        ?: options.firstOrNull { it.key.isEmpty() }
        ?: return
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = appearanceLanguageLabel(current)
    OutlinedCard(Modifier.fillMaxWidth().testTag("appearance-language-card")) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.appearance_language_title),
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Box {
                FilledTonalButton(onClick = { expanded = true }, enabled = enabled,
                    modifier = Modifier.testTag("appearance-language-picker")) {
                    Text(selectedLabel)
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
                    modifier = Modifier.testTag("appearance-language-menu")) {
                    options.forEach { option ->
                        val chosen = option.key == current.key
                        DropdownMenuItem(
                            text = { Text(appearanceLanguageLabel(option)) },
                            enabled = enabled,
                            trailingIcon = if (chosen) ({ Icon(Icons.Default.Check, contentDescription = null) }) else null,
                            onClick = {
                                expanded = false
                                select(option.key)
                            },
                            modifier = Modifier.testTag("appearance-language-${option.key.ifEmpty { "system" }}")
                                .semantics { selected = chosen },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun appearanceLanguageLabel(option: VueltyAppearanceOption) = when (option.key) {
    "en" -> "English"
    "he", "iw" -> "עברית"
    "es" -> "Español"
    else -> stringResource(option.label)
}
