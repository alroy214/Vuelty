package com.vuelty.travel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.util.Currency
import java.util.Locale

internal fun manualLodgingDelta(first: String, second: String, currency: String): BigDecimal? {
    val code = currency.trim().uppercase(Locale.ROOT)
    if (!Regex("[A-Z]{3}").matches(code)) return null
    val minorDigits = runCatching { Currency.getInstance(code).defaultFractionDigits }.getOrDefault(-1)
    if (minorDigits !in 0..4) return null
    fun amount(input: String): BigDecimal? =
        input.trim().takeIf { Regex("[0-9]{1,8}([.,][0-9]{1,4})?").matches(it) }
            ?.replace(',', '.')?.toBigDecimalOrNull()?.takeIf { it.scale() <= minorDigits }
    val a = amount(first) ?: return null
    val b = amount(second) ?: return null
    return a.subtract(b)
}

@Composable
internal fun GuideLodgingComparison(
    page: TravelGuidePage,
    choices: List<String>,
    fetchedAt: Instant?,
    revision: Long? = null,
    onDismiss: () -> Unit,
) {
    if (choices.size < 2) return
    var first by remember(page) { mutableStateOf(choices[0]) }
    var second by remember(page) { mutableStateOf(choices[1]) }
    var firstPrice by remember(first) { mutableStateOf("") }
    var secondPrice by remember(second) { mutableStateOf("") }
    var firstCancellation by remember(page, first) { mutableStateOf(QuoteCancellation.Unknown) }
    var secondCancellation by remember(page, second) { mutableStateOf(QuoteCancellation.Unknown) }
    var currency by remember(page) { mutableStateOf("") }
    var preferFreeCancellation by remember(page) { mutableStateOf(false) }
    var preferStepFree by remember(page) { mutableStateOf(false) }
    var firstAccess by remember(page, first) { mutableStateOf(EntranceAccess.Unknown) }
    var secondAccess by remember(page, second) { mutableStateOf(EntranceAccess.Unknown) }
    var comparable by remember(page, first, second, firstPrice, secondPrice, currency) { mutableStateOf(false) }
    val difference = if (comparable) manualLodgingDelta(firstPrice, secondPrice, currency) else null
    // Dialog windows can supply their own Android configuration.
    val language = LocalConfiguration.current.locales[0]?.language
    val links = LocalUriHandler.current
    val revisionUri = guideListingRevisionUri(revision)
    CompositionLocalProvider(LocalLodgingLanguage provides language) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(lodgingString(R.string.guide_lodging_compare)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(lodgingString(R.string.guide_lodging_compare_input))
                    Text(lodgingString(R.string.guide_lodging_compare_limits))
                    fetchedAt?.let {
                        Text(lodgingString(R.string.guide_lodging_listing_date, it.atZone(ZoneOffset.UTC).toLocalDate().toString()))
                    }
                    TextButton(
                        modifier = Modifier.testTag("guide-stay-listing-source"),
                        onClick = { links.openUri(revisionUri ?: page.source.toString()) },
                    ) {
                        Text(if (revisionUri != null && revision != null) {
                            stringResource(R.string.travel_guide_source_revision, revision)
                        } else stringResource(R.string.travel_guide_open, page.title))
                    }
                    Text(lodgingString(R.string.guide_lodging_choice, 1, first))
                    choices.filter { it != second }.forEach { place ->
                        TextButton(onClick = { first = place }) { Text(place) }
                    }
                    OutlinedTextField(firstPrice, { if (it.length <= 13) firstPrice = it },
                        label = { Text(lodgingString(R.string.guide_lodging_price, 1)) },
                        modifier = Modifier.testTag("guide-stay-first-price"),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true)
                    QuoteCancellationPicker(1, firstCancellation) { firstCancellation = it }
                    Text(lodgingString(R.string.guide_lodging_choice, 2, second))
                    choices.filter { it != first }.forEach { place ->
                        TextButton(onClick = { second = place }) { Text(place) }
                    }
                    OutlinedTextField(secondPrice, { if (it.length <= 13) secondPrice = it },
                        label = { Text(lodgingString(R.string.guide_lodging_price, 2)) },
                        modifier = Modifier.testTag("guide-stay-second-price"),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true)
                    QuoteCancellationPicker(2, secondCancellation) { secondCancellation = it }
                    OutlinedTextField(currency, { if (it.length <= 3) currency = it },
                        label = { Text(lodgingString(R.string.guide_lodging_currency)) },
                        modifier = Modifier.testTag("guide-stay-currency"),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = KeyboardType.Ascii,
                        ),
                        singleLine = true)
                    Row(
                        Modifier.testTag("guide-stay-confirm-comparable")
                            .toggleable(value = comparable, role = Role.Checkbox, onValueChange = { comparable = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = comparable, onCheckedChange = null)
                        Text(lodgingString(R.string.guide_lodging_confirm_comparable))
                    }
                    Row(
                        Modifier.testTag("guide-stay-prefer-free-cancellation")
                            .toggleable(value = preferFreeCancellation, role = Role.Checkbox,
                                onValueChange = { preferFreeCancellation = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = preferFreeCancellation, onCheckedChange = null)
                        Text(lodgingString(R.string.guide_lodging_prefer_free_cancellation))
                    }
                    if (preferFreeCancellation) {
                        when {
                            firstCancellation == QuoteCancellation.Unknown ||
                                secondCancellation == QuoteCancellation.Unknown ->
                                Text(lodgingString(R.string.guide_lodging_cancellation_missing))
                            firstCancellation != secondCancellation -> Text(lodgingString(
                                R.string.guide_lodging_cancellation_match,
                                if (firstCancellation == QuoteCancellation.Refundable) first else second,
                            ))
                        }
                    }
                    Row(
                        Modifier.testTag("guide-stay-prefer-step-free")
                            .toggleable(value = preferStepFree, role = Role.Checkbox,
                                onValueChange = { preferStepFree = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = preferStepFree, onCheckedChange = null)
                        Text(lodgingString(R.string.guide_lodging_prefer_step_free))
                    }
                    if (preferStepFree) {
                        Text(lodgingString(R.string.guide_lodging_access_limit))
                        EntranceAccessPicker(1, firstAccess) { firstAccess = it }
                        EntranceAccessPicker(2, secondAccess) { secondAccess = it }
                        when (compareEntranceAccess(firstAccess, secondAccess)) {
                            EntranceMatch.Unconfirmed -> Text(lodgingString(R.string.guide_lodging_access_missing))
                            EntranceMatch.First -> Text(lodgingString(R.string.guide_lodging_access_match, first))
                            EntranceMatch.Second -> Text(lodgingString(R.string.guide_lodging_access_match, second))
                            EntranceMatch.NoPreference -> Unit
                        }
                    }
                    if (preferFreeCancellation && preferStepFree &&
                        conflictingStayPreferences(firstCancellation, secondCancellation, firstAccess, secondAccess)
                    ) {
                        Text(lodgingString(R.string.guide_lodging_preferences_conflict))
                    }
                    if (difference != null) {
                        val currencyCode = currency.trim().uppercase(Locale.ROOT)
                        if (difference.signum() == 0) {
                            Text(lodgingString(R.string.guide_lodging_same_price, currencyCode))
                        } else {
                            val lowerQuote = if (difference.signum() < 0) first else second
                            Text(lodgingString(
                                R.string.guide_lodging_difference,
                                lowerQuote,
                                difference.abs().stripTrailingZeros().toPlainString(),
                                currencyCode,
                            ))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(lodgingString(R.string.travel_guide_close_listing)) } },
        )
    }
}

internal enum class QuoteCancellation(val label: Int) {
    Unknown(R.string.guide_lodging_cancellation_unknown),
    Refundable(R.string.guide_lodging_cancellation_refundable),
    NonRefundable(R.string.guide_lodging_cancellation_nonrefundable),
}

@Composable
private fun QuoteCancellationPicker(
    quote: Int,
    selected: QuoteCancellation,
    onSelect: (QuoteCancellation) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag("guide-stay-cancellation-$quote"),
        ) {
            Text(lodgingString(R.string.guide_lodging_cancellation, quote, lodgingString(selected.label)))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            QuoteCancellation.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(lodgingString(option.label)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

internal enum class EntranceAccess { Unknown, StepFree, NotStepFree }

internal enum class EntranceMatch { Unconfirmed, NoPreference, First, Second }

internal fun compareEntranceAccess(first: EntranceAccess, second: EntranceAccess): EntranceMatch = when {
    first == EntranceAccess.Unknown || second == EntranceAccess.Unknown -> EntranceMatch.Unconfirmed
    first == second -> EntranceMatch.NoPreference
    first == EntranceAccess.StepFree -> EntranceMatch.First
    else -> EntranceMatch.Second
}

private fun EntranceAccess.label(): Int = when (this) {
    EntranceAccess.Unknown -> R.string.guide_lodging_access_unknown
    EntranceAccess.StepFree -> R.string.guide_lodging_access_yes
    EntranceAccess.NotStepFree -> R.string.guide_lodging_access_no
}

@Composable
private fun EntranceAccessPicker(quote: Int, selected: EntranceAccess, onSelect: (EntranceAccess) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("guide-stay-entrance-$quote")) {
            Text(lodgingString(R.string.guide_lodging_access_input, quote, lodgingString(selected.label())))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            EntranceAccess.entries.forEach { option ->
                DropdownMenuItem(text = { Text(lodgingString(option.label())) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}

private val LocalLodgingLanguage = staticCompositionLocalOf<String?> { null }

@Composable
internal fun lodgingString(id: Int, vararg args: Any): String =
    stringResource(lodgingResource(id, LocalLodgingLanguage.current ?: LocalConfiguration.current.locales[0]?.language), *args)

internal fun lodgingResource(id: Int, language: String?): Int {
    if (id == R.string.guide_lodging_preferences_conflict && language == "es") {
        return R.string.guide_lodging_preferences_conflict_es
    }
    if (language != "he" && language != "iw") return id
    return when (id) {
        R.string.guide_lodging_preferences_conflict -> R.string.guide_lodging_preferences_conflict_he
        R.string.guide_lodging_compare -> R.string.guide_lodging_compare_he
        R.string.guide_lodging_compare_input -> R.string.guide_lodging_compare_input_he
        R.string.guide_lodging_listing_date -> R.string.guide_lodging_listing_date_he
        R.string.guide_lodging_compare_limits -> R.string.guide_lodging_compare_limits_he
        R.string.guide_lodging_choice -> R.string.guide_lodging_choice_he
        R.string.guide_lodging_price -> R.string.guide_lodging_price_he
        R.string.guide_lodging_currency -> R.string.guide_lodging_currency_he
        R.string.guide_lodging_cancellation -> R.string.guide_lodging_cancellation_he
        R.string.guide_lodging_prefer_free_cancellation -> R.string.guide_lodging_prefer_free_cancellation_he
        R.string.guide_lodging_cancellation_missing -> R.string.guide_lodging_cancellation_missing_he
        R.string.guide_lodging_cancellation_match -> R.string.guide_lodging_cancellation_match_he
        R.string.guide_lodging_cancellation_unknown -> R.string.guide_lodging_cancellation_unknown_he
        R.string.guide_lodging_cancellation_refundable -> R.string.guide_lodging_cancellation_refundable_he
        R.string.guide_lodging_cancellation_nonrefundable -> R.string.guide_lodging_cancellation_nonrefundable_he
        R.string.guide_lodging_confirm_comparable -> R.string.guide_lodging_confirm_comparable_he
        R.string.guide_lodging_same_price -> R.string.guide_lodging_same_price_he
        R.string.guide_lodging_difference -> R.string.guide_lodging_difference_he
        R.string.guide_lodging_prefer_step_free -> R.string.guide_lodging_prefer_step_free_he
        R.string.guide_lodging_access_input -> R.string.guide_lodging_access_input_he
        R.string.guide_lodging_access_unknown -> R.string.guide_lodging_access_unknown_he
        R.string.guide_lodging_access_yes -> R.string.guide_lodging_access_yes_he
        R.string.guide_lodging_access_no -> R.string.guide_lodging_access_no_he
        R.string.guide_lodging_access_missing -> R.string.guide_lodging_access_missing_he
        R.string.guide_lodging_access_match -> R.string.guide_lodging_access_match_he
        R.string.guide_lodging_access_limit -> R.string.guide_lodging_access_limit_he
        R.string.travel_guide_close_listing -> R.string.guide_lodging_close_he
        else -> id
    }
}

internal fun conflictingStayPreferences(
    firstCancellation: QuoteCancellation,
    secondCancellation: QuoteCancellation,
    firstAccess: EntranceAccess,
    secondAccess: EntranceAccess,
): Boolean {
    val cancellation = when {
        firstCancellation == QuoteCancellation.Unknown || secondCancellation == QuoteCancellation.Unknown -> return false
        firstCancellation == secondCancellation -> return false
        firstCancellation == QuoteCancellation.Refundable -> EntranceMatch.First
        else -> EntranceMatch.Second
    }
    return when (compareEntranceAccess(firstAccess, secondAccess)) {
        EntranceMatch.First -> cancellation == EntranceMatch.Second
        EntranceMatch.Second -> cancellation == EntranceMatch.First
        else -> false
    }
}
