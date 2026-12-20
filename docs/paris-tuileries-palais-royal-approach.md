# Reviewed Paris guide pair: street approaches only

Source review: 20 December 2026. This record is offline engineering evidence for #13, not an itinerary, a bundled runtime fixture, or evidence of current availability.

## Guide listings and visitor sources

Both places appear in [Wikivoyage's Paris 1st arrondissement guide](https://en.wikivoyage.org/wiki/Paris/1st_arrondissement). The guide identifies candidates; operator information is authoritative for ordinary public access.

| Guide listing | Operator access source | What the route uses |
| --- | --- | --- |
| Jardin des Tuileries | [Louvre gardens](https://www.louvre.fr/decouvrir/les-jardins) identifies the Rue de Rivoli entrance opposite Rue du 29 Juillet. | BAN street address 1 Rue du Vingt-Neuf Juillet, on the opposite side of Rue de Rivoli from the entrance, not entrance GPS. |
| Le Palais Royal | [Centre des monuments nationaux visitor information](https://www.domaine-palais-royal.fr/visiter/informations-pratiques) lists 8 Rue de Montpensier and free ordinary garden entry. | BAN visitor-address point for 8 Rue de Montpensier, not a surveyed garden gate. |

[Base Adresse Nationale / IGN geocoding service](https://adresse.data.gouv.fr/outils/api-doc/adresse) supplies the address-point coordinates. WGS84 order below is longitude, latitude.

## One observed pedestrian response

[Exact IGN pedestrian request](https://data.geopf.fr/navigation/itineraire?resource=bdtopo-osrm&start=2.330193%2C48.864651&end=2.336561%2C48.864219&profile=pedestrian&optimization=shortest&getSteps=true&getBbox=true&distanceUnit=meter&timeUnit=minute&crs=EPSG%3A4326):

- Direction: Tuileries street approach to Palais-Royal street approach. No reverse leg was requested.
- Inputs: `(2.330193, 48.864651)` to `(2.336561, 48.864219)`. Graph endpoints: `(2.330263, 48.864632)` and `(2.336502, 48.864232)`.
- IGN BD TOPO / OSRM resource version `2026-12-18`: 630.9 m and 631 seconds (10.5167 min), 26 LineString positions.
- Named steps include Rue du 29 Juillet, Rue de Rivoli, Rue de l'Échelle, Rue Saint-Honoré, Place André Malraux and Rue de Montpensier.

## Planning boundary

This is a street-network estimate between public address approaches. The Tuileries gate is across Rue de Rivoli; continuity from that gate to this route has not been established. The Palais-Royal end is an address snap, not independently confirmed gate geometry. Accessibility, exact crossing, disruptions, actual entry on a selected day, and gate-to-gate travel time remain unknown.

Do not promote this into a `ParisWalkEvidence` with `endpointContinuityVerified=true`, generate a scheduled transfer or substitute it for the existing independently reviewed Sauval → Tuileries route. `ParisPlannerEvidence.plannerWalk` deliberately rejects evidence without endpoint-continuity review. If this pair is used to test source collection later, retain street-approach evidence separately; for itinerary feasibility, first confirm both gate-side connections on appropriate official mapping and retrieve a fresh directed route for those anchors.
