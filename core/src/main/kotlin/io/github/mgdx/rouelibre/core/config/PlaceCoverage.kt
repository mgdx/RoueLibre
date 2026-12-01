package io.github.mgdx.rouelibre.core.config

import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.distanceInMetresTo

/**
 * Which city of the catalogue covers a place another application sent
 * (SPEC §7.8).
 *
 * Four answers, because each calls for a different follow-up: the city in
 * service routes to it as it always did, another city already installed is
 * simply put into service, a city not yet installed is offered for download,
 * and a place nobody serves is shown where it is with nothing computed.
 */
public sealed interface PlaceCoverage {

    /** The city in service covers the place. */
    public data object ActiveCity : PlaceCoverage

    /** Another city covers it, and its data is already on the device. */
    public data class InstalledCity(val city: CityEntry) : PlaceCoverage

    /** Another city covers it, and its data still has to be downloaded. */
    public data class CityToInstall(val city: CityEntry) : PlaceCoverage

    /** No city of the catalogue covers it. */
    public data object NoCity : PlaceCoverage
}

/**
 * Settles which city covers [place].
 *
 * **Covered means inside the box**, and not near a station as the proposal of
 * §15.1 measures it: the routing graph and the address index are cut from a
 * city's box (SPEC §4, §5), so a city whose box leaves the place out has no
 * journey to offer there either, however near its stations.
 *
 * **The city in service comes first.** Where two boxes overlap and one of them
 * is the city being used, nothing is changed: the user's own choice still
 * holds the place.
 *
 * **Then, among the others, one already installed beats one to download**:
 * it serves the place at once, where the other costs a download that nothing
 * required. Ties after that are broken as [CityCatalogue.rank] breaks them —
 * the nearest station first, then the nearest centre, then the name — and by
 * the identifier last, which two cities never share: the same place and the
 * same catalogue always answer the same city, whatever order the file lists
 * them in.
 *
 * Pure, so that it can be tested on the JVM (SPEC §14).
 *
 * @param activeCityId the network in service, `null` when none is.
 * @param activeArea the box of the city in service as its configuration
 *   declares it. `null` covers everything, as it does when a received place is
 *   routed: a city that does not say where it stops is not taken to stop short
 *   of the place.
 * @param isInstalled whether a city's data is already on the device. Asked of
 *   the cities whose box holds the place, and of no other.
 */
public fun CityCatalogue.coverageOf(
    place: Coordinates,
    activeCityId: String?,
    activeArea: BoundingBox?,
    isInstalled: (String) -> Boolean,
): PlaceCoverage {
    if (activeArea == null || place in activeArea) return PlaceCoverage.ActiveCity
    val covering = cities
        .filter { it.id != activeCityId && place in it.boundingBox }
        .sortedWith(
            compareBy(
                { it.distanceInMetresFrom(place) },
                { it.centre.distanceInMetresTo(place) },
                { it.displayName },
                // Unique, where the three above may tie: the order no longer
                // depends on the file's.
                { it.id },
            ),
        )
    covering.firstOrNull { isInstalled(it.id) }?.let { return PlaceCoverage.InstalledCity(it) }
    return covering.firstOrNull()?.let(PlaceCoverage::CityToInstall) ?: PlaceCoverage.NoCity
}
