package io.github.mgdx.rouelibre.ui.map

import android.view.View
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty
import kotlin.math.min

/**
 * The zoom to settle at on this fix in [mapView]: [usualZoom], or wider when
 * the fix is coarse enough for its uncertainty circle not to fit (SPEC §7.1).
 *
 * A view not yet laid out is measured by the screen instead. The main map
 * fills it, and framing a coarse fix at the street's zoom for want of a size
 * is the very defect this avoids.
 */
internal fun PositionFix.zoomShowingUncertaintyIn(mapView: View, usualZoom: Double): Double {
    val metrics = mapView.resources.displayMetrics
    val shortSide = if (mapView.width > 0 && mapView.height > 0) {
        min(mapView.width, mapView.height)
    } else {
        min(metrics.widthPixels, metrics.heightPixels)
    }
    return zoomShowingUncertainty(usualZoom, shortSide.toDouble(), metrics.density.toDouble())
}
