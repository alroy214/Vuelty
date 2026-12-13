# One directed pedestrian preview

Debug/Preview only. A button on the real, selected Paris day asks IGN for one
direction: Jardin Nelson Mandela, rue Sauval, to the Tuileries Rivoli gate
opposite rue du 29 Juillet. It sends only the two fixed public coordinates,
never a trip, account, booking, device position, or selected date. The result
is an independent estimate, not a scheduled stop, navigation instructions,
permission to enter a park, an accessible route, or evidence of no disruptions.

The [City of Paris](https://www.paris.fr/lieux/jardin-nelson-mandela-1765)
identifies the Sauval entrance on the Bourse du Commerce side; the
[Louvre](https://www.louvre.fr/visiter/horaires-tarifs) identifies the Rivoli gate
opposite rue du 29 Juillet. The approach points below were digitized against
IGN orthophotos, not supplied as entrance GPS by the venues. Both
approach-to-snap connections were visually reviewed on the same paved side;
do not extend that assessment to the entire route:
- Sauval: longitude 2.342577, latitude 48.862258; IGN ortho WMTS matrix 19,
  column 265555/row 180357. Anchor pixel about (160,112); graph snap (129,101).
- Rivoli: longitude 2.330183, latitude 48.864231; IGN ortho WMTS matrix 19,
  column 265537/row 180353. Anchor pixel about (147,18); graph snap (143,26).

The current directed response was independently fetched on 11 December 2026:
graph version 2026-12-10, 33 vertices, distance 1,081.1 m, and duration 1,075.3 s.
The snaps were roughly 6.5 m and 1.8 m from the respective approaches. Neither
snap by itself proves sidewalk continuity; the adapter also checks the two
near-endpoint segments against the reviewed positions. Any changed segment,
over-limit gap, reversed response, stale/unsupported graph date or invalid
data shows unavailable. No reverse is requested or inferred. The rejected
Petit Palais to Concorde pilot route remains rejected.

Source review is tied to the exact current Room revision and refreshes only
on explicit button presses. Preview evidence expires after ten minutes,
leaving the selected date, or changing trips/revisions. It is not written to
Room, retained across review sessions, reused for booked events, or silently
applied. The current scope is deliberately a single route and one real
local-day check without any claim of live gate availability.
