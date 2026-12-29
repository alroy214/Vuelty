package com.vuelty.travel

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

internal const val MLKIT_PRIVACY_LINK = "https://developers.google.com/ml-kit/terms"
internal const val MLKIT_ATTRIBUTION_LINK = "https://docs.cloud.google.com/translate/attribution"
internal const val MLKIT_OFFICIAL_BADGE_ZIP = "https://docs.cloud.google.com/static/translate/images/google-translate-attribution.zip"
internal data class ItineraryMlKitLabels(val consentTitle: String, val disclosure: String, val allow: String,
    val cancel: String, val privacy: String, val translate: String, val download: String, val badge: String,
    val warning: String)
internal fun itineraryMlKitLabels(locale: String): ItineraryMlKitLabels = when (ItineraryLanguage.fromTag(locale)) {
    ItineraryLanguage.HEBREW -> ItineraryMlKitLabels("תרגום במכשיר", "הטקסט המתורגם נשאר במכשיר. Google מקבלת נתוני שימוש וביצועים ועשויה לעדכן את רכיבי התרגום. מודל שפה (כ־30MB לשפה) יורד רק לאחר בקשה וב־Wi-Fi; אין שינוי בלו״ז המקורי. אפשר לכבות שימוש עתידי.",
        "אפשר תרגום", "ביטול", "פרטיות", "תרגם באמצעות Google Translate", "הורד מודל שפה ב־Wi-Fi", "תרגום אוטומטי באמצעות Google Translate",
        "תרגום אוטומטי עלול להיות שגוי. בדוק את המקור לפני הזמנה או שינוי תכנית.")
    ItineraryLanguage.SPANISH -> ItineraryMlKitLabels("Traducción en el dispositivo", "El texto y su traducción permanecen en el dispositivo. Google recibe métricas de uso y rendimiento y puede actualizar componentes. El modelo de idioma (unos 30 MB por idioma) se descarga solo bajo petición y por Wi-Fi; el itinerario original no cambia. Puedes desactivar el uso futuro.",
        "Permitir traducción", "Cancelar", "Privacidad", "Traducir con Google Translate", "Descargar modelo por Wi-Fi", "Traducción automática con Google Translate",
        "La traducción automática puede contener errores. Consulta el original antes de reservar o cambiar el plan.")
    else -> ItineraryMlKitLabels("On-device translation", "Trip text and its translation stay on this device. Google receives usage and performance metrics and may update translation components. Language models (about 30 MB per language) download only on request over Wi-Fi; the original itinerary is unchanged. You can disable future use.",
        "Allow translation", "Cancel", "Privacy", "Translate with Google", "Download language model over Wi-Fi", "Automatic translation with Google Translate",
        "Machine translation can be wrong. Check the original before booking or changing travel plans.")
}

/** Show before recording per-owner consent; confirmation records consent only, never initializes or downloads. */
@Composable
internal fun ItineraryMlKitConsentDialog(locale: String, onConsent: () -> Unit, onCancel: () -> Unit) {
    val labels = itineraryMlKitLabels(locale)
    val uri = LocalUriHandler.current
    AlertDialog(onDismissRequest = onCancel, title = { Text(labels.consentTitle) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(labels.disclosure)
            Text(labels.warning, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { uri.openUri(MLKIT_PRIVACY_LINK) }) { Text(labels.privacy) }
        }
    }, confirmButton = { TextButton(onClick = onConsent) { Text(labels.allow) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(labels.cancel) } })
}

/** Two explicit taps: convert does not implicitly download. Invoke download only for exact selected pair. */
@Composable
internal fun ItineraryMlKitAction(locale: String, presentation: ItineraryMlKitPresentationGate,
    modelState: ItineraryMlKitModels?, busy: Boolean, onTranslate: () -> Unit, onConfirmedDownload: () -> Unit) {
    val labels = itineraryMlKitLabels(locale)
    if (!presentation.ready) return
    if (modelState == ItineraryMlKitModels.DOWNLOAD_REQUIRED || modelState == ItineraryMlKitModels.WIFI_REQUIRED) {
        Button(onClick = onConfirmedDownload, enabled = !busy, modifier = Modifier.testTag("itinerary-model-download")) { Text(labels.download) }
    } else {
        Button(onClick = onTranslate, enabled = !busy, modifier = Modifier.testTag("itinerary-google-translate")) { Text(labels.translate) }
    }
}

/** Caller must pass unmodified, verified local badge from Google's official asset archive.
 * Place alongside each translated result block and in every export; do not render translated content until the producer,
 * required disclosure and disclaimer, and badge are verified. Do not fetch a badge dynamically from the network.
 */
@Composable
internal fun ItineraryMlKitAttributedBlock(locale: String, presentation: ItineraryMlKitPresentationGate,
    officialBadge: Painter?, original: @Composable () -> Unit, translated: @Composable () -> Unit) {
    if (!presentation.ready || officialBadge == null) {
        original()
        return
    }
    val labels = itineraryMlKitLabels(locale)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        translated()
        Image(painter = officialBadge, contentDescription = labels.badge, contentScale = ContentScale.Fit,
            modifier = Modifier.widthIn(max = 220.dp).testTag("itinerary-google-translation-attribution"))
        Text(labels.warning, style = MaterialTheme.typography.bodySmall)
    }
}
