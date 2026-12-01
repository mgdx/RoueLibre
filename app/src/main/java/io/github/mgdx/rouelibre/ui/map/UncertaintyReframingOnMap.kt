package io.github.mgdx.rouelibre.ui.map

import android.os.SystemClock
import android.view.View
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Backs a map off when the followed fix's uncertainty circle grows past the
 * screen — the decision is [zoomReframing]'s, this reads the map for it and
 * carries it out (SPEC §7.1).
 *
 * Lives as long as the fragment; [watch] is called again on every map the view
 * is rebuilt with.
 *
 * @param map the map, once it is ready and until its view is destroyed.
 * @param mapView the view the map is drawn in.
 * @param frame brings the map onto a point at a zoom, as "locate me" does on
 *   this screen.
 */
internal class UncertaintyReframingOnMap(
    private val map: () -> MapLibreMap?,
    private val mapView: () -> View?,
    private val frame: (LatLng, Double) -> Unit,
) {

    /**
     * Whether the camera is moving, from the start of a move — a gesture, a
     * fling, an animation — to the moment the map comes to rest.
     */
    private var cameraMoving = false

    /** Starts telling the camera's moves on [map], a map the view was just given. */
    fun watch(map: MapLibreMap) {
        cameraMoving = false
        map.addOnCameraMoveStartedListener { cameraMoving = true }
        map.addOnCameraIdleListener { cameraMoving = false }
    }

    /** Weighs the fix the following has just put on the map in place of [previous]. */
    fun onFollowed(previous: PositionFix?, shown: PositionFix) {
        val map = map() ?: return
        val view = mapView() ?: return
        if (view.width <= 0 || view.height <= 0) return
        val camera = CameraAtFix(
            zoom = map.cameraPosition.zoom,
            shortSidePixels = view.shortSidePixels().toDouble(),
            pixelsPerDp = view.pixelsPerDp(),
            userInView = listOfNotNull(previous, shown).any { map.shows(it.coordinates, view) },
            moving = cameraMoving,
        )
        val zoom = zoomReframing(shown, previous, camera, SystemClock.elapsedRealtime()) ?: return
        frame(LatLng(shown.coordinates.latitude, shown.coordinates.longitude), zoom)
    }

    /** Whether [point] falls inside [view], the map turned or tilted as it may be. */
    private fun MapLibreMap.shows(point: Coordinates, view: View): Boolean {
        val onScreen = projection.toScreenLocation(LatLng(point.latitude, point.longitude))
        return onScreen.x in 0f..view.width.toFloat() && onScreen.y in 0f..view.height.toFloat()
    }
}
