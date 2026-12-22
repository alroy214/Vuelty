# Selected-day Preview UI verification

The existing Android persistence workflow now includes one Compose test of the
actual TripCalendar day picker, selected-day review, confirmation dialog, and
saved-event details. A generic debug test activity mounts the normal calendar
with a uniquely named disposable Room database. No user database or trip is
opened, and no new permissions, workflow gates, or production dependencies are
introduced.

Only the clock and the fixed source-reader boundary are supplied by the test.
The parser consumes a deterministic fixture shaped like the City of Paris
hours page; this is not a live provider assertion. The actual review, planner,
calendar ViewModel, and Room insert path are unchanged in the test. The test
asserts that opening the review does not contact the source, one explicit
source check yields the correct provenance and eligibility, reviewing and
cancelling never writes, and the explicit Add action appends one timed item.
The fixture protected booking must be byte-for-byte unchanged.

The first activity and database are both closed. A new activity and database
session reopen the same temporary file with a provider that records and
rejects every call. The saved item and original source/check time are visible
in its read-only schedule details without calling the provider. The disposable
database is deleted after the test. A physical-device check against the live
City of Paris site is a separate verification.
