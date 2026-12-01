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
    fun `a move waiting for the map is dropped once its point turns out to lie outside`() {
        var servedArea: BoundingBox? = null
        val camera = cameraWithoutMap { servedArea }
        camera.moveTo(LatLng(PARIS.latitude, PARIS.longitude))
        servedArea = LILLE_AREA
        camera.reachPendingTarget()
        assertNull(camera.pendingFraming)
    }

    @Test
    fun `a move outside a known city is not even kept waiting`() {
        val camera = cameraWithoutMap { LILLE_AREA }
        camera.moveTo(LatLng(PARIS.latitude, PARIS.longitude))
        assertNull(camera.pendingFraming)
    }

    @Test
    fun `a move inside a known city still waits for the map`() {
        val camera = cameraWithoutMap { LILLE_AREA }
        camera.moveTo(LatLng(LILLE.latitude, LILLE.longitude))
        assertEquals(Framing(LILLE, PICKED_PLACE_ZOOM), camera.pendingFraming)
    }

    private companion object {
        val LILLE = Coordinates(50.6371, 3.0630)
        val LILLE_AREA = BoundingBox(south = 50.5, west = 2.9, north = 50.8, east = 3.3)
        val PARIS = Coordinates(48.8566, 2.3522)
        const val WIDE = 12.39
    }
}
