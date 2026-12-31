package com.vuelty.travel

import androidx.compose.runtime.Composable
import java.time.LocalDate
import java.time.ZoneId

/** Release has neither the Google consent UI nor its Play Services dependency. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun GoogleCalendarConnectEntry(
    workspace: CalendarWorkspace, saving: Boolean,
    readDayZones: (Set<LocalDate>, Long) -> Map<LocalDate, ZoneId>,
    onApply: (GoogleCalendarInboundApproval) -> Unit,
    readOutboundVisit: (GoogleCalendarOutboundReview) -> GoogleCalendarVisit?,
    foreground: GoogleForegroundController? = null,
) = Unit
