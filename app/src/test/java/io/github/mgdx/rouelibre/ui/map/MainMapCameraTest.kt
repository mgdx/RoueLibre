package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.maplibre.android.geometry.LatLng

/**
 * A move ordered before the map is ready waits for it (SPEC §7.1).
 *
 * The anomaly held shut: the wait kept the point and lost the zoom, so a
 * coarse fix "locate me" had framed wide came back at the street's zoom.
 */
class MainMapCameraTest {

    private fun cameraWithoutMap(servedArea: () -> BoundingBox? = { null }) = MainMapCamera(
        map = { null },
        isReady = { false },
        context = { error("no context is needed to wait") },
        servedArea = servedArea,
    )

    @Test
    fun `a move ordered before the map exists keeps its zoom`() {
        val camera = cameraWithoutMap()
        camera.moveTo(LatLng(LILLE.latitude, LILLE.longitude), WIDE)
        assertEquals(Framing(LILLE, WIDE), camera.pendingFraming)
    }

    @Test
    fun `reaching it while the map is still missing keeps it waiting, zoom and all`() {
        val camera = cameraWithoutMap()
        camera.moveTo(LatLng(LILLE.latitude, LILLE.longitude), WIDE)
        camera.reachPendingTarget()
        assertEquals(Framing(LILLE, WIDE), camera.pendingFraming)
    }

    /**
     * A6: a place received from Paris is laid down before the city is known,
     * waits for the map, and was then framed at the corner of Lille's box.
     */
    @Test
    fun `a place waiting for the map is dropped once it turns out to lie outside`() {
        var servedArea: BoundingBox? = null
        val camera = cameraWithoutMap { servedArea }
        camera.showPlace(PARIS.toLatLng())
        servedArea = LILLE_AREA
        camera.reachPendingTarget()
        assertNull(camera.pendingFraming)
    }

    @Test
    fun `a place outside a known city is not even kept waiting`() {
        val camera = cameraWithoutMap { LILLE_AREA }
        camera.showPlace(PARIS.toLatLng())
        assertNull(camera.pendingFraming)
    }

    @Test
    fun `a place inside a known city still waits for the map`() {
        val camera = cameraWithoutMap { LILLE_AREA }
        camera.showPlace(LILLE.toLatLng())
        assertEquals(Framing(LILLE, PICKED_PLACE_ZOOM), camera.pendingFraming)
    }

    /** A box that bounds nothing pens nothing: nothing is passed off. */
    @Test
    fun `an unusable box lets the place through`() {
        val camera = cameraWithoutMap { BoundingBox(50.6, 3.0, 50.6, 3.0) }
        camera.showPlace(PARIS.toLatLng())
        assertEquals(Framing(PARIS, PICKED_PLACE_ZOOM), camera.pendingFraming)
    }

    /**
     * A touched marker near the southern edge is aimed at from below, past the
     * box: the move is made, and the limits bring the camera back on arrival.
     */
    @Test
    fun `a raw move past the box is still made`() {
        val camera = cameraWithoutMap { LILLE_AREA }
        camera.moveTo(PARIS.toLatLng(), WIDE)
        assertEquals(Framing(PARIS, WIDE), camera.pendingFraming)
    }

    /**
     * The city changes while the move waits, and the place lies inside the new
     * box: the move is made — here, with no map yet, it waits again.
     */
    @Test
    fun `a waiting move inside the city that took over is made`() {
        var servedArea: BoundingBox? = LILLE_AREA
        val camera = cameraWithoutMap { servedArea }
        camera.moveTo(PARIS.toLatLng(), WIDE)
        servedArea = PARIS_AREA
        camera.reachPendingTarget()
        assertEquals(Framing(PARIS, WIDE), camera.pendingFraming)
    }

    private fun Coordinates.toLatLng() = LatLng(latitude, longitude)

    private companion object {
        val LILLE = Coordinates(50.6371, 3.0630)
        val LILLE_AREA = BoundingBox(south = 50.5, west = 2.9, north = 50.8, east = 3.3)
        val PARIS = Coordinates(48.8566, 2.3522)
        val PARIS_AREA = BoundingBox(south = 48.7, west = 2.2, north = 49.0, east = 2.5)
        const val WIDE = 12.39
    }
}
