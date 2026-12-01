package io.github.mgdx.rouelibre.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the confinement that keeps the served area covering the screen.
 *
 * The box used here is Nantes', rounded: a little over a tenth of a degree each
 * way, which is what a conurbation's reference box actually looks like.
 */
class ViewportTest {

    private val area = BoundingBox(south = 47.15, west = -1.63, north = 47.27, east = -1.48)

    @Test
    fun `the centre is held a viewport's reach away from the edge`() {
        val centres = area.centresKeepingViewportInside(
            northwardReach = 0.02,
            southwardReach = 0.02,
            eastwardReach = 0.03,
            westwardReach = 0.03,
        )

        assertEquals(47.17, centres.south, 1e-9)
        assertEquals(47.25, centres.north, 1e-9)
        assertEquals(-1.60, centres.west, 1e-9)
        assertEquals(-1.51, centres.east, 1e-9)
    }

    @Test
    fun `a viewport reaching further north than south is held further from the north`() {
        // What Mercator does to a viewport: the same pixels above the centre
        // cover more degrees than those below it.
        val centres = area.centresKeepingViewportInside(
            northwardReach = 0.03,
            southwardReach = 0.02,
            eastwardReach = 0.0,
            westwardReach = 0.0,
        )

        assertEquals(47.17, centres.south, 1e-9)
        assertEquals(47.24, centres.north, 1e-9)
    }

    @Test
    fun `a viewport wider than the area leaves the centre no choice`() {
        val centres = area.centresKeepingViewportInside(
            northwardReach = 0.5,
            southwardReach = 0.5,
            eastwardReach = 0.5,
            westwardReach = 0.5,
        )

        assertEquals(area.centre.latitude, centres.south, 1e-9)
        assertEquals(area.centre.latitude, centres.north, 1e-9)
        assertEquals(area.centre.longitude, centres.west, 1e-9)
        assertEquals(area.centre.longitude, centres.east, 1e-9)
    }

    @Test
    fun `a viewport twice the area calls for one zoom step in`() {
        val zoom = area.zoomKeepingViewportInside(
            zoom = 11.0,
            visibleLatitudeSpan = 0.24,
            visibleLongitudeSpan = 0.06,
        )

        assertEquals(12.0, zoom, 1e-9)
    }

    @Test
    fun `a viewport already inside says how far out one may still go`() {
        val zoom = area.zoomKeepingViewportInside(
            zoom = 14.0,
            visibleLatitudeSpan = 0.03,
            visibleLongitudeSpan = 0.0375,
        )

        assertEquals(12.0, zoom, 1e-9)
    }

    @Test
    fun `the widest zoom is the one where the viewport fills the area exactly`() {
        val widest = area.zoomKeepingViewportInside(
            zoom = 13.0,
            visibleLatitudeSpan = 0.015,
            visibleLongitudeSpan = 0.02,
        )
        // At that zoom the shortfall is gone: measuring again from there asks
        // for no further step, which is what makes the limit stable while the
        // camera moves.
        val spread = Math.pow(2.0, 13.0 - widest)
        val settled = area.zoomKeepingViewportInside(
            zoom = widest,
            visibleLatitudeSpan = 0.015 * spread,
            visibleLongitudeSpan = 0.02 * spread,
        )

        assertEquals(widest, settled, 1e-9)
        assertTrue("the area must cover the screen", 0.02 * spread <= area.east - area.west + 1e-9)
    }

    @Test
    fun `an area without extent is left alone`() {
        val flat = BoundingBox(south = 47.15, west = -1.63, north = 47.15, east = -1.48)

        assertEquals(12.0, flat.zoomKeepingViewportInside(12.0, 0.01, 0.01), 1e-9)
    }

    @Test
    fun `Schleswig opens zoomed in on its stations rather than pushed off them`() {
        // The case seen on a Fairphone 3: the configured centre, the median of
        // the stations, six kilometres from the southern edge of a box that
        // reaches north-east to Kappeln. The reaches are those of a 393 by 785
        // dp map at the configured zoom of 10.6.
        val schleswig =
            BoundingBox(south = 54.469561, west = 9.479148, north = 54.713609, east = 10.038992)
        val stations = Coordinates(54.521309, 9.562377)
        val reaches = doubleArrayOf(0.10307, 0.10333, 0.08902, 0.08902)

        val pushed = schleswig.centresKeepingViewportInside(
            reaches[0],
            reaches[1],
            reaches[2],
            reaches[3],
        )
        assertFalse("the opening centre is pushed north at 10.6", stations in pushed)

        val zoom = schleswig.zoomHoldingTarget(
            stations,
            10.6,
            reaches[0],
            reaches[1],
            reaches[2],
            reaches[3],
        )
        assertEquals(11.6, zoom, 0.01)
        val closer = reaches.map { it / Math.pow(2.0, zoom - 10.6) }
        val held = schleswig.centresKeepingViewportInside(
            closer[0],
            closer[1],
            closer[2],
            closer[3],
        )
        assertTrue("the opening centre is held where it is", stations in held)
    }

    @Test
    fun `a target the viewport already fits around keeps its zoom`() {
        val zoom = area.zoomHoldingTarget(area.centre, 12.0, 0.02, 0.02, 0.03, 0.03)

        assertEquals(12.0, zoom, 1e-9)
    }

    @Test
    fun `a target on the edge is left to the confinement`() {
        val onTheEdge = Coordinates(area.south, area.centre.longitude)

        assertEquals(12.0, area.zoomHoldingTarget(onTheEdge, 12.0, 0.02, 0.02, 0.03, 0.03), 1e-9)
    }
}
