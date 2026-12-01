package io.github.mgdx.rouelibre.core.config

import io.github.mgdx.rouelibre.core.data.DatasetKind
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the choice of the city covering a place another application sent
 * (SPEC §7.8): the city in service, another one installed, one to install, or
 * none.
 */
class PlaceCoverageTest {

    @Test
    fun `a place inside the city in service stays with it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_LILLE, IN_LILLE_SERVICE, ALL)

        assertEquals(PlaceCoverage.ServedHere, coverage)
    }

    @Test
    fun `a city in service that declares no box covers the place`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_PARIS,
            CityInService.Served(LILLE.id, area = null),
            ALL,
        )

        assertEquals(PlaceCoverage.ServedHere, coverage)
    }

    @Test
    fun `before any city is chosen nothing is matched`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_PARIS, CityInService.NoneChosen, ALL)

        assertEquals(PlaceCoverage.NothingChosen, coverage)
    }

    @Test
    fun `a place in another installed city switches to it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE) {
            if (it == PARIS.id) EVERY_SET else emptySet()
        }

        assertEquals(PlaceCoverage.InstalledCity(PARIS), coverage)
    }

    @Test
    fun `a place in a city not installed offers it`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE) {
            if (it == LILLE.id) EVERY_SET else emptySet()
        }

        assertEquals(PlaceCoverage.CityToInstall(PARIS), coverage)
    }

    @Test
    fun `a city with only part of its sets is one to install`() {
        // The tiles and the graph, but no address index: the link would open
        // without its street, and a search in words would find nothing.
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE) {
            if (it == PARIS.id) setOf(DatasetKind.Tiles, DatasetKind.Routing) else emptySet()
        }

        assertEquals(PlaceCoverage.CityToInstall(PARIS), coverage)
    }

    @Test
    fun `a place no city covers is covered by none`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(IN_THE_MORVAN, IN_LILLE_SERVICE, ALL)

        assertEquals(PlaceCoverage.NoCity, coverage)
    }

    @Test
    fun `a city whose stations are near but whose box leaves the place out does not cover it`() {
        // A place just past Lille's box, ten kilometres from its stations: the
        // proposal of §15.1 would name Lille, but its graph stops at the box.
        val nearLille = Coordinates(50.50, 3.05)
        val inParis = CityInService.Served(PARIS.id, PARIS.boundingBox)

        val coverage = catalogue(LILLE, PARIS).coverageOf(nearLille, inParis, ALL)

        assertEquals(PlaceCoverage.NoCity, coverage)
    }

    @Test
    fun `a city no longer served gives way to an installed city over the place`() {
        // Its box would still hold the place, were it in the catalogue: a
        // withdrawn network covers nothing all the same.
        val withdrawn = city("gone", PARIS.boundingBox)

        val coverage = catalogue(withdrawn, PARIS).coverageOf(
            IN_PARIS,
            CityInService.NoLongerServed(withdrawn.id),
            ALL,
        )

        assertEquals(PlaceCoverage.InstalledCity(PARIS), coverage)
    }

    @Test
    fun `a city no longer served offers the city to install over the place`() {
        val coverage = catalogue(LILLE, PARIS).coverageOf(
            IN_PARIS,
            CityInService.NoLongerServed("gone"),
            NONE,
        )

        assertEquals(PlaceCoverage.CityToInstall(PARIS), coverage)
    }

    @Test
    fun `the city in service wins an overlap`() {
        val coverage = catalogue(GREATER_PARIS, PARIS).coverageOf(
            IN_PARIS,
            CityInService.Served(GREATER_PARIS.id, GREATER_PARIS.boundingBox),
            ALL,
        )

        assertEquals(PlaceCoverage.ServedHere, coverage)
    }

    @Test
    fun `an installed city wins an overlap over one to download`() {
        // Paris is the nearer of the two, but Greater Paris is already there.
        val coverage = catalogue(PARIS, GREATER_PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE) {
            if (it == GREATER_PARIS.id) EVERY_SET else emptySet()
        }

        assertEquals(PlaceCoverage.InstalledCity(GREATER_PARIS), coverage)
    }

    @Test
    fun `between two installed cities the nearer one wins`() {
        val coverage = catalogue(GREATER_PARIS, PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE, ALL)

        assertEquals(PlaceCoverage.InstalledCity(PARIS), coverage)
    }

    @Test
    fun `the nearest station decides before the nearest centre`() {
        // Both boxes are the same and both centres are its centre; one network
        // has a station at the place itself, the other ten kilometres off.
        val box = BoundingBox(48.70, 2.10, 49.00, 2.60)
        val farStations = city("far", box, stations = listOf(Coordinates(48.95, 2.45)))
        val nearStations = city("near", box, stations = listOf(IN_PARIS))

        listOf(catalogue(farStations, nearStations), catalogue(nearStations, farStations))
            .forEach {
                assertEquals(
                    PlaceCoverage.CityToInstall(nearStations),
                    it.coverageOf(IN_PARIS, IN_LILLE_SERVICE, NONE),
                )
            }
    }

    @Test
    fun `two cities alike otherwise are told apart by their identifier, whatever the file order`() {
        val first = city("alpha", PARIS.boundingBox, displayName = "Same")
        val second = city("beta", PARIS.boundingBox, displayName = "Same")

        listOf(catalogue(first, second), catalogue(second, first)).forEach {
            val coverage = it.coverageOf(IN_PARIS, IN_LILLE_SERVICE, NONE)
            assertEquals(PlaceCoverage.CityToInstall(first), coverage)
        }
    }

    @Test
    fun `the disk is asked only about the cities over the place`() {
        val asked = mutableListOf<String>()

        catalogue(LILLE, PARIS, GREATER_PARIS).coverageOf(IN_PARIS, IN_LILLE_SERVICE) {
            asked += it
            emptySet()
        }

        assertEquals(setOf(PARIS.id, GREATER_PARIS.id), asked.toSet())
    }

    @Test
    fun `nothing is asked of the disk when the city in service covers the place`() {
        catalogue(LILLE, PARIS).coverageOf(IN_LILLE, IN_LILLE_SERVICE) {
            error("the disk was asked about $it")
        }
    }

    @Test
    fun `a link into the city being installed keeps the install`() {
        assertTrue(keepsTheInstall(IN_PARIS, PARIS))
    }

    @Test
    fun `a link elsewhere drops the install`() {
        assertFalse(keepsTheInstall(IN_LILLE, PARIS))
    }

    @Test
    fun `a city the catalogue no longer names keeps nothing`() {
        assertFalse(keepsTheInstall(IN_PARIS, installing = null))
    }

    private companion object {
        val IN_LILLE = Coordinates(50.6366, 3.0635)
        val IN_PARIS = Coordinates(48.8566, 2.3522)
        val IN_THE_MORVAN = Coordinates(47.2, 4.0)

        val LILLE = city("vlille", BoundingBox(50.55, 2.85, 50.80, 3.30))
        val PARIS = city("velib", BoundingBox(48.75, 2.20, 48.95, 2.50))

        /** A wider network over Paris, whose centre lies further from it. */
        val GREATER_PARIS = city("greater", BoundingBox(48.30, 1.40, 49.30, 3.60))

        val IN_LILLE_SERVICE = CityInService.Served(LILLE.id, LILLE.boundingBox)

        val EVERY_SET = DatasetKind.entries.toSet()
        val ALL: (String) -> Set<DatasetKind> = { EVERY_SET }
        val NONE: (String) -> Set<DatasetKind> = { emptySet() }

        fun catalogue(vararg cities: CityEntry) = CityCatalogue(
            catalogueVersion = 1,
            generatedAt = null,
            catalogueUrl = null,
            cities = cities.toList(),
        )

        /**
         * A city of the catalogue. Without [stations] it is measured on its
         * box, as a catalogue without samples is: inside two boxes, both
         * distances are nil and the centre decides.
         */
        fun city(
            id: String,
            box: BoundingBox,
            displayName: String = id,
            stations: List<Coordinates> = emptyList(),
        ) = CityEntry(
            id = id,
            displayName = displayName,
            mainCity = null,
            operator = "",
            country = "FR",
            boundingBox = box,
            centre = box.centre,
            stationCount = null,
            stationSamples = stations,
            gbfsDiscoveryUrl = "https://example.org/gbfs.json",
            manifestUrl = "https://example.org/manifest.json",
            dataSizeBytes = null,
            releaseTag = null,
        )
    }
}
