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
 *  · **less than the free docks counted**: a free dock is a dock, so a
 *    capacity below them is a figure the feed has not kept up to date.
 *
 * **Bikes past the capacity do not call it into question.** They stand beside
 * a full rack, which networks taking bikes back past their capacity do (§4.1,
 * fourth case: Frelo, 15 bikes at a six-dock station), or in an overflow the
 * feed does not tell from a capacity lagging behind its rack — Vélib', 49
 * bikes and 8 free docks at a station declaring 42. Either way the docks are
 * real, and "6 docking points" under "15 bikes" says how the station stands.
 *
 * This is a display decision and nothing else: the capacity is stored as the
 * feed sent it, because the readings of §4.1 that decide which stations take
 * any bike back weigh whether a station publishes a capacity at all, and a
 * nought turned into "none" there would read a rack with its docks out of
 * service as one taking any bike.
 *
 * @param capacity the capacity the feed declared, if any.
 * @param docksCounted the free docks counted at the station, or nought where
 *   none is counted or where no count limits returns — a figure that
 *   measures nothing (§4.1) has no business being held against the capacity.
 */
public fun capacityWorthShowing(capacity: Int?, docksCounted: Int = 0): Int? =
    capacity?.takeIf { it > 0 && it >= docksCounted }

/**
 * The station's capacity worth printing beside its last known state (see
 * [capacityWorthShowing]). Without a state, only a nought is left out.
 */
public val StationWithAvailability.capacityWorthShowing: Int?
    get() = capacityWorthShowing(
        capacity = station.capacity,
        docksCounted = availability
            ?.takeUnless { it.hasUnlimitedDocks }
            ?.docksAvailable
            ?: 0,
    )
