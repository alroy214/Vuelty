package com.vuelty.travel

/** An itinerary and its calendar revision, captured together with each event's timing status. */
internal data class TripTimelineSnapshot(
    val trip: Trip,
    val revision: Long,
    val entries: List<TripTimelineEntry>
)

/** Only Resolved timing can be placed on an instant timeline; civil clocks are retained on Event. */
internal data class TripTimelineEntry(
    val event: Event,
    val timing: TravelIntervalStorage.Read
)
