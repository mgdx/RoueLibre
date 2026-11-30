package io.github.mgdx.rouelibre.ui.map

import android.view.View
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty
import kotlin.math.min

/**
 * The zoom to settle at on this fix in [mapView]: [usualZoom], or wider when
 * the fix is coarse enough for its uncertainty circle not to fit (SPEC §7.1).
 */
internal fun PositionFix.zoomShowingUncertaintyIn(mapView: View, usualZoom: Double): Double =
    zoomShowingUncertainty(usualZoom, mapView.shortSidePixels().toDouble(), mapView.pixelsPerDp())

/**
 * The smaller of the map view's two dimensions, in pixels.
 *
 * A view not yet laid out is measured by the screen instead. The main map
 * fills it, and framing a coarse fix at the street's zoom for want of a size
 * is the very defect the measure is taken to avoid.
 */
internal fun View.shortSidePixels(): Int = if (width > 0 && height > 0) {
    min(width, height)
} else {
    resources.displayMetrics.let { min(it.widthPixels, it.heightPixels) }
}

/** The screen density the map view is drawn at: pixels per dp. */
internal fun View.pixelsPerDp(): Double = resources.displayMetrics.density.toDouble()
