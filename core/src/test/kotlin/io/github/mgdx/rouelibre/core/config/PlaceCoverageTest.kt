package io.github.mgdx.rouelibre.core.config

import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests of the choice of the city covering a place another application sent
 * (SPEC §7.8): the city in service, another one installed, one to install, or
 * none.
 */
class PlaceCoverageTest {

    @Test
    fun `a place inside the city in service stays with it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_LILLE,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.ActiveCity, coverage)
    }

    @Test
    fun `a city in service that declares no box covers the place`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_PARIS,
            activeCityId = LILLE.id,
            activeArea = null,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.ActiveCity, coverage)
    }

    @Test
    fun `a place in another installed city switches to it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_PARIS,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { it == PARIS.id },
        )

        assertEquals(PlaceCoverage.InstalledCity(PARIS), coverage)
    }

    @Test
    fun `a place in a city not installed offers it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_PARIS,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { it == LILLE.id },
        )

        assertEquals(PlaceCoverage.CityToInstall(PARIS), coverage)
    }

    @Test
    fun `a place no city covers is covered by none`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_THE_MORVAN,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.NoCity, coverage)
    }

    @Test
    fun `a city whose stations are near but whose box leaves the place out does not cover it`() {
        // A place just past Lille's box, ten kilometres from its stations: the
        // proposal of §15.1 would name Lille, but its graph stops at the box.
        val nearLille = Coordinates(50.50, 3.05)

        val coverage = catalogue(LILLE, PARIS).coverageOf(
            nearLille,
            activeCityId = PARIS.id,
            activeArea = PARIS.boundingBox,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.NoCity, coverage)
    }

    @Test
    fun `the city in service wins an overlap`() {
        val coverage = catalogue(GREATER_PARIS, PARIS).coverageOf(
            IN_PARIS,
            activeCityId = GREATER_PARIS.id,
            activeArea = GREATER_PARIS.boundingBox,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.ActiveCity, coverage)
    }

    @Test
    fun `an installed city wins an overlap over one to download`() {
        // Paris is the nearer of the two, but Greater Paris is already there.
        val coverage = catalogue(PARIS, GREATER_PARIS).coverageOf(
            IN_PARIS,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { it == GREATER_PARIS.id },
        )

        assertEquals(PlaceCoverage.InstalledCity(GREATER_PARIS), coverage)
    }

    @Test
    fun `between two installed cities the nearer one wins`() {
        val coverage = catalogue(GREATER_PARIS, PARIS).coverageOf(
            IN_PARIS,
            activeCityId = LILLE.id,
            activeArea = LILLE.boundingBox,
            isInstalled = { true },
        )

        assertEquals(PlaceCoverage.InstalledCity(PARIS), coverage)
    }

    @Test
    fun `two cities alike in every other way are told apart by their identifier, whatever the file's order`() {
        val first = city("alpha", PARIS.boundingBox, displayName = "Same")
        val second = city("beta", PARIS.boundingBox, displayName = "Same")

        listOf(catalogue(first, second), catalogue(second, first)).forEach {
            val coverage = it.coverageOf(
                IN_PARIS,
                activeCityId = LILLE.id,
                activeArea = LILLE.boundingBox,
                isInstalled = { false },
            )
            assertEquals(PlaceCoverage.CityToInstall(first), coverage)
        }
    }

    private companion object {
        val IN_LILLE = Coordinates(50.6366, 3.0635)
        val IN_PARIS = Coordinates(48.8566, 2.3522)
        val IN_THE_MORVAN = Coordinates(47.2, 4.0)

        val LILLE = city("vlille", BoundingBox(50.55, 2.85, 50.80, 3.30))
        val PARIS = city("velib", BoundingBox(48.75, 2.20, 48.95, 2.50))

        /** A wider network over Paris, whose centre lies further from it. */
        val GREATER_PARIS = city("greater", BoundingBox(48.30, 1.40, 49.30, 3.60))

        fun catalogue(vararg cities: CityEntry) = CityCatalogue(
            catalogueVersion = 1,
            generatedAt = null,
            catalogueUrl = null,
            cities = cities.toList(),
        )

        fun city(id: String, box: BoundingBox, displayName: String = id) = CityEntry(
            id = id,
            displayName = displayName,
            mainCity = null,
            operator = "",
            country = "FR",
            boundingBox = box,
            centre = box.centre,
            stationCount = null,
            // Measured on their box, as a catalogue without samples is: inside
            // both boxes, both distances are nil and the centre decides.
            stationSamples = emptyList(),
            gbfsDiscoveryUrl = "https://example.org/gbfs.json",
            manifestUrl = "https://example.org/manifest.json",
            dataSizeBytes = null,
            releaseTag = null,
        )
    }
}
