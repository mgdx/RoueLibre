package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.isStaleAt
import io.github.mgdx.rouelibre.core.geo.uncertaintyOverflows
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty
import io.github.mgdx.rouelibre.ui.stations.StationDetailSheet
import io.github.mgdx.rouelibre.ui.stations.StreetBikeSheet

/**
 * What the camera is doing as the decision of [zoomReframing] is taken:
 * everything it reads off the map.
 *
 * @property zoom the camera's zoom.
 * @property shortSidePixels the smaller of the map view's two dimensions, in
 *   physical pixels.
 * @property pixelsPerDp the screen density.
 * @property moving whether the camera is moving: a gesture once it has moved
 *   the map, a fling running on after it, or an animation of ours.
 * @property held whether the screen holds its framing for a reason of its own:
 *   a point being picked, whose target is the middle of the map, or the sheet
 *   of a station or of a bike out of station open, its marker aimed at above
 *   the sheet — see [mainMapHoldsFraming].
 * @property inView whether a point lies inside the view.
 */
internal data class CameraAtFix(
    val zoom: Double,
    val shortSidePixels: Double,
    val pixelsPerDp: Double,
    val moving: Boolean,
    val held: Boolean,
    val inView: (Coordinates) -> Boolean,
)

/**
 * Whether the main map holds its framing against a reframe — see
 * [CameraAtFix.held].
 *
 * A point being picked is the middle of the map. A station's sheet, and a
 * bike's out of station, each aim at their marker from above the sheet: a
 * reframe would move what the user is looking at out from under them.
 *
 * @param picking whether the map is picking a point (SPEC §7.3).
 * @param isOpen whether the sheet of this tag is open on the screen.
 */
internal fun mainMapHoldsFraming(picking: Boolean, isOpen: (tag: String) -> Boolean): Boolean =
    picking || MARKER_SHEET_TAGS.any(isOpen)

/**
 * Whether [tag] names a sheet that aims the map at its marker, one whose
 * closing releases the hold of [mainMapHoldsFraming].
 */
internal fun isMarkerSheet(tag: String?): Boolean = tag in MARKER_SHEET_TAGS

/** The sheets that aim the map at their marker. */
private val MARKER_SHEET_TAGS = listOf(StationDetailSheet.TAG, StreetBikeSheet.TAG)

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
 * - **Only while the camera is still and the screen does not hold it.** A move
 *   in flight is a hand on the map, its fling, or a framing the screen was
 *   asked for, and a reframe laid on top would cancel it. A point being picked
 *   is the middle of the map, and a marker's sheet aims at its marker: moving
 *   either would change what the user is looking at.
 * - **Only while the user's point is in view.** A map panned off to another
 *   neighbourhood is being read there, and recentring on the user is exactly
 *   the move the rule refuses. The point before this fix counts as well as the
 *   one after it: a wide fix lands somewhere else, often off the screen the
 *   precise point was framed on.
 * - **Only a circle seen to fit, and growing past the screen.** The circle
 *   shown before must have been there, and still fit at this zoom. A first fix
 *   has nothing before it — the screen just rebuilt, or the journey result just
 *   framed on its track — and the framing it finds is one the user chose, or
 *   the journey: neither is taken back for a circle nobody saw grow. A circle
 *   that overflowed already was left so by the user, zooming in on purpose,
 *   and pulling the map back at every fix would fight that hand every two
 *   seconds. A fix drawing no circle — precise, announcing no accuracy, or
 *   already grey on arrival — has nothing to fit.
 * - **Never closer.** A shrinking circle brings nothing: only overflowing was
 *   asked for, and zooming in at every sharper fix would make the map breathe
 *   with the satellites.
 *
 * There is no to-and-fro: the reframe leaves the circle at three fifths of the
 * view, and only a circle grown past the whole view sets off another, so the
 * accuracy has to swing by more than half again before the map moves twice —
 * and it only ever moves outwards. A reframe the map's own floor cuts short
 * leaves the circle overflowing, and the next fix, finding it so, leaves it.
 *
 * @param shown the fix now on the map, whose circle is weighed.
 * @param previous the fix shown before [shown], `null` when there was none.
 * @param camera the camera as it stands.
 * @param nowMillis the present instant, on the fixes' forward-only clock.
 */
internal fun zoomReframing(
    shown: PositionFix,
    previous: PositionFix?,
    camera: CameraAtFix,
    nowMillis: Long,
): Double? {
    if (previous == null || camera.moving || camera.held) return null
    if (!camera.inView(previous.coordinates) && !camera.inView(shown.coordinates)) return null
    if (!shown.overflowsIn(camera, nowMillis)) return null
    if (previous.overflowsIn(camera, nowMillis)) return null
    return shown.zoomShowingUncertainty(camera.zoom, camera.shortSidePixels, camera.pixelsPerDp)
}

/**
 * [zoomReframing] over time: a circle that grows past the screen while the
 * camera cannot be moved, or while the screen holds its framing, is owed a
 * reframe, weighed again once it can be.
 *
 * Without it the growth was lost for good: a fix landing mid-gesture, before
 * the style is in place, or under a station's sheet, was turned down, and the
 * next one — finding a circle that already overflowed — read the veil as the
 * user's choice. A sheet closing left the map veiled from edge to edge, with
 * nothing to say why, until "locate me" was pressed (SPEC §7.1, since
 * 4 December 2026).
 *
 * A gesture starting drops what is owed before it: the hand on the map has
 * the last word over a growth it came after. A growth that lands while a
 * gesture is already under way is owed all the same, and framed once the map
 * comes to rest — the zoom the hand leaves then gives way to it.
 */
