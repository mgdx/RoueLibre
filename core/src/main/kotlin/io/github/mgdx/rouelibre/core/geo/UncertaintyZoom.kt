package io.github.mgdx.rouelibre.core.geo

import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.min

/**
 * The closest zoom at which the camera may settle on this fix, its whole
 * uncertainty circle on the screen (SPEC §7.1).
 *
 * A coarse fix framed at the street's zoom shows no circle at all: a ring a
 * kilometre wide is larger than the screen, so all that is left of it is a
 * map faintly darkened from edge to edge, and the point at its middle reads as
 * a position known to the metre. Backing off until the ring fits says how
 * little is known in the one way the eye takes in at once.
 *
 * A fix at or under [isPreciseEnough]'s threshold keeps [usualZoom]: no ring
 * is drawn for it ([uncertaintyCircle]), so there is nothing to fit. Nor does
 * a fix announcing no accuracy — an uncertainty nobody measured is not one to
 * frame either.
 *
 * There is no floor of our own. The map already refuses to zoom out past its
 * configured minimum and past the served area covering the screen (§7.1), and
 * a floor set any closer would bring back the very circle wider than the
 * screen this exists to avoid.
 *
 * A view not yet measured, or a density that is no density, also keeps
 * [usualZoom]: with no room to fit the circle in there is no zoom to work out,
 * and the logarithm of nothing would hand the camera an infinity. The caller
 * is the one to measure the screen instead when it can.
 *
 * @param usualZoom the zoom the caller would settle at on a precise fix.
 * @param viewportShortSidePixels the smaller of the map view's two dimensions,
 *   in physical pixels: the circle has to fit across both.
 * @param pixelsPerDp the screen density. MapLibre measures its zoom in
 *   density-independent pixels, so a dense screen shows no more ground at a
 *   given zoom than a coarse one.
 * @return [usualZoom], or a wider zoom when the circle would not fit at it.
 */
public fun PositionFix.zoomShowingUncertainty(
    usualZoom: Double,
    viewportShortSidePixels: Double,
    pixelsPerDp: Double,
): Double {
    val fittingZoom = zoomFitting(CIRCLE_SHARE_OF_SHORT_SIDE, viewportShortSidePixels, pixelsPerDp)
        ?: return usualZoom
    return min(usualZoom, fittingZoom)
}

/**
 * True when this fix's uncertainty circle, at [zoom], is wider than the map
 * view's shorter side: it no longer fits on the screen, and past that it veils
 * the map from edge to edge (SPEC §7.1).
 *
 * The shorter side rather than the diagonal: a circle wider than it already
 * runs off two opposite edges, so its rim — the one part of it that says how
 * wide the doubt is — is no longer seen whole.
 *
 * False for a fix that draws no circle — at or under [isPreciseEnough]'s
 * threshold, or announcing no accuracy — and for a view not yet measured,
 * there being no circle, or no screen, to overflow.
 *
 * @param zoom the camera's zoom.
 * @param viewportShortSidePixels the smaller of the map view's two dimensions,
 *   in physical pixels.
 * @param pixelsPerDp the screen density.
 */
public fun PositionFix.uncertaintyOverflows(
    zoom: Double,
    viewportShortSidePixels: Double,
    pixelsPerDp: Double,
): Boolean {
    val overflowingPast = zoomFitting(WHOLE_SHORT_SIDE, viewportShortSidePixels, pixelsPerDp)
        ?: return false
    return zoom > overflowingPast
}

/**
 * The zoom at which this fix's uncertainty circle spans [share] of the view's
 * shorter side, `null` when there is no circle, or no view, to measure.
 */
private fun PositionFix.zoomFitting(
    share: Double,
    viewportShortSidePixels: Double,
    pixelsPerDp: Double,
): Double? {
    val radiusMetres = accuracyMetres ?: return null
    if (isPreciseEnough || viewportShortSidePixels <= 0.0 || pixelsPerDp <= 0.0) return null
    val availableDp = viewportShortSidePixels / pixelsPerDp * share
    // Web Mercator: at zoom z a dp spans the equator's length divided by the
    // world's width in dp, 512 · 2^z, shrunk by the cosine of the latitude.
    // Solving "diameter in dp ≤ room" for z gives the logarithm below.
    val metresPerDpAtZoomZero =
        EQUATOR_LENGTH_METRES / TILE_SIZE_DP * cos(Math.toRadians(coordinates.latitude))
    return log2(availableDp * metresPerDpAtZoomZero / (2 * radiusMetres))
}

/**
 * How much of the view's shorter side the circle may span: three fifths.
 *
 * That leaves a fifth of the side on either hand, the width a floating button
 * takes with its margins on a phone — 56 dp plus 16 dp on a screen 360 dp
 * across. The ring's edge then stays clear of the controls laid over the map
 * and of the screen's own edge, where a ring touching it would read as one
 * running past it.
 */
private const val CIRCLE_SHARE_OF_SHORT_SIDE = 0.6

/** The whole of the view's shorter side: past it, the circle overflows. */
private const val WHOLE_SHORT_SIDE = 1.0

/**
 * The length of the equator on the Web Mercator sphere, whose radius is the
 * WGS 84 semi-major axis, 6 378 137 m — the projection's, not the mean radius
 * the distances are measured with.
 */
private const val EQUATOR_LENGTH_METRES = 2 * Math.PI * 6_378_137.0

/** The width of a MapLibre tile, in dp: the world at zoom zero. */
private const val TILE_SIZE_DP = 512.0
