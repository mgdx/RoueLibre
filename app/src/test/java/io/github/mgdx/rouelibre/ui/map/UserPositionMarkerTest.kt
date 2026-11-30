package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Polygon

/**
 * Tests what the map draws around and under the user's point (SPEC §7.1).
 *
 * The case worth writing down is the stale one: a fix nobody has followed for
 * a minute greys its disc, and a circle of uncertainty left full beside it
 * went on asserting the measurement the grey denies — eighty metres of tint
 * around a position last seen long ago, on the map as on the journey result.
 */
class UserPositionMarkerTest {

    private fun fix(accuracyMetres: Double?, bearingDegrees: Double? = null) = PositionFix(
        coordinates = Coordinates(43.3, 5.4),
        accuracyMetres = accuracyMetres,
        takenAtMillis = 10_000,
        bearingDegrees = bearingDegrees,
    )

    private fun count(collection: FeatureCollection): Int = collection.features().orEmpty().size

    @Test
    fun `a coarse fresh fix is circled`() {
        val features = UserPositionMarker.accuracyFeatureFor(fix(85.0), stale = false).features()

        assertEquals(1, features.orEmpty().size)
        assertTrue(features!!.single().geometry() is Polygon)
    }

    @Test
    fun `a coarse fix is circled by default, the call without staleness`() {
        assertEquals(1, count(UserPositionMarker.accuracyFeatureFor(fix(85.0))))
    }

    @Test
    fun `a coarse stale fix is not circled`() {
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(fix(85.0), stale = true)))
    }

    @Test
    fun `a precise fix is not circled, fresh or stale`() {
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(fix(25.0), stale = false)))
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(fix(8.0), stale = true)))
    }

    @Test
    fun `a fix announcing no accuracy is not circled`() {
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(fix(null), stale = false)))
    }

    @Test
    fun `no fix draws neither the point nor the circle`() {
        // What `UserPositionDisplay.show(null)` writes into both sources:
        // disc, cone and circle all gone at once.
        assertEquals(0, count(UserPositionMarker.featureFor(null)))
        assertEquals(0, count(UserPositionMarker.featureFor(null, stale = true)))
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(null)))
        assertEquals(0, count(UserPositionMarker.accuracyFeatureFor(null, stale = true)))
    }

    @Test
    fun `a stale point stays drawn, grey and without its cone`() {
        val point = UserPositionMarker.featureFor(fix(85.0, bearingDegrees = 90.0), stale = true)
            .features()!!.single()

        assertTrue(point.getBooleanProperty(UserPositionMarker.STALE_PROPERTY))
        assertFalse(point.hasProperty(UserPositionMarker.BEARING_PROPERTY))
    }
}
