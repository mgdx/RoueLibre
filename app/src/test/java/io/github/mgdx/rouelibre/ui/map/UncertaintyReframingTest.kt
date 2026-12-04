package io.github.mgdx.rouelibre.ui.map

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty
import io.github.mgdx.rouelibre.data.location.LocationReading
import io.github.mgdx.rouelibre.ui.stations.StationDetailSheet
import io.github.mgdx.rouelibre.ui.stations.StreetBikeSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The map backing off when the followed circle grows past the screen
 * (SPEC §7.1, since 1 December 2026).
 *
 * The anomaly held shut, as seen on a Fairphone 3: a point precise to eight
 * metres, framed at the street's zoom by "locate me", gave way half a minute
 * later to a fix eight hundred metres wide, and the circle veiled the map from
 * edge to edge while the framing stayed put.
 */
class UncertaintyReframingTest {

    @Test
    fun `a circle grown past the screen backs the map off as locate me would`() {
        val zoom = zoomReframing(WIDE, PRECISE, camera(), NOW)

        assertNotNull(zoom)
        assertEquals(WIDE.zoomShowingUncertainty(STREET, SHORT_SIDE, DENSITY), zoom!!, 1e-9)
        assertTrue(zoom < STREET)
    }

    @Test
    fun `a first fix leaves the framing it finds alone`() {
        // The screen just rebuilt, or the journey framed on its track: no
        // circle was seen to fit, so none is seen to grow.
        assertNull(zoomReframing(fix(400.0), previous = null, camera(), NOW))
    }

    @Test
    fun `a first fix already overflowing leaves the framing alone`() {
        assertNull(zoomReframing(WIDE, previous = null, camera(), NOW))
    }

    @Test
    fun `nothing moves while a finger is moving the map`() {
        assertNull(zoomReframing(WIDE, PRECISE, camera(moving = true), NOW))
    }

    @Test
    fun `nothing moves while the screen holds its framing`() {
        // A point being picked, or a station's sheet open.
        assertNull(zoomReframing(WIDE, PRECISE, camera(held = true), NOW))
    }

    @Test
    fun `nothing moves while the user's point is out of view`() {
        assertNull(zoomReframing(WIDE, PRECISE, camera(inView = { false }), NOW))
    }

    @Test
    fun `the point before the fix in view is enough`() {
        val before = PRECISE.coordinates
        assertNotNull(
            zoomReframing(
                WIDE.copy(coordinates = ELSEWHERE),
                PRECISE,
                camera(inView = {
                    it ==
                        before
                }),
                NOW,
            ),
        )
    }

    @Test
    fun `a shrinking circle brings the map no closer`() {
        assertNull(zoomReframing(PRECISE, WIDE, camera(), NOW))
        assertNull(zoomReframing(fix(400.0), WIDE, camera(), NOW))
    }

    @Test
    fun `a circle still within the screen leaves the framing alone`() {
        assertNull(zoomReframing(fix(60.0), PRECISE, camera(), NOW))
    }

    /**
     * On the equator, at zoom 14, a dp spans 2π · 6 378 137 / 512 / 2^14 m,
     * and a radius of 180 dp makes the circle exactly the 360 dp of the
     * Fairphone 3's shorter side.
     */
    @Test
    fun `a circle exactly as wide as the shorter side does not overflow, wider does`() {
        val radius = 2 * Math.PI * 6_378_137.0 / 512.0 * 180.0 / 16_384.0
        val onEquator = Coordinates(0.0, 0.0)
        val exact = fix(radius).copy(coordinates = onEquator)
        val before = PRECISE.copy(coordinates = onEquator)

        assertNull(zoomReframing(exact, before, camera(zoom = 14.0), NOW))
        assertNotNull(zoomReframing(exact, before, camera(zoom = 14.001), NOW))
    }

    @Test
    fun `a circle that overflowed already was left so by the user`() {
        // Zoomed in on purpose past a 400 m circle: a wider one does not
        // pull the map back at every fix.
        assertNull(zoomReframing(WIDE, fix(400.0), camera(), NOW))
    }

