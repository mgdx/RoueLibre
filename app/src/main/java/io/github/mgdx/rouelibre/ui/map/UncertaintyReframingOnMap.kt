package io.github.mgdx.rouelibre.ui.map

import android.os.SystemClock
import android.view.View
import androidx.lifecycle.ViewModel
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
 * @param kept the reframing to carry what is owed in across a turn of the
 *   phone, which rebuilds the activity (SPEC §7.1, since 4 December 2026) —
 *   and across that alone: [onViewDestroyed] drops it on any other end of the
 *   view. `null` for one that lives and dies with each map, every rebuild
 *   dropping what it owed.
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
    private val kept: (() -> UncertaintyReframing)? = null,
) {

    // Lazy: the carrier is a view model, which the fragment holding this
    // cannot reach before it is attached.
    private val reframing by lazy { kept?.invoke() ?: UncertaintyReframing() }

    /**
     * Whether the camera is moving, from the start of a move — a gesture, a
     * fling, an animation — to the moment the map comes to rest.
     */
    private var cameraMoving = false

    /**
     * Starts telling the camera's moves on [map], a map the view was just given.
     *
     * A reframing [kept] across a turn of the phone keeps what it owes: the
     * camera comes back where it was, on the framing the circle was seen to
     * grow over, and what is owed is weighed against the rebuilt map — its new
     * size included — under the same rules as before the turn.
     */
    fun watch(map: MapLibreMap) {
        cameraMoving = false
        if (kept == null) reframing.drop()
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

    /**
     * Tells of the view going, the map with it — see [dropsOwedOnViewDestroyed].
     *
     * @param changingConfigurations whether the activity is being rebuilt for
     *   a configuration change, a turn of the phone.
     */
    fun onViewDestroyed(changingConfigurations: Boolean) {
        if (dropsOwedOnViewDestroyed(kept != null, changingConfigurations)) {
            reframing.drop()
        } else {
            // Read before the map goes: the rebuilt view crops the framing
            // to another shape.
            reframing.onTurning(camera())
        }
        cameraMoving = false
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

/**
 * Carries a main map's [UncertaintyReframing] across a configuration change,
 * so that a growth owed under a marker's sheet is still framed when the sheet,
 * which survives the turn, closes (SPEC §7.1, since 4 December 2026).
 *
 * Only what is owed travels — the fixes it is weighed with — never a zoom: the
 * zoom needed depends on the screen's size, which the turn changes. The death
 * of the process takes it away, and the first fix after the screen is rebuilt
 * then finds a framing nobody saw a circle grow over, and leaves it.
 */
internal class UncertaintyReframingViewModel : ViewModel() {

    /** The reframing, and what it owes, for as long as the screen lasts. */
    val reframing = UncertaintyReframing()
}
