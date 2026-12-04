package io.github.mgdx.rouelibre.ui.map

import android.os.SystemClock
import android.view.View
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

/**
 * Backs a map off when the followed fix's uncertainty circle grows past the
 * screen — the decisions are [UncertaintyReframing]'s, this reads the map for
 * them and carries them out (SPEC §7.1).
 *
 * Lives as long as the fragment; [watch] is called again on every map the view
 * is rebuilt with.
 *
 * @param map the map, once its style is in place and until its view is
 *   destroyed.
 * @param mapView the view the map is drawn in.
 * @param held whether the screen holds its framing for a reason of its own —
 *   see [CameraAtFix.held].
 * @param frame brings the map onto a point at a zoom, as "locate me" does on
 *   this screen.
 */
internal class UncertaintyReframingOnMap(
    private val map: () -> MapLibreMap?,
    private val mapView: () -> View?,
    private val held: () -> Boolean,
    private val frame: (LatLng, Double) -> Unit,
) {

    private val reframing = UncertaintyReframing()

    /**
     * Whether the camera is moving, from the start of a move — a gesture, a
     * fling, an animation — to the moment the map comes to rest.
     */
    private var cameraMoving = false

    /** Starts telling the camera's moves on [map], a map the view was just given. */
    fun watch(map: MapLibreMap) {
        cameraMoving = false
        reframing.drop()
        map.addOnCameraMoveStartedListener { reason ->
            cameraMoving = true
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                reframing.drop()
            }
        }
        map.addOnCameraIdleListener {
            cameraMoving = false
            settle()
        }
    }

    /** Weighs again a reframe owed while the style was not in place. */
    fun onStyleLoaded() {
        settle()
    }

    /**
     * Weighs again a reframe owed while the screen held its framing, the hold
     * having just been let go — a marker's sheet closed.
     */
    fun onReleased() {
        settle()
    }

    /** Weighs the fix the following has just put on the map in place of [previous]. */
    fun onFollowed(previous: PositionFix?, shown: PositionFix) {
        val framing = reframing.onFollowed(
            previous,
            shown,
            camera(),
            SystemClock.elapsedRealtime(),
        )
        framing?.let(::carryOut)
    }

    /**
     * Drops a reframe still waiting: the point it would have centred on has
     * left the map, and framing where it was would frame a position the user
     * has just told the device to stop measuring.
     */
    fun onWithdrawn() {
        reframing.drop()
    }

    private fun settle() {
        val camera = camera() ?: return
        reframing.onSettled(camera, SystemClock.elapsedRealtime())?.let(::carryOut)
    }

    private fun carryOut(framing: Framing) {
        frame(LatLng(framing.target.latitude, framing.target.longitude), framing.zoom)
    }

    /** The camera as it stands, `null` while there is no map, style or size to read. */
    private fun camera(): CameraAtFix? {
        val map = map() ?: return null
        val view = mapView() ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        return CameraAtFix(
            zoom = map.cameraPosition.zoom,
            shortSidePixels = view.shortSidePixels().toDouble(),
            pixelsPerDp = view.pixelsPerDp(),
            moving = cameraMoving,
            held = held(),
            inView = { map.shows(it, view) },
        )
    }

    /** Whether [point] falls inside [view], the map turned or tilted as it may be. */
    private fun MapLibreMap.shows(point: Coordinates, view: View): Boolean {
        val onScreen = projection.toScreenLocation(LatLng(point.latitude, point.longitude))
        return onScreen.x in 0f..view.width.toFloat() && onScreen.y in 0f..view.height.toFloat()
    }
}
