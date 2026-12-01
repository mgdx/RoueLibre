package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.config.MapDefaults
import io.github.mgdx.rouelibre.core.geo.BoundingBox
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the main map looks, decided apart from the camera (SPEC §7.1).
 *
 * The anomaly the framing rules hold shut: the camera outlives the view, and
 * once outlived a change of city too, reopening the map of Paris over Lille on
 * a grey screen nothing explained. The rebuild rule holds shut its companion
 * (fb3b6e16): a map rebuilt for another city that kept the old one's framing,
 * zoom limits and served area, because the tiles' path alone could not tell a
 * city updated from a city changed.
 */
class MainMapFramingTest {

    @Test
    fun `a framing remembered inside the city holds`() {
        assertTrue(rememberedFramingSuits(IN_LILLE, LILLE))
    }

    @Test
    fun `a framing remembered in another city does not`() {
        assertFalse(rememberedFramingSuits(IN_PARIS, LILLE))
    }

    @Test
    fun `a framing of nowhere holds for no box`() {
        assertFalse(rememberedFramingSuits(null, LILLE))
    }

    @Test
    fun `a city declaring no box keeps whatever was remembered`() {
        assertTrue(rememberedFramingSuits(IN_PARIS, null))
        assertTrue(rememberedFramingSuits(null, null))
    }

    @Test
    fun `the map opens on a position held inside the city`() {
        assertTrue(opensOnThePosition(IN_LILLE, LILLE))
        assertFalse(opensOnThePosition(IN_PARIS, LILLE))
    }

    /**
     * Unlike a remembered framing: not knowing where the city stops is no
     * ground for opening on a position that may be anywhere.
     */
    @Test
    fun `a city declaring no box opens on no position`() {
        assertFalse(opensOnThePosition(IN_LILLE, null))
    }

    @Test
    fun `a precise fix inside the city is framed at the street's zoom`() {
        assertEquals(
            Framing(IN_LILLE, USER_POSITION_ZOOM),
            framingOnFix(fix(6.0), LILLE, PHONE_SHORT_SIDE_PIXELS, PHONE_DENSITY),
        )
    }

    /**
     * The Fairphone 3 given "approximate" location "only this time": framed
     * street by street, its circle was wider than the screen. 360 dp across,
     * the circle in three fifths of it: log2(78 271.52 · cos 50.63° · 216 /
     * 2 000) = 12.39.
     */
    @Test
    fun `a fix a kilometre wide is framed wide enough for its circle`() {
        val framing = framingOnFix(fix(1_000.0), LILLE, PHONE_SHORT_SIDE_PIXELS, PHONE_DENSITY)
        assertEquals(IN_LILLE, framing?.target)
        assertEquals(12.39, framing!!.zoom, 0.01)
    }

    @Test
    fun `a fix outside the city is framed on nothing`() {
        val inParis = PositionFix(IN_PARIS, 6.0, 1_000L)
        assertNull(framingOnFix(inParis, LILLE, PHONE_SHORT_SIDE_PIXELS, PHONE_DENSITY))
        assertNull(framingOnFix(fix(6.0), null, PHONE_SHORT_SIDE_PIXELS, PHONE_DENSITY))
    }

    @Test
    fun `the opening framing is the one on the position, when there is one`() {
        assertEquals(
            Framing(IN_LILLE, USER_POSITION_ZOOM),
            openingFraming(Framing(IN_LILLE, USER_POSITION_ZOOM), DEFAULTS),
        )
    }

    @Test
    fun `without a position the configured centring stands`() {
        assertEquals(Framing(LILLE_CENTRE, 12.5), openingFraming(null, DEFAULTS))
    }

    /** Issue #14: the street zoomed on the main map is still there to pick from. */
    @Test
    fun `a framing handed over inside the city is opened on`() {
        val street = Framing(IN_LILLE, 17.5)
        assertEquals(
            street,
            framingToOpenOn(street, LILLE, DEFAULTS) {
                Framing(LILLE_CENTRE, USER_POSITION_ZOOM)
            },
        )
    }

    @Test
    fun `a framing handed over asks for no position`() {
        val street = Framing(IN_LILLE, 17.5)
        framingToOpenOn(street, LILLE, DEFAULTS) { error("the position was asked for") }
    }

    @Test
    fun `a framing handed over from another city gives way to the opening one`() {
        assertEquals(
            Framing(IN_LILLE, USER_POSITION_ZOOM),
            framingToOpenOn(Framing(IN_PARIS, 17.5), LILLE, DEFAULTS) {
                Framing(IN_LILLE, USER_POSITION_ZOOM)
            },
        )
        assertEquals(
            Framing(LILLE_CENTRE, 12.5),
            framingToOpenOn(Framing(IN_PARIS, 17.5), LILLE, DEFAULTS) { null },
        )
    }

