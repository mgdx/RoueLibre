package io.github.mgdx.rouelibre.data.location

import io.github.mgdx.rouelibre.core.geo.PositionFix

/**
 * What following the device reports: a fix, or the news that there will be
 * none for now.
 *
 * **Location switched off is an event, not a silence.** Read as a silence it
 * looked exactly like a device under a roof, and the point stayed on the map,
 * circle and all, asserting a position the user had just told the system to
 * stop measuring (SPEC §7.1).
 */
sealed interface LocationReading {

    /** A position, as a provider reported it. */
    data class Fix(val fix: PositionFix) : LocationReading

    /**
     * Location is switched off on the device. The subscription stays open: the
     * next [Fix] arrives the moment it is switched back on.
     */
    data object LocationOff : LocationReading
}
