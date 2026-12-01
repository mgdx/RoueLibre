package io.github.mgdx.rouelibre.core.config

import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.distanceInMetresTo

/**
 * Where the application stands with its city, as far as a received place is
 * concerned (SPEC §7.8).
 *
 * [ActiveCity] carries a whole configuration; all the choice of a covering
 * city needs of it is an identifier and a box, which is what keeps that choice
 * testable without building one — see [inService].
 */
public sealed interface CityInService {

    /** No city has ever been chosen: the welcome sequence's question. */
    public data object NoneChosen : CityInService

    /**
     * A city this build serves.
     *
     * @property area its box, `null` when its configuration declares none.
     */
    public data class Served(val id: String, val area: BoundingBox?) : CityInService

    /** A city was chosen and is served no more (SPEC §15.1). */
    public data class NoLongerServed(val id: String) : CityInService
}

/** What a received place needs to know of the city in service. */
public fun ActiveCity.inService(): CityInService = when (this) {
    ActiveCity.None -> CityInService.NoneChosen
    is ActiveCity.Served ->
        CityInService.Served(configuration.network.id, configuration.boundingBox)
    is ActiveCity.NoLongerServed -> CityInService.NoLongerServed(id)
}

/**
 * Which city of the catalogue covers a place another application sent
 * (SPEC §7.8).
 *
 * Each answer calls for a different follow-up: the city in service routes to
 * the place as it always did, another city already installed is simply put
 * into service, a city not yet installed is offered for download, and a place
 * nobody serves is shown where it is with nothing computed.
 */
public sealed interface PlaceCoverage {

    /** The city in service covers the place. */
    public data object ServedHere : PlaceCoverage

    /**
     * No city has been chosen yet: the place is handled as it was before any
     * of this, the choice of a city being the welcome sequence's (§7.9).
     */
    public data object NothingChosen : PlaceCoverage

    /** Another city covers it, and all of its data is on the device. */
    public data class InstalledCity(val city: CityEntry) : PlaceCoverage

    /**
     * Another city covers it, and its data — all of it, or the part that is
     * missing — still has to be downloaded.
     */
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
 * holds the place. A city in service that declares no box is not taken to stop
 * short of the place. A city **no longer served** covers nothing: its feed is
 * gone, and another city installed over the place is worth more than it.
 *
 * **Then, among the others, one fully installed beats one to download**: it
 * serves the place at once, where the other costs a download that nothing
 * required. A city with only part of its sets is one to download — the
 * missing set would leave the link without a journey, or without the name of
 * its street. Ties after that are broken as [CityCatalogue.rank] breaks them —
 * the nearest station first, then the nearest centre, then the name — and by
 * the identifier last, which two cities never share: the same place and the
 * same catalogue always answer the same city, whatever order the file lists
 * them in.
 *
 * Pure, so that it can be tested on the JVM (SPEC §14).
 *
 * @param installedDatasets the sets of a city already on the device. Asked of
 *   the cities whose box holds the place, and of no other: each answer is a
 *   look at the disk.
 */
public fun CityCatalogue.coverageOf(
    place: Coordinates,
    inService: CityInService,
    installedDatasets: (String) -> Set<DatasetKind>,
): PlaceCoverage {
    val ruledOut = when (inService) {
        CityInService.NoneChosen -> return PlaceCoverage.NothingChosen
        is CityInService.Served -> {
            val area = inService.area
            if (area == null || place in area) return PlaceCoverage.ServedHere
            inService.id
        }
        is CityInService.NoLongerServed -> inService.id
    }
    val covering = cities
        .filter { it.id != ruledOut && place in it.boundingBox }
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
    covering.firstOrNull { holdsEverySet(installedDatasets(it.id)) }
        ?.let { return PlaceCoverage.InstalledCity(it) }
    return covering.firstOrNull()?.let(PlaceCoverage::CityToInstall) ?: PlaceCoverage.NoCity
}

/** Whether [installed] is the whole of what a city is served with (SPEC §4.4). */
public fun holdsEverySet(installed: Set<DatasetKind>): Boolean =
    installed.containsAll(DatasetKind.entries)

/**
 * Whether a link arriving while [installing] is being installed for an earlier
 * one keeps that install (SPEC §7.8): it does when the city being installed
 * covers the new place, which it is about to serve.
 *
 * @param installing the city being installed, `null` when the catalogue no
 *   longer names it — nothing is then kept.
 */
public fun keepsTheInstall(place: Coordinates, installing: CityEntry?): Boolean =
    installing != null && place in installing.boundingBox
