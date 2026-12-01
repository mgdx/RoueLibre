package io.github.mgdx.rouelibre.ui

import io.github.mgdx.rouelibre.core.config.CityEntry
import io.github.mgdx.rouelibre.core.config.PlaceCoverage
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What follows, for a received point, from the city that covers it
 * (SPEC §7.8).
 */
class ReceivedPlaceStepTest {

    @Test
    fun `a place the city in service covers is routed as before`() {
        assertEquals(PlaceStep.Proceed, stepFor(PlaceCoverage.ServedHere))
    }

    @Test
    fun `a place no city covers is shown outside as before`() {
        assertEquals(PlaceStep.Proceed, stepFor(PlaceCoverage.NoCity))
    }

    @Test
    fun `a place received before any city is chosen is left as it was`() {
        assertEquals(PlaceStep.Proceed, stepFor(PlaceCoverage.NothingChosen))
    }

    @Test
    fun `a city fully installed is switched to before the place is taken up`() {
        assertEquals(
            PlaceStep.SwitchThenProceed(PARIS.id),
            stepFor(PlaceCoverage.InstalledCity(PARIS)),
        )
    }

    @Test
    fun `a city to install is offered`() {
        assertEquals(PlaceStep.Offer(PARIS), stepFor(PlaceCoverage.CityToInstall(PARIS)))
    }

    private companion object {
        val PARIS_BOX = BoundingBox(48.75, 2.20, 48.95, 2.50)
        val PARIS = CityEntry(
            id = "velib",
            displayName = "Vélib'",
            mainCity = "Paris",
            operator = "",
            country = "FR",
            boundingBox = PARIS_BOX,
            centre = PARIS_BOX.centre,
            stationCount = null,
            stationSamples = emptyList(),
            gbfsDiscoveryUrl = "https://example.org/gbfs.json",
            manifestUrl = "https://example.org/manifest.json",
            dataSizeBytes = null,
            releaseTag = null,
        )
    }
}
