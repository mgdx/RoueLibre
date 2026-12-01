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
): Framing = choiceToOpenOn(remembered = null, handedOver, servedArea, defaults, onPosition).framing

/**
 * The framing handed to a map opened by somebody else.
 *
 * The picking map is handed one explicitly (issue #14). The map showing a
 * place another application sent is not, and opened on the city's opening
 * framing: somebody who had moved the map and was then sent a place beyond the
 * city saw the map jump back to where it opens, when the place itself is
 * never framed (SPEC §7.8). That map therefore opens where the main map was
 * left — the framing [LastMainMapFraming] holds, read when the map is built
 * rather than when it is asked for, since the main map writes it as its view
 * goes, which is after the new map was created. A place inside the city is
 * framed over it afterwards, so it loses nothing by this.
 *
 * The same holds for a main map built again for a city come back, and for a
 * main map coming back whose own framing another one has outdated since —
 * see [ownFramingIsStale].
 *
 * @param asked the framing passed in the map's arguments, `null` when none was.
 * @param takesUpTheMainMap whether the map opens where the main map was left:
 *   a received place, a city come back, an own framing outdated.
 * @param mainMapLeft the framing the main map was last showing, `null` while
 *   it has shown none.
 */
internal fun framingHandedOver(
    asked: Framing?,
    takesUpTheMainMap: Boolean,
    mainMapLeft: Framing?,
): Framing? = asked ?: mainMapLeft.takeIf { takesUpTheMainMap }

/** Where the framing a map opens on comes from. */
internal enum class FramingSource {
    /** The map's own last framing, from before its view was rebuilt. */
    Remembered,

    /** The framing whoever opened the map passed to it. */
    HandedOver,

    /** The position the system already holds, inside the city. */
    Position,

    /** The city's configured centre and zoom. */
    Configured,
}

/** The framing a map opens on, and where it comes from. */
internal data class OpeningChoice(val framing: Framing, val source: FramingSource)

/**
 * Chooses the framing a map opens on, and says where it came from.
 *
 * The source matters past the choice: the configured centring alone is held
 * where it is by coming closer when the served area cannot hold it at its
 * zoom (SPEC §7.1), being chosen for the stations under it (SPEC §4). A fix
 * keeps the zoom that shows its uncertainty whole, and a framing remembered or
 * handed over was already held inside the area when it was left.
 *
 * @param remembered the map's own last framing, `null` when it has none; it
 *   holds on the same terms as one handed over — see [rememberedFramingSuits].
 * @param onPosition asked for only when neither framing holds.
 */
internal fun choiceToOpenOn(
    remembered: Framing?,
    handedOver: Framing?,
    servedArea: BoundingBox?,
    defaults: MapDefaults,
    onPosition: () -> Framing?,
): OpeningChoice {
    remembered?.takeIf { rememberedFramingSuits(it.target, servedArea) }
        ?.let { return OpeningChoice(it, FramingSource.Remembered) }
    handedOver?.takeIf { rememberedFramingSuits(it.target, servedArea) }
        ?.let { return OpeningChoice(it, FramingSource.HandedOver) }
    onPosition()?.let { return OpeningChoice(it, FramingSource.Position) }
    return OpeningChoice(openingFraming(onPosition = null, defaults), FramingSource.Configured)
}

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