internal class UncertaintyReframing {

    /** The fix last seen fitting, and the latest one, while a reframe waits. */
    private var owed: Owed? = null

    /**
     * @property seenInView whether the user's point was in view on the framing
     *   the circle was seen to grow over, before a turn of the phone cropped
     *   that framing to a view of another shape.
     */
    private data class Owed(
        val previous: PositionFix?,
        val shown: PositionFix,
        val seenInView: Boolean = false,
    )

    /**
     * Weighs a fix the following has just put on the map.
     *
     * @param previous the fix shown before [shown], `null` when there was none;
     *   while a reframe is owed, the fix it was owed against is used instead.
     * @param shown the fix now on the map, whose circle is weighed.
     * @param camera the camera, `null` while the map or its style is not
     *   there to be measured or moved.
     * @param nowMillis the present instant, on the fixes' forward-only clock,
     *   for whether each fix is still fresh enough to draw its circle.
     * @return where to frame the map — on [shown] — or `null`.
     */
    fun onFollowed(
        previous: PositionFix?,
        shown: PositionFix,
        camera: CameraAtFix?,
        nowMillis: Long,
    ): Framing? {
        // While a reframe waits, the fix it was weighed against stays the one
        // to compare with: the fixes in between were never framed either.
        val waiting = owed
        val before = if (waiting != null) waiting.previous else previous
        owed = null
        // A held framing defers the reframe rather than refusing it: the
        // sheet aims at its marker for as long as it is open, and once it
        // closes the veil is as much in the way as it would have been.
        if (camera == null || camera.moving || camera.held) {
            owed = Owed(before, shown, waiting?.seenInView == true)
            return null
        }
        return framingOn(shown, before, camera.seeing(waiting), nowMillis)
    }

    /**
     * Weighs again what is owed, the camera having come to rest, the style
     * being in place, or the screen having released its framing.
     *
     * A camera still moving or still held keeps what is owed for later: a
     * station's sheet aiming at its marker ends in a camera at rest, the
     * sheet still open.
     *
     * @param camera the camera as it stands.
     * @param nowMillis the present instant, on the fixes' forward-only clock,
     *   for whether each fix is still fresh enough to draw its circle.
     * @return where to frame the map — on the owed fix — or `null`.
     */
    fun onSettled(camera: CameraAtFix, nowMillis: Long): Framing? {
        val pending = owed ?: return null
        if (camera.moving || camera.held) return null
        owed = null
        return framingOn(pending.shown, pending.previous, camera.seeing(pending), nowMillis)
    }

    /**
     * Tells that the map is about to be rebuilt by a turn of the phone, on
     * [camera] — the map as it stands before the turn, `null` when it cannot
     * be read.
     *
     * The turn keeps the camera's centre and zoom, and crops that framing to a
     * view of another shape: a point near the top of an upright screen falls
     * outside the same framing turned on its side, the circle still veiling
     * all of it. Whether the point was in view is therefore read here, on the
     * framing the circle was seen to grow over, and that answer holds on the
     * rebuilt map — no hand moved the map meanwhile, a gesture dropping what
     * is owed (SPEC §7.1, since 4 December 2026).
     */
    fun onTurning(camera: CameraAtFix?) {
        val waiting = owed ?: return
        if (camera == null || waiting.seenInView) return
        val inView = camera.inView(waiting.shown.coordinates) ||
            waiting.previous?.coordinates?.let(camera.inView) == true
        owed = waiting.copy(seenInView = inView)
    }

    /**
     * The camera, its point counted in view if it was before a turn — see
     * [onTurning].
     *
     * The bypass relies on the camera not moving between the turn and the
     * release other than by the rebuild itself: the marker sheets that hold
     * the framing are modal, so nothing else aims the map meanwhile, and a
     * gesture drops what is owed, the answer with it.
     */
    private fun CameraAtFix.seeing(owed: Owed?): CameraAtFix =
        if (owed?.seenInView == true) copy(inView = { true }) else this

    private fun framingOn(
        shown: PositionFix,
        previous: PositionFix?,
        camera: CameraAtFix,
        nowMillis: Long,
    ): Framing? = zoomReframing(shown, previous, camera, nowMillis)
        ?.let { Framing(shown.coordinates, it) }

    /**
     * Drops what is owed: a hand has taken the map, a map that does not carry
     * what it owes across a rebuild was rebuilt — and the framing it comes
     * back on is one nobody saw the circle grow over — or the point left the
     * map, leaving nothing to frame on.
     */
    fun drop() {
        owed = null
    }
}

/**
 * Whether a map's view going drops the reframe it owes (SPEC §7.1, since
 * 4 December 2026).
 *
 * Only a turn of the phone carries it, and only on a map whose reframing
 * outlives its view: the sheet survives the turn, the camera comes back where
 * it was, and the circle was seen to grow over that very framing. A view
 * leaving for another screen — "from here" on a station's sheet opening the
 * journey search — comes back minutes later on fixes nobody saw, and the first
 * fix after it must leave the framing as any first fix does.
 *
 * @param carried whether the map's reframing outlives its view.
 * @param changingConfigurations whether the activity is being rebuilt for a
 *   configuration change.
 */
internal fun dropsOwedOnViewDestroyed(carried: Boolean, changingConfigurations: Boolean): Boolean =
    !(carried && changingConfigurations)

/** Whether this fix draws a circle, and the circle overflows the view at its zoom. */
private fun PositionFix.overflowsIn(camera: CameraAtFix, nowMillis: Long): Boolean =
    !isStaleAt(nowMillis) &&
        uncertaintyOverflows(camera.zoom, camera.shortSidePixels, camera.pixelsPerDp)
