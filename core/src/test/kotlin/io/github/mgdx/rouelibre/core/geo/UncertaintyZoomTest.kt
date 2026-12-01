package io.github.mgdx.rouelibre.core.geo

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests of the zoom that keeps a fix's uncertainty circle on the screen
 * (SPEC §7.1).
 *
 * The anomaly held shut: a coarse fix — "approximate location, only this
 * time" on a Fairphone 3, a kilometre off — framed at the street's zoom, its
 * circle wider than the screen and so invisible, the user taking a guess for
 * a measurement.
 *
 * The expected zooms are figures worked out by hand, not the formula copied
 * back: the OpenStreetMap wiki's "Zoom levels" table gives 156 543.03 m per
 * pixel at zoom 0 on the equator for 256-pixel tiles, so 78 271.52 m per dp
 * for MapLibre's 512-dp ones. The circle's diameter has to fit in three fifths
 * of the shorter side, so the zoom is log2(78 271.52 · cos(latitude) · 0.6 ·
 * side / diameter). A tile of 256, or a radius taken for the diameter, is off
 * by a whole step and fails them.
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

    /** log2(78 271.52 · 0.6346 · 216 / 170) = 15.94. */
    @Test
    fun `a fix of eighty-five metres backs off a little`() {
        assertEquals(15.94, fix(85.0).zoom(), 0.01)
    }

    /** log2(78 271.52 · 0.6346 · 216 / 2 000) = 12.39: a neighbourhood. */
    @Test
    fun `a fix a kilometre wide in Lille is framed on a neighbourhood`() {
        assertEquals(12.39, fix(1_000.0).zoom(), 0.01)
    }

    /** log2(78 271.52 · 216 / 2 000) = 13.05 on the equator, 12.05 in Oslo. */
    @Test
    fun `the latitude counts`() {
        assertEquals(13.05, fix(1_000.0, Coordinates(0.0, 0.0)).zoom(), 0.01)
        assertEquals(12.05, fix(1_000.0, Coordinates(59.9139, 10.7522)).zoom(), 0.01)
    }

    @Test
    fun `a denser screen of the same pixels shows less ground`() {
        val dense = fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, pixelsPerDp = 3.0)
        val coarse = fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, pixelsPerDp = 1.5)
        assertEquals(1.0, coarse - dense, 1e-9)
    }

    /**
     * The journey result's map: a band 200 dp high in landscape, its height
     * the side the circle has to fit across. log2(78 271.52 · 0.6346 · 120 /
     * 2 000) = 11.54.
     */
    @Test
    fun `a small landscape view is measured by its height`() {
        val zoom = fix(
            1_000.0,
        ).zoomShowingUncertainty(18.0, viewportShortSidePixels = 600.0, pixelsPerDp = 3.0)
        assertEquals(11.54, zoom, 0.01)
    }

    @Test
    fun `a closer usual zoom is capped the same`() {
        assertEquals(fix(1_000.0).zoom(), fix(1_000.0).zoom(usual = 18.0), 1e-9)
    }

    @Test
    fun `a view not yet measured keeps the usual zoom`() {
        assertEquals(STREET, fix(1_000.0).zoomShowingUncertainty(STREET, 0.0, 3.0), 0.0)
    }

    @Test
    fun `a density nought or negative keeps the usual zoom`() {
        assertEquals(STREET, fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, 0.0), 0.0)
        assertEquals(STREET, fix(1_000.0).zoomShowingUncertainty(STREET, 1_080.0, -3.0), 0.0)
    }

    @Test
    fun `a narrower usual zoom is never brought closer`() {
        assertEquals(10.0, fix(1_000.0).zoom(usual = 10.0), 0.0)
    }

    /**
     * The circle fills the 360 dp of the Fairphone 3's shorter side at
     * log2(78 271.52 · 0.6346 · 360 / 2 000) = 13.12 for a kilometre.
     */
    @Test
    fun `a kilometre overflows past the zoom its circle fills the shorter side at`() {
        assertEquals(false, fix(1_000.0).overflowsAt(13.1))
        assertEquals(true, fix(1_000.0).overflowsAt(13.15))
    }

    @Test
    fun `the circle framed by locate me does not overflow`() {
        val framed = fix(800.0).zoom()
        assertEquals(false, fix(800.0).overflowsAt(framed))
    }

    @Test
    fun `a fix drawing no circle never overflows`() {
        assertEquals(false, fix(25.0).overflowsAt(22.0))
        assertEquals(false, fix(null).overflowsAt(22.0))
    }

    @Test
    fun `a view not yet measured has nothing to overflow`() {
        assertEquals(false, fix(1_000.0).uncertaintyOverflows(STREET, 0.0, 3.0))
    }

    private fun PositionFix.overflowsAt(zoom: Double) =
        uncertaintyOverflows(zoom, viewportShortSidePixels = 1_080.0, pixelsPerDp = 3.0)

    private companion object {
        const val STREET = 16.0
    }
}
