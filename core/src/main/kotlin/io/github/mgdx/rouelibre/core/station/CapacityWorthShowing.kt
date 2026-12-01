package io.github.mgdx.rouelibre.core.station

/**
 * The capacity worth printing beside a station's counts, or `null` where it
 * would mislead (SPEC §7.2, since 1 December 2026).
 *
 * A capacity is shown to put the counts on a scale — "10 bikes of 20 docking
 * points". Two capacities do the opposite, and are left out:
 *
 *  · **nought**: a station holding bikes has at least one dock, or is a zone
 *    that has none to count. BreizhGo's Lorient Gare Ferroviaire, on
 *    1 December 2026, declared `capacity: 0` with ten bikes standing and its
 *    ten docks out of service, and the list read "0 docking points" under
 *    "10 bikes";
 *  · **less than what the station is said to hold**: the bikes available plus
 *    the free docks counted cannot exceed the docks there are, so a capacity
 *    below them is a figure the feed has not kept up to date.
 *
 * This is a display decision and nothing else: the capacity is stored as the
 * feed sent it, because the readings of §4.1 that decide which stations take
 * any bike back weigh whether a station publishes a capacity at all, and a
 * nought turned into "none" there would read a rack with its docks out of
 * service as one taking any bike.
 *
 * @param capacity the capacity the feed declared, if any.
 * @param bikesCounted the bikes available that the figure is set beside, or
 *   nought where none is shown.
 * @param docksCounted the free docks counted beside it, or nought where none
 *   is shown or where no count limits returns — a figure that measures
 *   nothing (§4.1) has no business being held against the capacity.
 */
public fun capacityWorthShowing(
    capacity: Int?,
    bikesCounted: Int = 0,
    docksCounted: Int = 0,
): Int? = capacity?.takeIf { it > 0 && it >= bikesCounted + docksCounted }

/**
 * The station's capacity worth printing beside its last known state (see
 * [capacityWorthShowing]). Without a state, only a nought is left out.
 */
public val StationWithAvailability.capacityWorthShowing: Int?
    get() = capacityWorthShowing(
        capacity = station.capacity,
        bikesCounted = availability?.bikesAvailable ?: 0,
        docksCounted = availability
            ?.takeUnless { it.hasUnlimitedDocks }
            ?.docksAvailable
            ?: 0,
    )