    /**
     * Anomaly A1 of 1 December 2026: only the configured centring is brought
     * closer when the served area cannot hold it, so which source a framing
     * came from has to be said, not guessed from its value.
     */
    @Test
    fun `the configured centring is said to be one`() {
        val choice = choiceToOpenOn(null, null, LILLE, DEFAULTS) { null }

        assertEquals(OpeningChoice(Framing(LILLE_CENTRE, 12.5), FramingSource.Configured), choice)
    }

    @Test
    fun `a framing on the position is said to be one`() {
        val onPosition = Framing(IN_LILLE, USER_POSITION_ZOOM)
        val choice = choiceToOpenOn(null, null, LILLE, DEFAULTS) { onPosition }

        assertEquals(OpeningChoice(onPosition, FramingSource.Position), choice)
    }

    @Test
    fun `a framing handed over is said to be one, even on the configured centring`() {
        // The very value of the configured centring: the source, not the
        // value, is what tells the two apart.
        val handedOver = Framing(LILLE_CENTRE, 12.5)
        val choice =
            choiceToOpenOn(null, handedOver, LILLE, DEFAULTS) {
                error("the position was asked for")
            }

        assertEquals(OpeningChoice(handedOver, FramingSource.HandedOver), choice)
    }

    @Test
    fun `a framing remembered is said to be one, and outranks one handed over`() {
        val remembered = Framing(IN_LILLE, 17.5)
        val choice = choiceToOpenOn(remembered, Framing(LILLE_CENTRE, 12.5), LILLE, DEFAULTS) {
            error("the position was asked for")
        }

        assertEquals(OpeningChoice(remembered, FramingSource.Remembered), choice)
    }

    @Test
    fun `a framing remembered in another city gives way`() {
        val choice = choiceToOpenOn(Framing(IN_PARIS, 17.5), null, LILLE, DEFAULTS) { null }

        assertEquals(FramingSource.Configured, choice.source)
    }

    /** The list as the opening screen: the main map has never been shown. */
    @Test
    fun `nothing handed over opens on the opening framing`() {
        assertEquals(
            Framing(LILLE_CENTRE, 12.5),
            framingToOpenOn(null, LILLE, DEFAULTS) { null },
        )
    }

    /**
     * A place sent from Paris while the map of Lille had been moved onto a
     * street: the map showing it opened on Lille's opening framing, the place
     * itself being outside and never framed (SPEC §7.8).
     */
    @Test
    fun `a map showing a received place opens where the main map was left`() {
        val street = Framing(IN_LILLE, 17.5)
        val handedOver = framingHandedOver(
            asked = null,
            takesUpTheMainMap = true,
            mainMapLeft = street,
        )

        val choice = choiceToOpenOn(null, handedOver, LILLE, DEFAULTS) {
            Framing(LILLE_CENTRE, USER_POSITION_ZOOM)
        }

        assertEquals(OpeningChoice(street, FramingSource.HandedOver), choice)
    }

    /**
     * Lille's map moved onto a street, a link to Paris, "Install its data",
     * then Back: the map built again for Lille opened on the user's position
     * at the street's zoom, the map of Paris having come to the front in
     * between and left its own framing behind (SPEC §7.8). Built on the
     * framing the main map was left on, it opens there, zoom and all.
     */
    @Test
    fun `a main map built again for the city come back opens where it was left`() {
        val left = Framing(IN_LILLE, 14.25)
        val handedOver =
            framingHandedOver(asked = null, takesUpTheMainMap = true, mainMapLeft = left)

        val choice = choiceToOpenOn(null, handedOver, LILLE, DEFAULTS) {
            Framing(LILLE_CENTRE, USER_POSITION_ZOOM)
        }

        assertEquals(OpeningChoice(left, FramingSource.HandedOver), choice)
    }

    /**
     * The second install given up in a process (SPEC §7.8): the map moved to
     * a first street, a link, Back; then moved to a second street — on the
     * map showing the place, the one in front — a link, Back. The map under it,
     * uncovered by the second link, came back on the first street, left its
     * first street behind, and every map built after was handed it.
     */
    @Test
    fun `a main map uncovered after another was moved opens where that one was left`() {
        val firstStreet = Framing(IN_LILLE, 15.0)
        val secondStreet = Framing(LILLE_CENTRE, 17.0)
        // The map underneath goes as the map showing the place comes up.
        val underneathLeftAt = LastMainMapFraming.leave(firstStreet)
        // That map opens on the first street, is moved to the second, and the
        // next link drops it.
        LastMainMapFraming.leave(secondStreet)

        val stale = ownFramingIsStale(underneathLeftAt, LastMainMapFraming.generation)
        val choice = choiceToOpenOn(
            remembered = firstStreet.takeUnless { stale },
            handedOver = framingHandedOver(null, stale, LastMainMapFraming.framing),
            servedArea = LILLE,
            defaults = DEFAULTS,
        ) { error("the position was asked for") }

        assertEquals(secondStreet, choice.framing)
    }

