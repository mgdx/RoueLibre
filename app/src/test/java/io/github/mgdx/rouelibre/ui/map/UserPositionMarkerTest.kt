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
 *
 * [UserPositionMarker.drawingFor] is what `UserPositionDisplay` writes into
 * its two sources, and the only thing it writes: testing it tests the display's
 * wiring, which the MapLibre sources keep off the JVM.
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
    fun `a coarse fresh fix is drawn with its circle`() {
        val drawing = UserPositionMarker.drawingFor(fix(85.0), stale = false)

        assertEquals(1, count(drawing.point))
        assertEquals(1, count(drawing.circle))
        assertTrue(drawing.circle.features()!!.single().geometry() is Polygon)
    }

    @Test
    fun `a coarse stale fix keeps its point and loses its circle`() {
        val drawing = UserPositionMarker.drawingFor(fix(85.0), stale = true)

        assertEquals(1, count(drawing.point))
        assertEquals(0, count(drawing.circle))
    }

    @Test
    fun `a precise fix is not circled, fresh or stale`() {
        assertEquals(0, count(UserPositionMarker.drawingFor(fix(25.0), stale = false).circle))
        assertEquals(0, count(UserPositionMarker.drawingFor(fix(8.0), stale = true).circle))
    }

    @Test
    fun `a fix announcing no accuracy is not circled`() {
        assertEquals(0, count(UserPositionMarker.drawingFor(fix(null), stale = false).circle))
    }

    @Test
    fun `no fix clears the point, its cone and its circle`() {
        // The contract of `UserPositionDisplay.show(null)`: everything leaves
        // the map at once, whatever staleness the call carries.
        for (stale in listOf(false, true)) {
            val drawing = UserPositionMarker.drawingFor(null, stale)

            assertEquals(0, count(drawing.point))
            assertEquals(0, count(drawing.circle))
        }
    }

    @Test
    fun `a stale point is grey and without its cone`() {
        val point = UserPositionMarker.drawingFor(fix(85.0, bearingDegrees = 90.0), stale = true)
            .point.features()!!.single()

        assertTrue(point.getBooleanProperty(UserPositionMarker.STALE_PROPERTY))
        assertFalse(point.hasProperty(UserPositionMarker.BEARING_PROPERTY))
    }

    @Test
    fun `a fresh moving point carries its cone`() {
        val point = UserPositionMarker.drawingFor(fix(8.0, bearingDegrees = 90.0), stale = false)
            .point.features()!!.single()

        assertFalse(point.getBooleanProperty(UserPositionMarker.STALE_PROPERTY))
        val bearing = point.getNumberProperty(UserPositionMarker.BEARING_PROPERTY).toDouble()
        assertEquals(90.0, bearing, 0.0)
    }
}
