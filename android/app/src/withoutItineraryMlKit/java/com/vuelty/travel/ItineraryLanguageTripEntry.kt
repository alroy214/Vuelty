package com.vuelty.travel

import android.content.Context
import androidx.compose.runtime.Composable

/** Ordinary builds have no ML Kit SDK, entry, cache access, or translation action. */
internal fun itineraryLanguageFeatureAvailable() = false

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ItineraryLanguageTripEntry(context: Context, repository: TripRepository, trip: Trip, onDismiss: () -> Unit) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ItineraryLanguageCacheCleanup(context: Context) = Unit