    @Test
    fun `a circle the previous fix no longer drew counts as fitting`() {
        val greyed = fix(400.0, takenAt = NOW - 90_000L)
        assertNotNull(zoomReframing(WIDE, greyed, camera(), NOW))
    }

    @Test
    fun `a fix already grey on arrival draws no circle and moves nothing`() {
        val greyed = fix(800.0, takenAt = NOW - 90_000L)
        assertNull(zoomReframing(greyed, PRECISE, camera(), NOW))
    }

    @Test
    fun `the reframed circle does not overflow, so the next fix leaves it`() {
        val zoom = checkNotNull(zoomReframing(WIDE, PRECISE, camera(), NOW))
        assertNull(zoomReframing(fix(800.0, takenAt = NOW), WIDE, camera(zoom = zoom), NOW))
    }

    @Test
    fun `a reframe cut short by the map's floor is not tried again`() {
        // Ten kilometres wants a zoom under 10; the map stops at 11, and the
        // circle still overflows there.
        val huge = fix(10_000.0)
        val wanted = checkNotNull(zoomReframing(huge, PRECISE, camera(), NOW))
        assertTrue(wanted < MIN_ZOOM)

        val next = fix(10_000.0, takenAt = NOW)
        assertNull(zoomReframing(next, huge, camera(zoom = MIN_ZOOM), NOW))
    }

    @Test
    fun `a growth during a move is owed, and framed once the camera rests`() {
        val reframing = UncertaintyReframing()
        assertNull(reframing.onFollowed(PRECISE, WIDE, camera(moving = true), NOW))

        val framing = reframing.onSettled(camera(), NOW)

        assertEquals(WIDE.coordinates, framing?.target)
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a growth before the style is in place is owed until it is`() {
        val reframing = UncertaintyReframing()
        assertNull(reframing.onFollowed(PRECISE, WIDE, camera = null, NOW))
        assertNotNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a fix arriving while one is owed is weighed against the fix seen fitting`() {
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(moving = true), NOW)
        val wider = fix(900.0, takenAt = NOW)

        // Against WIDE it would read as a circle already overflowing.
        val framing = reframing.onFollowed(WIDE, wider, camera(), NOW)

        assertNotNull(framing)
    }

