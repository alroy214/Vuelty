# Approve one visit, then reopen it offline

In the existing Debug/Preview garden source flow, run the City of Paris check for
today. If it returns a usable single garden-path suggestion, choose **Review
adding this visit**. The dialog names the selected trip, exact date and selected 15-, 30-, or 45-minute
local time range. Only **Add to trip** starts a write. The walking route card
remains informational and cannot schedule a transfer. This is not a reservation,
confirmation of entry, or modification of any existing booking.

The accepted suggestion makes one ordinary local schedule item. The existing
Room event row carries the resolved Paris timezone and offset, the official
source URL and the date/time its published hours were checked. Reopen the same
trip and schedule day without a network connection; the item's Notes contain the
source and provenance. No old online "verified access" state is reconstructed.
The saved visit can be edited or removed through the usual event actions.

The single add-only Room transaction pins the actual trip and prior revision,
honors an independently stored day zone, checks expiry and overlap in UTC,
rejects uncertain existing timing, and inserts the event and its timing
together. It does not request permissions to alter any protected IDs. A
deterministic per-trip/day visit ID makes an exact double submission
idempotent and refuses to overwrite an existing or changed event. The prior
calendar is verified unchanged except for the one new row. The ViewModel
reopens the current schedule and reloads it from Room after the insert.
As with any refreshed calendar revision, do not rely on the old session undo
stack; to remove the new visit, use that event's standard delete action.

Tests exercise the fresh approval shape and expiry, refusal to overwrite an
occupied ID, known booking overlap across time zones, stale revision and wrong
day zone, and a real database close/reopen carrying source and timing.
