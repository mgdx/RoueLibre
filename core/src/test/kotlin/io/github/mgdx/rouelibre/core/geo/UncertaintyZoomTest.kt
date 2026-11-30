package io.github.mgdx.rouelibre.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the zoom that keeps a fix's uncertainty circle on the screen
 * (SPEC §7.1).
 *
 * The anomaly held shut: a coarse fix — "approximate location, only this
 * time" on a Fairphone 3, a kilometre off — framed at the street's zoom, its
 * circle wider than the screen and so invisible, the user taking a guess for
 * a measurement.
 */
class UncertaintyZoomTest {

    private val lille = Coordinates(50.6371, 3.0630)

    private fun fix(accuracyMetres: Double?, at: Coordinates = lille) =
        PositionFix(at, accuracyMetres, 1_000L)

    /** A phone 360 dp across at a density of 3, as the Fairphone 3's. */
    private fun PositionFix.zoom(usual: Double = STREET) =
        zoomShowingUncertainty(usual, viewportShortSidePixels = 1_080.0, pixelsPerDp = 3.0)

    @Test
    fun `a satellite fix keeps the usual zoom`() {
        assertEquals(STREET, fix(6.0).zoom(), 0.0)
    }

    @Test
    fun `a fix without an accuracy keeps the usual zoom`() {
        assertEquals(STREET, fix(null).zoom(), 0.0)
    }

    @Test
    fun `a fix at the threshold keeps the usual zoom`() {
        assertEquals(STREET, fix(25.0).zoom(), 0.0)
    }

    @Test
    fun `a fix of eighty-five metres backs off`() {
        assertTrue(fix(85.0).zoom() < STREET)
    }

    @Test
    fun `a fix a kilometre wide is framed on a neighbourhood or a town`() {
        val zoom = fix(1_000.0).zoom()
        assertTrue("$zoom", zoom in 11.5..13.5)
    }

    /** The point of the computation: the ring fits in three fifths of the side. */
    @Test
    fun `the circle spans three fifths of the shorter side`() {
        val zoom = fix(1_000.0).zoom()
        val metresPerDp = 2 * Math.PI * 6_378_137.0 / 512.0 *
            Math.cos(Math.toRadians(lille.latitude)) / Math.pow(2.0, zoom)
        assertEquals(0.6 * 360.0, 2_000.0 / metresPerDp, 1e-6)
    }

    @Test
    fun `further north the same circle needs a wider zoom`() {
        val oslo = Coordinates(59.9139, 10.7522)
        val seville = Coordinates(37.3891, -5.9845)
        assertTrue(fix(1_000.0, oslo).zoom() < fix(1_000.0, seville).zoom())
    }

    @Test
    fun `a denser screen of the same pixels shows less ground`() {
        val dense = fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, pixelsPerDp = 3.0)
        val coarse = fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, pixelsPerDp = 1.5)
        assertEquals(1.0, coarse - dense, 1e-9)
    }

    @Test
    fun `a closer usual zoom is capped the same`() {
        assertEquals(fix(1_000.0).zoom(), fix(1_000.0).zoom(usual = 18.0), 1e-9)
    }

    @Test
    fun `a view not yet measured keeps the usual zoom`() {
        assertEquals(STREET, fix(1_000.0).zoomShowingUncertainty(STREET, 0.0, 3.0), 0.0)
    }

    private companion object {
        const val STREET = 16.0
    }
}
