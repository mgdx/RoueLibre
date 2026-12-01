package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.isStaleAt
import io.github.mgdx.rouelibre.core.geo.uncertaintyOverflows
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty

/**
 * What the camera is doing as a followed fix arrives: everything the decision
 * of [zoomReframing] reads off the map.
 *
 * @property zoom the camera's zoom.
 * @property shortSidePixels the smaller of the map view's two dimensions, in
 *   physical pixels.
 * @property pixelsPerDp the screen density.
 * @property userInView whether the user's point — where it stood before this
 *   fix, or where this fix lands — lies inside the view.
 * @property moving whether the camera is moving: a finger on the map, a fling
 *   running on after it, or an animation of ours.
 */
internal data class CameraAtFix(
    val zoom: Double,
    val shortSidePixels: Double,
    val pixelsPerDp: Double,
    val userInView: Boolean,
    val moving: Boolean,
)

/**
 * The zoom to frame the map at, centred on [shown], when the following has
 * just let its uncertainty circle grow past the screen — `null` to leave the
 * framing alone (SPEC §7.1, since 1 December 2026).
 *
 * The point follows the device and the framing does not, as a rule: "locate
 * me" is what brings the map back. The exception is a circle grown wider than
 * the view — a precise fix giving way, half a minute on, to a wifi fix eight
 * hundred metres wide — which veils the map from edge to edge with nothing to
 * say what the veil is. The map then backs off as "locate me" would on a
 * circle that size, the circle spanning three fifths of the shorter side.
 *
 * Each condition below keeps that exception from taking the map from under the
 * user:
 * - **Only while the camera is still.** A move in flight is a finger on the
 *   map, its fling, or a framing the screen was asked for; a reframe laid on
 *   top would cancel it and snatch the map away mid-gesture.
 * - **Only while the user's point is in view.** A map panned off to another
 *   neighbourhood is being read there, and recentring on the user is exactly
 *   the move the rule refuses. The point before this fix counts as well as the
 *   one after it: a wide fix lands somewhere else, often off the screen the
 *   precise point was framed on.
 * - **Only a circle drawn, and growing past the screen.** A fix drawing no
 *   circle — precise, announcing no accuracy, or already grey on arrival —
 *   has nothing to fit. And the circle shown before must still have fitted at
 *   this zoom: one that overflowed already was left so by the user, zooming in
 *   on purpose, and pulling the map back at every fix would fight that hand
 *   every two seconds.
 * - **Never closer.** A shrinking circle brings nothing: only overflowing was
 *   asked for, and zooming in at every sharper fix would make the map breathe
 *   with the satellites.
 *
 * There is no to-and-fro: the reframe leaves the circle at three fifths of the
 * view, and only a circle grown past the whole view sets off another, so the
 * accuracy has to swing by more than half again before the map moves twice —
 * and it only ever moves outwards.
 *
 * @param previous the fix shown before [shown], `null` when there was none.
 * @param nowMillis the present instant, on the fixes' forward-only clock.
 */
internal fun zoomReframing(
    shown: PositionFix,
    previous: PositionFix?,
    camera: CameraAtFix,
    nowMillis: Long,
): Double? {
    if (camera.moving || !camera.userInView) return null
    if (!shown.overflowsIn(camera, nowMillis)) return null
    if (previous != null && previous.overflowsIn(camera, nowMillis)) return null
    return shown.zoomShowingUncertainty(camera.zoom, camera.shortSidePixels, camera.pixelsPerDp)
}

/** Whether this fix draws a circle, and the circle overflows the view at its zoom. */
private fun PositionFix.overflowsIn(camera: CameraAtFix, nowMillis: Long): Boolean =
    !isStaleAt(nowMillis) &&
        uncertaintyOverflows(camera.zoom, camera.shortSidePixels, camera.pixelsPerDp)
