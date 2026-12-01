package io.github.mgdx.rouelibre.core.config

import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.station.VehicleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests of the city configuration reader.
 *
 * The first two replay the configurations the tools actually write, and not an
 * example composed for the occasion: what is verified is that the scripts and
 * the application agree on the one file that holds everything specific to a
 * conurbation (SPEC §15).
 */
class CityConfigurationTest {

    @Test
    fun `every configuration the tools write is readable`() {
        val configurations = publishedConfigurations()

        assertTrue("no configuration to read", configurations.isNotEmpty())
        configurations.forEach { (name, configuration) ->
            assertTrue(
                "network without an identifier in $name",
                configuration.network.id.isNotBlank(),
            )
            assertTrue("feed missing in $name", configuration.gbfs.discoveryUrl.isNotBlank())
        }
    }

    @Test
    fun `an aggregator's city names the operators it keeps, and no other city does`() {
        // sharedmobility.ch carries every operator of Switzerland; Zürich keeps
        // its bike-share ones alone (SPEC §15). Everywhere else the empty set
        // keeps the whole feed, which is what every city did before.
        val configurations = publishedConfigurations().toMap()

        val zurich = configurations.getValue("zurich.json").gbfs.providerIds
        assertTrue("velospot" in zurich)
        assertFalse("voiscooters.com" in zurich)
        assertTrue(
            configurations.filterKeys {
                it != "zurich.json"
            }.values.all { it.gbfs.providerIds.isEmpty() },
        )
        val minimal = CityConfigurationReader.read(MINIMAL_CONFIGURATION) as Outcome.Success
        assertTrue(minimal.value.gbfs.providerIds.isEmpty())
    }

    @Test
    fun `a city whose feed declares pedal-assist bikes says so`() {
        // The bolt on the bike glyphs (SPEC §7) hangs on this single field, and
        // tools/read_fleet.py writes it from the network's own vehicle_types
        // feed. At least one served network lends electric bikes and at least
        // one does not: a reader silently answering "false" everywhere would
        // pass every other test in this file.
        val fleets = publishedConfigurations().map { it.second.fleet.hasElectricBikes }

        assertTrue("no city declares pedal-assist bikes", fleets.any { it })
        assertTrue("no city declares a mechanical fleet", fleets.any { !it })
    }

    @Test
    fun `a mixed city carries the table its station counts are split with`() {
        // A city is called mixed only after tools/read_fleet.py has counted
        // both kinds at its stations, and the split shown to the user (SPEC
        // §7.2) is unreadable without the table: announcing one without the
        // other would leave the station sheet promising a detail it cannot
        // produce.
        val mixed = publishedConfigurations().filter { it.second.fleet.isMixed }

        assertTrue("no city lends both kinds", mixed.isNotEmpty())
        mixed.forEach { (name, configuration) ->
            assertTrue(
                "mixed city without a vehicle type table in $name",
                configuration.fleet.vehicleTypes.isNotEmpty(),
            )
            assertTrue(
                "no electric type in the table of $name",
                configuration.fleet.vehicleTypes.containsValue(VehicleKind.Electric),
            )
            assertTrue(
                "a mixed city that does not lend electric bikes in $name",
                configuration.fleet.hasElectricBikes,
            )
        }
    }

    @Test
    fun `a configuration saying nothing of its fleet is read as mechanical`() {
        // What a network whose feed declares no vehicle type leaves behind, and
        // what every configuration written before the fleet was ever read looks
        // like. The plain bike is then drawn: nobody verified a motor.
        val outcome = CityConfigurationReader.read(MINIMAL_CONFIGURATION)

        val configuration = (outcome as Outcome.Success).value
        assertFalse(configuration.fleet.hasElectricBikes)
        // And never mixed either: a split is shown only where bikes of both
        // kinds were counted, never where nothing was.
        assertFalse(configuration.fleet.isMixed)
        assertTrue(configuration.fleet.vehicleTypes.isEmpty())
        assertEquals("example", configuration.network.id)
    }

    @Test
    fun `every configuration names its country`() {
        // The routing profiles read the per-side cycleway tags, and which side
        // serves which direction is the country's business (SPEC §5): a
        // configuration without one would silently fall back on the right-hand
        // default, wrong in Dublin or Canterbury without a line of log.
        publishedConfigurations().forEach { (name, configuration) ->
            val country = configuration.country
            assertTrue("no country in $name", country != null)
            assertTrue(
                "country of $name is not an ISO 3166-1 alpha-2 code",
                country!!.length == 2 && country.all { it in 'A'..'Z' },
            )
        }
    }

    @Test
    fun `a configuration naming no country is read all the same`() {
        // A country is a convenience the routing profiles read, never a reason
        // to refuse a city: absent, the profiles keep their right-hand default.
        val outcome = CityConfigurationReader.read(MINIMAL_CONFIGURATION)

        assertEquals(null, (outcome as Outcome.Success).value.country)
    }

    @Test
    fun `every configuration names the source its addresses come from`() {
        // The "about" screen credits that source (SPEC §4.5): a configuration
        // the reader could not place would leave it guessing.
        val configurations = publishedConfigurations().toMap()

        configurations.forEach { (name, configuration) ->
            assertTrue("no known address source in $name", configuration.addressSource != null)
        }
        assertEquals(
            AddressSource.BASE_ADRESSE_NATIONALE,
            configurations.getValue("lille.json").addressSource,
        )
        assertEquals(
            AddressSource.OPENSTREETMAP,
            configurations.getValue("roquetas-de-mar.json").addressSource,
        )
        assertEquals(
            AddressSource.OPENSTREETMAP,
            configurations.getValue("schleswig.json").addressSource,
        )
    }

    @Test
    fun `an address source the reader does not know is not guessed at`() {
        val absent = CityConfigurationReader.read(MINIMAL_CONFIGURATION) as Outcome.Success
        assertEquals(null, absent.value.addressSource)
        val unknown = CityConfigurationReader.read(
            MINIMAL_CONFIGURATION.replace(
                "\"configVersion\": 1,",
                "\"configVersion\": 1, \"dataSources\": { \"addressSource\": \"cadastre\" },",
            ),
        ) as Outcome.Success
        assertEquals(null, unknown.value.addressSource)
    }

    private fun publishedConfigurations(): List<Pair<String, CityConfiguration>> {
        val directory = checkNotNull(System.getProperty("rouelibre.cityConfigurations")) {
            "configuration directory not supplied by the build"
        }
        return File(directory).listFiles { file -> file.extension == "json" }
            .orEmpty()
            .sortedBy { it.name }
            .map { file ->
                val outcome = CityConfigurationReader.read(file.readText())
                file.name to (outcome as Outcome.Success).value
            }
    }

    private companion object {
        val MINIMAL_CONFIGURATION = """
            {
              "configVersion": 1,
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
    }
}
