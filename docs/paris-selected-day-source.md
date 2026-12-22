# One real venue in the selected-day Preview

In a Debug/Preview build, open a real trip's current Paris day and choose the
garden check in the day review. The check is appropriate only if the traveler
explicitly expects to be at Jardin Nelson Mandela before and after the visit.
It reads the [City of Paris venue page](https://www.paris.fr/lieux/jardin-nelson-mandela-1765)
on request. The fixed HTTPS URL carries no trip, date, account, location,
or booking data. It sends no credentials, follows no redirects, makes no
background requests, and stores neither source HTML nor the proposed visit.
Release builds do not expose the source check or gain an Internet permission.

This adapter needs the venue identity, a unique date range covering today's
Paris date, and all seven published 24-hour rows for each listed period.
A changed page, unsupported time table, ambiguous closure, or network failure
leaves the existing no-evidence review. A specifically identified children's
playground closure does not qualify the playground for a visit; the suggestion
is paths only. Published hours are not live access, crowd, capacity, or
accessibility information. No other venue or future date is supported.

The selected Room trip/revision and any saved timezone remain authoritative.
The user's explicit Paris choice applies to the open review only and never
overrides a contradictory saved zone. The app rereads the revision after
network I/O. The existing evidence adapter joins the published hours to one
30-minute suggestion and validates the real calendar snapshot before showing
it. Unverified existing timing or an overlapping appointment without
location evidence blocks the suggestion. Same-place anchors do not invent
a walking leg. The review never saves a calendar block or changes a booking.

Verification: run the normal Android checks and OfficialParisGardenHoursTest.
For a real Preview smoke, choose a current-day disposable trip with no unknown
existing timings, tap the check, confirm the City link and one same-location
suggestion, then go back and confirm the schedule is unchanged. Compare a
changed revision or an overlapping unknown event to make sure the candidate
is rejected. The direct source is intentionally not a normal CI network
dependency.
