package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.zoomShowingUncertainty
import org.junit.Assert.assertEquals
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
    fun `a first fix already past the screen backs the map off too`() {
        assertNotNull(zoomReframing(WIDE, previous = null, camera(), NOW))
    }

    @Test
    fun `nothing moves while a finger is on the map`() {
        assertNull(zoomReframing(WIDE, PRECISE, camera(moving = true), NOW))
    }

    @Test
    fun `nothing moves while the user's point is out of view`() {
        assertNull(zoomReframing(WIDE, PRECISE, camera(userInView = false), NOW))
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

    private fun camera(
        zoom: Double = STREET,
        userInView: Boolean = true,
        moving: Boolean = false,
    ) = CameraAtFix(zoom, SHORT_SIDE, DENSITY, userInView, moving)

    private companion object {
        val LILLE = Coordinates(50.6371, 3.0630)
        const val NOW = 1_000_000L
        const val STREET = 16.0

        /** The Fairphone 3: 1 080 pixels across at a density of 3. */
        const val SHORT_SIDE = 1_080.0
        const val DENSITY = 3.0

        fun fix(accuracy: Double, takenAt: Long = NOW - 1_000L) =
            PositionFix(LILLE, accuracy, takenAt)

        val PRECISE = fix(8.0)
        val WIDE = fix(800.0)
    }
}