    @Test
    fun `a gesture drops what is owed`() {
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(moving = true), NOW)
        reframing.drop()
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a point withdrawn while a reframe is owed leaves nothing to frame`() {
        // Location switched off mid-gesture: ShownPoint draws null, which the
        // screen passes on as a withdrawal.
        val reframing = UncertaintyReframing()
        val shown = ShownPoint { if (it == null) reframing.drop() }
        shown.receive(LocationReading.Fix(PRECISE))
        reframing.onFollowed(PRECISE, WIDE, camera(moving = true), NOW)

        shown.receive(LocationReading.LocationOff)

        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `the sheet of a station or of a bike holds the main map's framing`() {
        assertTrue(mainMapHoldsFraming(picking = false) { it == StationDetailSheet.TAG })
        assertTrue(mainMapHoldsFraming(picking = false) { it == StreetBikeSheet.TAG })
        assertTrue(mainMapHoldsFraming(picking = true) { false })
        assertFalse(mainMapHoldsFraming(picking = false) { false })
        assertFalse(mainMapHoldsFraming(picking = false) { it == "anything-else" })
    }

    @Test
    fun `a growth under a sheet is framed once the sheet closes`() {
        // Since 4 December 2026: the veil was left until "locate me".
        val reframing = UncertaintyReframing()
        assertNull(reframing.onFollowed(PRECISE, WIDE, camera(held = true), NOW))

        val framing = reframing.onSettled(camera(), NOW)

        assertEquals(WIDE.coordinates, framing?.target)
        assertEquals(WIDE.zoomShowingUncertainty(STREET, SHORT_SIDE, DENSITY), framing!!.zoom, 1e-9)
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `the camera resting under the open sheet keeps the reframe owed`() {
        // The sheet aims the map at its marker and the camera comes to rest
        // while the sheet is still open.
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(moving = true, held = true), NOW)

        assertNull(reframing.onSettled(camera(held = true), NOW))
        assertNotNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a sheet closing over a circle that fits moves nothing`() {
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, fix(60.0), camera(held = true), NOW)
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a circle shrinking back to fit under the sheet is not framed when it closes`() {
        // The latest fix is the one weighed: the veil it owed is gone.
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(held = true), NOW)
        reframing.onFollowed(WIDE, fix(60.0, takenAt = NOW), camera(held = true), NOW)
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a sheet closing with the point out of view moves nothing`() {
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(held = true), NOW)
        assertNull(reframing.onSettled(camera(inView = { false }), NOW))
    }

    @Test
    fun `a gesture under the open sheet drops the reframe owed`() {
        val reframing = UncertaintyReframing()
        reframing.onFollowed(PRECISE, WIDE, camera(held = true), NOW)
        reframing.drop()
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `a circle overflowing before the sheet opened is not framed when it closes`() {
        // Zoomed in on purpose past the circle: the sheet changes nothing.
        val reframing = UncertaintyReframing()
        reframing.onFollowed(fix(400.0), WIDE, camera(held = true), NOW)
        assertNull(reframing.onSettled(camera(), NOW))
    }

    @Test
    fun `only the sheets aiming at a marker release the hold`() {
        assertTrue(isMarkerSheet(StationDetailSheet.TAG))
        assertTrue(isMarkerSheet(StreetBikeSheet.TAG))
        assertFalse(isMarkerSheet("anything-else"))
        assertFalse(isMarkerSheet(null))
    }

    @Test
    fun `a settling camera with nothing owed moves nothing`() {
        assertNull(UncertaintyReframing().onSettled(camera(), NOW))
    }

    @Test
    fun `a growth owed under a sheet survives a turn of the phone and is framed when it closes`() {
        // Since 4 December 2026: the rebuilt screen came with a reframing that
        // owed nothing, and the sheet closed on the veil.
        val store = ViewModelStore()
        reframingIn(store).onFollowed(PRECISE, WIDE, camera(held = true), NOW)

        // The activity rebuilt: the same store, a new screen, a landscape map.
        val rebuilt = reframingIn(store)
        assertNull(rebuilt.onSettled(camera(held = true, shortSide = LANDSCAPE_SHORT_SIDE), NOW))
        val framing = rebuilt.onSettled(camera(shortSide = LANDSCAPE_SHORT_SIDE), NOW)

        assertEquals(WIDE.coordinates, framing?.target)
        // Weighed against the rebuilt map, not a zoom carried over.
        assertEquals(
            WIDE.zoomShowingUncertainty(STREET, LANDSCAPE_SHORT_SIDE, DENSITY),
            framing!!.zoom,
            1e-9,
        )
    }

    @Test
    fun `a point in view before the turn counts as in view on the map turned on its side`() {
        // As seen on a Fairphone 3 on 4 December 2026: the point stood near
        // the top of the upright map, above the sheet; turned, the same
        // framing cropped to a landscape view left it above the screen, the
        // circle still veiling all of it, and the sheet closed on the veil.
        val store = ViewModelStore()
        reframingIn(store).apply {
            onFollowed(PRECISE, WIDE, camera(held = true), NOW)
            onTurning(camera(held = true))
        }

        val rebuilt = reframingIn(store)
        // The followed fix is played again on the rebuilt screen, before its
        // map is there.
        assertNull(rebuilt.onFollowed(null, WIDE, null, NOW))
        val turned = camera(shortSide = LANDSCAPE_SHORT_SIDE, inView = { false })
        val framing = rebuilt.onSettled(turned, NOW)

        assertEquals(WIDE.coordinates, framing?.target)
    }

    @Test
    fun `a point out of view before the turn is not framed after it`() {
        // A map panned off to another neighbourhood is read there, turned
        // or not.
        val store = ViewModelStore()
        reframingIn(store).apply {
            onFollowed(PRECISE, WIDE, camera(held = true), NOW)
            onTurning(camera(held = true, inView = { false }))
        }

        val turned = camera(shortSide = LANDSCAPE_SHORT_SIDE, inView = { false })
        assertNull(reframingIn(store).onSettled(turned, NOW))
    }

    @Test
    fun `a point seen in view before a first turn stays so across a second`() {
        val store = ViewModelStore()
        reframingIn(store).apply {
            onFollowed(PRECISE, WIDE, camera(held = true), NOW)
            onTurning(camera(held = true))
            onTurning(camera(held = true, inView = { false }))
        }

        assertNotNull(reframingIn(store).onSettled(camera(inView = { false }), NOW))
    }

    @Test
    fun `a turn on a map that cannot be read counts the point as out of view`() {
        val store = ViewModelStore()
        reframingIn(store).apply {
            onFollowed(PRECISE, WIDE, camera(held = true), NOW)
            onTurning(null)
        }

        assertNull(reframingIn(store).onSettled(camera(inView = { false }), NOW))
    }

    @Test
    fun `a gesture after the turn drops the point seen in view with what is owed`() {
        val store = ViewModelStore()
        reframingIn(store).apply {
            onFollowed(PRECISE, WIDE, camera(held = true), NOW)
            onTurning(camera(held = true))
        }

        val rebuilt = reframingIn(store)
        rebuilt.drop()
        // A later growth under a sheet starts afresh, out of view.
        rebuilt.onFollowed(PRECISE, WIDE, camera(held = true), NOW)
        assertNull(rebuilt.onSettled(camera(inView = { false }), NOW))
    }

    @Test
    fun `a turn of the phone with nothing owed frames nothing when the sheet closes`() {
        val store = ViewModelStore()
        reframingIn(store).onFollowed(PRECISE, fix(60.0), camera(held = true), NOW)

        assertNull(reframingIn(store).onSettled(camera(shortSide = LANDSCAPE_SHORT_SIDE), NOW))
    }

    @Test
    fun `the death of the process drops what is owed`() {
        // A new store: the first fix after it finds a framing nobody saw the
        // circle grow over, and leaves it.
        reframingIn(ViewModelStore()).onFollowed(PRECISE, WIDE, camera(held = true), NOW)

        assertNull(reframingIn(ViewModelStore()).onSettled(camera(), NOW))
    }

    @Test
    fun `a turn of the phone keeps what a carried reframing owes`() {
        assertFalse(dropsOwedOnViewDestroyed(carried = true, changingConfigurations = true))
    }

    @Test
    fun `leaving for another screen drops what is owed`() {
        // "From here" on a station's sheet: the map gives way to the journey
        // search, and comes back on fixes nobody saw.
        assertTrue(dropsOwedOnViewDestroyed(carried = true, changingConfigurations = false))
    }

    @Test
    fun `a reframing living with its map drops what it owes on any rebuild`() {
        assertTrue(dropsOwedOnViewDestroyed(carried = false, changingConfigurations = true))
        assertTrue(dropsOwedOnViewDestroyed(carried = false, changingConfigurations = false))
    }

    private fun reframingIn(store: ViewModelStore): UncertaintyReframing =
        ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[
            UncertaintyReframingViewModel::class.java,
        ].reframing

    private fun camera(
        zoom: Double = STREET,
        moving: Boolean = false,
        held: Boolean = false,
        inView: (Coordinates) -> Boolean = { true },
        shortSide: Double = SHORT_SIDE,
    ) = CameraAtFix(zoom, shortSide, DENSITY, moving, held, inView)

    private companion object {
        val LILLE = Coordinates(50.6371, 3.0630)
        val ELSEWHERE = Coordinates(50.6450, 3.0700)
        const val NOW = 1_000_000L
        const val STREET = 16.0
        const val MIN_ZOOM = 11.0

        /** The Fairphone 3: 1 080 pixels across at a density of 3. */
        const val SHORT_SIDE = 1_080.0

        /** The map's height on the same phone turned, under the system bars. */
        const val LANDSCAPE_SHORT_SIDE = 870.0
        const val DENSITY = 3.0

        fun fix(accuracy: Double, takenAt: Long = NOW - 1_000L) =
            PositionFix(LILLE, accuracy, takenAt)

        val PRECISE = fix(8.0)
        val WIDE = fix(800.0)
    }
}
