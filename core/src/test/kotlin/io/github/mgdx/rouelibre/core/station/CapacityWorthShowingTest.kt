package io.github.mgdx.rouelibre.core.station

import io.github.mgdx.rouelibre.core.geo.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tests of the capacity printed beside a station's counts (SPEC §7.2).
 */
class CapacityWorthShowingTest {

    private fun station(
        capacity: Int?,
        bikes: Int,
        docks: Int?,
        writtenFromCapacity: Boolean = false,
    ) = joinStationsWithAvailability(
        listOf(Station("s", "s", Coordinates(47.75, -3.37), capacity, null)),
        listOf(
            StationAvailability(
                stationId = "s",
                bikesAvailable = bikes,
                docksAvailable = docks,
                isInstalled = true,
                isRenting = true,
                isReturning = true,
                reportedAt = null,
            ),
        ),
        writesDocksFromCapacitySettled = writtenFromCapacity,
    ).single()

    @Test
    fun `BreizhGo's Lorient Gare Ferroviaire shows no capacity under its ten bikes`() {
        // 1 December 2026: `capacity: 0` in station_information, ten bikes and
        // `num_docks_disabled: 10` in station_status, nought free docks.
        val lorient = station(capacity = 0, bikes = 10, docks = 0)

        assertNull(lorient.capacityWorthShowing)
        // The capacity stays as the feed sent it, so the rack is still read as
        // full rather than as taking any bike back (§4.1).
        val state = lorient.availability!!
        assertFalse(state.hasUnlimitedDocks)
        assertFalse(state.canAcceptBike)
    }

    @Test
    fun `a capacity holding the bikes and free docks is shown`() {
        assertEquals(20, station(capacity = 20, bikes = 10, docks = 10).capacityWorthShowing)
        assertEquals(20, station(capacity = 20, bikes = 3, docks = 12).capacityWorthShowing)
    }

    @Test
    fun `a capacity below the bikes plus the free docks is not`() {
        // Vélib', 49 bikes and 8 free docks at a declared 42.
        assertNull(station(capacity = 42, bikes = 49, docks = 8).capacityWorthShowing)
        assertNull(station(capacity = 10, bikes = 6, docks = 5).capacityWorthShowing)
    }

    @Test
    fun `a free docks figure that measures nothing is not held against the capacity`() {
        // Auch-Vélo'c: ten free docks beside ten bikes at a ten-dock station,
        // a figure written from the capacity (§4.1).
        assertEquals(
            10,
            station(capacity = 10, bikes = 10, docks = 10, writtenFromCapacity = true)
                .capacityWorthShowing,
        )
        assertEquals(15, station(capacity = 15, bikes = 4, docks = null).capacityWorthShowing)
    }

    @Test
    fun `no capacity stays no capacity`() {
        assertNull(station(capacity = null, bikes = 3, docks = 2).capacityWorthShowing)
    }

    @Test
    fun `without a state only a nought is left out`() {
        val unknown = { capacity: Int? ->
            StationWithAvailability(
                Station("s", "s", Coordinates(47.75, -3.37), capacity, null),
                null,
            )
        }
        assertNull(unknown(0).capacityWorthShowing)
        assertEquals(12, unknown(12).capacityWorthShowing)
    }

    @Test
    fun `the journey's single count is checked on its own`() {
        assertNull(capacityWorthShowing(0, bikesCounted = 10))
        assertNull(capacityWorthShowing(5, docksCounted = 6))
        assertEquals(12, capacityWorthShowing(12, bikesCounted = 4))
        assertEquals(12, capacityWorthShowing(12))
    }
}