    @Test
    fun `an outdated main map takes up the last framing inside its city`() {
        assertTrue(takesUpTheLastFraming(1L, 2L, Framing(IN_LILLE, 16.0), LILLE))
    }

    /**
     * The last framing is of another city: forgetting its own for it left
     * the map on the user's position, the last one being turned down at the
     * opening. It keeps its own.
     */
    @Test
    fun `an outdated main map keeps its own when the last framing is of another city`() {
        assertFalse(takesUpTheLastFraming(1L, 2L, Framing(IN_PARIS, 16.0), LILLE))
    }

    @Test
    fun `a main map that left the last framing takes nothing up`() {
        assertFalse(takesUpTheLastFraming(2L, 2L, Framing(IN_LILLE, 16.0), LILLE))
    }

    @Test
    fun `a main map takes nothing up when no framing was left`() {
        assertFalse(takesUpTheLastFraming(1L, 2L, null, LILLE))
    }

    @Test
    fun `a main map that left the last framing keeps its own`() {
        val leftAt = LastMainMapFraming.leave(Framing(IN_LILLE, 15.0))

        assertFalse(ownFramingIsStale(leftAt, LastMainMapFraming.generation))
    }

    @Test
    fun `a main map that has left nothing has nothing outdated`() {
        LastMainMapFraming.leave(Framing(IN_LILLE, 15.0))

        assertFalse(ownFramingIsStale(null, LastMainMapFraming.generation))
    }

    @Test
    fun `a framing left since by another main map outdates this one's`() {
        val leftAt = LastMainMapFraming.leave(Framing(IN_LILLE, 15.0))
        LastMainMapFraming.leave(Framing(IN_LILLE, 16.0))

        assertTrue(ownFramingIsStale(leftAt, LastMainMapFraming.generation))
    }

    @Test
    fun `a map opened on nothing in particular is handed nothing`() {
        assertNull(framingHandedOver(null, takesUpTheMainMap = false, Framing(IN_LILLE, 17.5)))
    }

    @Test
    fun `a framing asked for outranks the one the main map left`() {
        val asked = Framing(LILLE_CENTRE, 14.0)

        val left = Framing(IN_LILLE, 17.5)
        val handedOver = framingHandedOver(asked, takesUpTheMainMap = true, left)

        assertEquals(asked, handedOver)
    }

    @Test
    fun `a style built over the very file has nothing to do`() {
        assertEquals(
            MapRebuild.Nothing,
            mapRebuildFor(true, TILES_V1, TILES_V1, previousCityId = "vlille", cityId = "vlille"),
        )
    }

    @Test
    fun `the same city's data replaced rebuilds the style alone`() {
        assertEquals(
            MapRebuild.StyleOnly,
            mapRebuildFor(true, TILES_V1, TILES_V2, previousCityId = "vlille", cityId = "vlille"),
        )
    }

    @Test
    fun `another city rebuilds everything, framing included`() {
        assertEquals(
            MapRebuild.Everything,
            mapRebuildFor(true, TILES_V1, TILES_VELIB, previousCityId = "vlille", cityId = "velib"),
        )
    }

    @Test
    fun `a first style rebuilds everything`() {
        assertEquals(
            MapRebuild.Everything,
            mapRebuildFor(false, null, TILES_V1, previousCityId = null, cityId = "vlille"),
        )
        assertEquals(
            MapRebuild.Everything,
            mapRebuildFor(false, null, TILES_V1, previousCityId = "vlille", cityId = "vlille"),
        )
    }

    /** The tiles gone, or the city given up: the panel that says so is raised. */
    @Test
    fun `a style over tiles no longer there rebuilds everything`() {
        assertEquals(
            MapRebuild.Everything,
            mapRebuildFor(true, TILES_V1, null, previousCityId = "vlille", cityId = "vlille"),
        )
        assertEquals(
            MapRebuild.Everything,
            mapRebuildFor(true, TILES_V1, null, previousCityId = "vlille", cityId = null),
        )
    }

    private companion object {
        val LILLE = BoundingBox(south = 50.5, west = 2.9, north = 50.8, east = 3.3)
        val LILLE_CENTRE = Coordinates(50.6365, 3.0635)
        val IN_LILLE = Coordinates(50.63, 3.06)
        val IN_PARIS = Coordinates(48.8566, 2.3522)
        val DEFAULTS = MapDefaults(LILLE_CENTRE, defaultZoom = 12.5, minZoom = 10, maxZoom = 16)

        /** A phone 360 dp across at a density of 3, as the Fairphone 3. */
        const val PHONE_SHORT_SIDE_PIXELS = 1_080.0
        const val PHONE_DENSITY = 3.0

        fun fix(accuracyMetres: Double) = PositionFix(IN_LILLE, accuracyMetres, 1_000L)

        const val TILES_V1 = "/data/vlille/tiles-aaaa.mbtiles"
        const val TILES_V2 = "/data/vlille/tiles-bbbb.mbtiles"
        const val TILES_VELIB = "/data/velib/tiles-cccc.mbtiles"
    }
}
