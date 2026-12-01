package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.config.MapDefaults
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty

/**
 * The choices the main map makes about where it looks, apart from the camera
 * that carries them out (SPEC §7.1).
 *
 * Pure Kotlin, so that each can be read and tested without an Android runtime
 * (SPEC §14): which framing a map opens on, whether a remembered one still
 * holds, and how much of the map a city reaching the screen rebuilds.
 */

/**
 * The zoom the map settles at on the user's position, when the fix is precise:
 * a coarser one is framed wider, so that its uncertainty circle shows whole
 * (see `zoomShowingUncertainty`).
 */
internal const val USER_POSITION_ZOOM = 16.0

/** The zoom the map settles at on a found address: the street. */
internal const val PICKED_PLACE_ZOOM = 16.0

/** Where the camera looks, and from how close. */
internal data class Framing(val target: Coordinates, val zoom: Double)

/**
 * Says whether a remembered framing still holds for this city.
 *
 * The camera survives the destruction of the view, so a trip to another
 * screen does not lose everything. But it also survives a change of city:
 * taken as is, it would reopen the map of Paris over Lille, outside the
 * tiles, on a grey screen that nothing explains.
 *
 * @param target where the remembered framing looks, `null` when it names no
 *   point — and a framing of nowhere holds for no box.
 * @param servedArea the city's box, `null` when it declares none: nothing is
 *   then outside anything.
 */
internal fun rememberedFramingSuits(target: Coordinates?, servedArea: BoundingBox?): Boolean {
    val box = servedArea ?: return true
    val centre = target ?: return false
    return centre in box
}

/**
 * Whether the map may open on a position the system already holds.
 *
 * Only inside the served city: a position outside it would be framed at the
 * nearest edge the camera may reach, and passed off as where the user is. A
 * city declaring no box is no exception here — not knowing where the city
 * stops is no ground for opening on a position that may be anywhere.
 */
internal fun opensOnThePosition(position: Coordinates, servedArea: BoundingBox?): Boolean =
    servedArea?.let { position in it } == true

/**
 * The framing on a fix the map may open on, or `null` when it may not.
 *
 * Only a fix inside the served city, for the reason [opensOnThePosition]
 * gives. Its zoom is the street's for a precise fix and wider for a coarse
 * one, so that the uncertainty circle shows whole: a fix a kilometre off
 * framed street by street leaves nothing of its circle on the screen but a
 * darkened map, and reads as a position known to the metre.
 *
 * @param held the fix the point is drawn on — the better one already held, if
 *   any, rather than the one the system has just handed over.
 * @param viewportShortSidePixels the smaller of the map view's dimensions.
 * @param pixelsPerDp the screen density.
 */
internal fun framingOnFix(
    held: PositionFix,
    servedArea: BoundingBox?,
    viewportShortSidePixels: Double,
    pixelsPerDp: Double,
): Framing? {
    if (!opensOnThePosition(held.coordinates, servedArea)) return null
    val zoom = held.zoomShowingUncertainty(USER_POSITION_ZOOM, viewportShortSidePixels, pixelsPerDp)
    return Framing(held.coordinates, zoom)
}

/**
 * Whether the camera may be sent to [target] at all.
 *
 * Not outside the served area. The camera is penned inside the city's box, so
 * sent beyond it, it stops at the edge nearest the point and frames that as
 * the point: a place another application sent from Paris to a map of Lille
 * was framed as fields at Wavrin, at the zoom of an address (SPEC §7.8). It is
 * the reading "locate me" already refuses (SPEC §7.1), and the answer is the
 * same: the map stays where it is, and the sentence saying the place lies
 * outside carries the news on its own. Framing the whole area instead would
 * still show everything but the place, and read as "it is somewhere in here".
 *
 * @param servedArea the city's box, `null` when it declares none or none is
 *   known yet: nothing then pens the camera, and nothing is passed off.
 */
internal fun cameraGoesTo(target: Coordinates, servedArea: BoundingBox?): Boolean =
    !liesOutside(target, servedArea)

/**
 * How the map is framed when nothing is remembered.
 *
 * On the user's position when it is already known, since that is what they
 * came to see: the stations around them, not the middle of the conurbation.
 * Without one, the configured centring stands — never a position obtained
 * without the user's knowledge (SPEC §10).
 *
 * @param onPosition the framing on the position to open on, already found to
 *   be inside the city, its zoom already backed off for a coarse fix — see
 *   [framingOnFix] — or `null`.
 */
internal fun openingFraming(onPosition: Framing?, defaults: MapDefaults): Framing =
    onPosition ?: Framing(defaults.centre, defaults.defaultZoom)

/**
 * The framing a map opens on when it remembers nothing of its own.
 *
 * The map that picks a point is handed the main map's last framing (issue
 * #14): one zooms onto a street, goes to name an end of a journey, and the
 * street is there. A framing handed over is held to the same rule as one
 * remembered, since it may be of a city given up since; failing it, the
 * opening framing stands, as it does for a main map seen for the first time.
 *
 * @param handedOver the framing passed by whoever opened the map, `null`
 *   when there is none.
 * @param onPosition the framing on the position to open on, asked for only
 *   when the handed framing does not hold — that is the only case it is used
 *   in.
 */
internal fun framingToOpenOn(
    handedOver: Framing?,
    servedArea: BoundingBox?,
    defaults: MapDefaults,
    onPosition: () -> Framing?,
): Framing = handedOver?.takeIf { rememberedFramingSuits(it.target, servedArea) }
    ?: openingFraming(onPosition(), defaults)

/** How much of the main map a city reaching the screen rebuilds. */
internal enum class MapRebuild {
    /** The style in place was built over this very file: nothing to do. */
    Nothing,

    /**
     * The same city, whose data has been replaced underneath: the style alone
     * is built again, over the new file. The framing, the zoom limits and the
     * served area are the ones already in force, and the reader is looking at
     * them.
     */
    StyleOnly,

    /** Everything: a first display, another city, or no base map at all. */
    Everything,
}

/**
 * Says how much of the map is to be rebuilt for a city reaching the screen.
 *
 * A style already built over this very file has nothing to do, and this is
 * the common case, every return to the screen going through here. A style
 * built over ANOTHER file is a city whose data has been updated since, and it
 * has to be built again — MapLibre holds the MBTiles it opened for as long as
 * the process lives, so a map left pointing at the old one goes on drawing it.
 *
 * Doing everything a second time would register a second click listener and
 * move the camera out from under the user, so only the style is built again.
 * The same city, though: the path alone cannot say which case it is, a path
 * carrying the city identifier and differing in both, and another city brings
 * its own framing, its own zoom limits and its own served area.
 *
 * @param styleLoaded whether a style is in place on this view's map.
 * @param loadedTilesPath the base map that style was built from.
 * @param tilesPath the base map now installed for the city, `null` when there
 *   is none or no city is chosen.
 * @param previousCityId the network identifier of the city served until now.
 * @param cityId the network identifier of the city reaching the screen.
 */
internal fun mapRebuildFor(
    styleLoaded: Boolean,
    loadedTilesPath: String?,
    tilesPath: String?,
    previousCityId: String?,
    cityId: String?,
): MapRebuild = when {
    styleLoaded && tilesPath == loadedTilesPath -> MapRebuild.Nothing
    styleLoaded && tilesPath != null && cityId == previousCityId -> MapRebuild.StyleOnly
    else -> MapRebuild.Everything
}
