package io.github.mgdx.rouelibre.ui.about

import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.config.ActiveCity
import io.github.mgdx.rouelibre.core.config.AddressSource
import io.github.mgdx.rouelibre.core.config.CityConfiguration
import io.github.mgdx.rouelibre.core.config.CityConfigurationReader
import io.github.mgdx.rouelibre.core.config.WithdrawnCity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which producer the "about" screen credits for the addresses (SPEC §4.5).
 *
 * The screen named the Base Adresse Nationale whatever the city, and so
 * credited a French dataset for the addresses of Roquetas de Mar and of
 * Schleswig, which come from OpenStreetMap (SPEC §4.3).
 */
class AddressCreditsTest {

    @Test
    fun `a French city credits the Base Adresse Nationale alone`() {
        assertEquals(
            setOf(AddressSource.BASE_ADRESSE_NATIONALE),
            addressCredits(served(addressSource = "ban")),
        )
    }

    @Test
    fun `a city whose addresses come from OpenStreetMap credits OpenStreetMap alone`() {
        assertEquals(
            setOf(AddressSource.OPENSTREETMAP),
            addressCredits(served(addressSource = "openstreetmap")),
        )
    }

    @Test
    fun `with no city chosen both sources are credited`() {
        assertEquals(AddressSource.entries.toSet(), addressCredits(ActiveCity.None))
    }

    @Test
    fun `a city absent from this version credits both sources`() {
        // Its index may still be on the device; no configuration names its source.
        val absent = ActiveCity.NoLongerServed(id = "gone", withdrawal = null)

        assertEquals(AddressSource.entries.toSet(), addressCredits(absent))
    }

    @Test
    fun `a city withdrawn from the catalogue credits both sources`() {
        // Withdrawn even while this build still carries its configuration
        // (HeldCatalogues.resolve): the source is not read from it.
        val withdrawn = ActiveCity.NoLongerServed(
            id = "gone",
            withdrawal = WithdrawnCity(id = "gone", displayName = "Gone", mainCity = "Nowhere"),
        )

        assertEquals(AddressSource.entries.toSet(), addressCredits(withdrawn))
    }

    @Test
    fun `a city naming no known source credits both rather than guess`() {
        assertEquals(AddressSource.entries.toSet(), addressCredits(served(addressSource = null)))
        assertEquals(
            AddressSource.entries.toSet(),
            addressCredits(served(addressSource = "cadastre")),
        )
    }

    private fun served(addressSource: String?): ActiveCity {
        val sources = addressSource?.let {
            """"dataSources": { "addressSource": "$it" },"""
        }.orEmpty()
        val document = """
            {
              $sources
              "network": {
                "id": "example",
                "displayName": "Example",
                "operator": "Example",
                "defaultLanguage": "en"
              },
              "gbfs": { "discoveryUrl": "https://example.org/gbfs.json" },
              "map": {
                "defaultCenterLatitude": 50.0,
                "defaultCenterLongitude": 3.0,
                "defaultZoom": 12.0,
                "minZoom": 10,
                "maxZoom": 16
              },
              "dataRelease": { "manifestUrl": "https://example.org/manifest.json" }
            }
        """.trimIndent()
        val configuration: CityConfiguration =
            (CityConfigurationReader.read(document) as Outcome.Success).value
        return ActiveCity.Served(configuration)
    }
}
