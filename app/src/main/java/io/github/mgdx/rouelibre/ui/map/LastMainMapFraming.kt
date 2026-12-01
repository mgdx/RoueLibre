package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.BoundingBox

/**
 * Where the main map was last looking, for the map that picks a point to
 * open on (SPEC §7.3), and for a main map built again or coming back (§7.8).
 *
 * The picking map is a screen of its own, built from nothing: left to
 * itself it opened on the user's position or the whole city, and somebody who
 * had just zoomed onto a street on the main map had to find it all over again
 * (issue #14). The main map's own memory cannot hand it over — it lives in
 * that fragment, which may be sitting in the back stack, or may have been
 * replaced outright, or may never have been shown at all when the list is
 * the opening screen.
 *
 * **Every framing left is numbered**, so that a main map coming back can tell
 * whether another one has been looked through since it left: the map showing
 * a received place is a main map too, and the one under it, uncovered by the
 * next link, came back on its own older framing — see [ownFramingIsStale].
 *
 * Held in memory and nowhere else, so it goes with the process: a framing
 * says where somebody was looking, which is close enough to where they are
 * going that SPEC §8 wants it written nowhere.
 */
internal object LastMainMapFraming {

    /** The framing the main map left, `null` while it has never been shown. */
    @Volatile
    var framing: Framing? = null
        private set

    /** How many framings have been left, the number of the last one. */
    @Volatile
    var generation: Long = 0L
        private set

    /**
     * Records the framing a main map leaves.
     *
     * @return its number, which that map keeps to know, on coming back,
     *   whether it is still the last one.
     */
    @Synchronized
    fun leave(left: Framing): Long {
        framing = left
        generation += 1
        return generation
    }
}

/**
 * Whether a main map coming back must give up its own framing for the one the
 * main map was last left on (SPEC §7.8).
 *
 * It must when another main map has left a framing since it left its own: the
 * user was looking through that one last. Lille's map moved to a second street
 * on the map showing a received place, a second link then uncovered the map
 * underneath, which came back on the first street — and every rebuilt map was
 * handed that first street from then on.
 *
 * @param ownLeftAt the number of the framing this map left, `null` while it
 *   has left none: a map shown for the first time has nothing of its own.
 * @param lastLeftAt the number of the last framing left, by any main map.
 */
internal fun ownFramingIsStale(ownLeftAt: Long?, lastLeftAt: Long): Boolean =
    ownLeftAt != null && ownLeftAt != lastLeftAt

/**
 * Whether a main map coming back opens on the framing the main map was last
 * left on rather than on its own (SPEC §7.8).
 *
 * Only when its own is outdated — see [ownFramingIsStale] — **and the last one
 * suits the city it opens for**: a last framing of another city would be
 * turned down when the map opens, and its own, forgotten for it, would leave
 * the map on the user's position instead of where it was.
 *
 * @param last the framing the main map was last left on, `null` when none.
 * @param servedArea the box of the city the map opens for.
 */
internal fun takesUpTheLastFraming(
    ownLeftAt: Long?,
    lastLeftAt: Long,
    last: Framing?,
    servedArea: BoundingBox?,
): Boolean = ownFramingIsStale(ownLeftAt, lastLeftAt) &&
    last != null &&
    rememberedFramingSuits(last.target, servedArea)
