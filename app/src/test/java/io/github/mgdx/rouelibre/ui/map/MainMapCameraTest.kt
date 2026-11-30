package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Test
import org.maplibre.android.geometry.LatLng

/**
 * A move ordered before the map is ready waits for it (SPEC §7.1).
 *
 * The anomaly held shut: the wait kept the point and lost the zoom, so a
 * coarse fix "locate me" had framed wide came back at the street's zoom.
 */
class MainMapCameraTest {

    private fun cameraWithoutMap() = MainMapCamera(
        map = { null },
        isReady = { false },
        context = { error("no context is needed to wait") },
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

    private companion object {
        val LILLE = Coordinates(50.6371, 3.0630)
        const val WIDE = 12.39
    }
}
