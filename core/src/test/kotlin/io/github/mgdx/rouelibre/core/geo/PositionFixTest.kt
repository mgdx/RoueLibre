package io.github.mgdx.rouelibre.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the arbitration between the fixes of two providers (SPEC §10).
 *
 * What is verified here is above all that the displayed point **moves**: the
 * bug this rule answers was a point that stayed where it was while the device
 * went on, the coarse network fix overwriting the satellite one every two
 * seconds.
 */
class PositionFixTest {

    private val lille = Coordinates(50.6371, 3.0630)

    private fun fix(atMillis: Long, accuracyMetres: Double?) =
        PositionFix(lille, accuracyMetres, atMillis)

    @Test
    fun `the first fix of all is always worth showing`() {
        assertTrue(fix(1_000, 800.0).improvesOn(null))
    }

    @Test
    fun `a fix no newer than the displayed one is not shown`() {
        val shown = fix(10_000, 12.0)
        assertFalse(fix(10_000, 5.0).improvesOn(shown))
        assertFalse(fix(9_000, 5.0).improvesOn(shown))
    }

    @Test
    fun `a satellite fix follows the walker from one metre to the next`() {
        // The very case the point used to freeze on: accuracy wanders around
        // ten metres, and every one of those fixes must be displayed.
        var shown = fix(0, 8.0)
        listOf(11.0, 9.0, 14.0, 10.0).forEachIndexed { step, accuracy ->
            val next = fix((step + 1) * 2_000L, accuracy)
            assertTrue("the point stopped following at step $step", next.improvesOn(shown))
            shown = next
        }
    }

    @Test
    fun `a coarse fix does not land on top of a precise one`() {
        val satellites = fix(10_000, 9.0)
        assertFalse(fix(12_000, 1_200.0).improvesOn(satellites))
    }

    @Test
    fun `a coarse fix takes over once the precise one has aged`() {
        // Under a roof the satellites go silent: after half a minute, a
        // position to within a kilometre is worth more than a point that is
        // certainly no longer where it says.
        val satellites = fix(10_000, 9.0)
        assertFalse(fix(39_000, 1_200.0).improvesOn(satellites))
        assertTrue(fix(40_000, 1_200.0).improvesOn(satellites))
    }

    @Test
    fun `a fix carrying no accuracy is shown rather than dropped`() {
        // Nothing to arbitrate on: turning it down would leave the point
        // frozen on a device whose provider says nothing about its accuracy.
        assertTrue(fix(12_000, null).improvesOn(fix(10_000, 9.0)))
        assertTrue(fix(12_000, 1_200.0).improvesOn(fix(10_000, null)))
    }

    @Test
    fun `a fix is precise enough at the width of a boulevard`() {
        assertTrue(fix(0, 25.0).isPreciseEnough)
        assertFalse(fix(0, 25.1).isPreciseEnough)
        assertFalse(fix(0, null).isPreciseEnough)
    }

    @Test
    fun `the glide walks the straight line between two fixes`() {
        val from = PositionFix(Coordinates(50.0, 3.0), 40.0, 1_000)
        val to = PositionFix(Coordinates(50.2, 3.4), 20.0, 3_000)
        val midway = from.interpolatedTowards(to, 0.5)
        assertEquals(50.1, midway.coordinates.latitude, 1e-9)
        assertEquals(3.2, midway.coordinates.longitude, 1e-9)
        assertEquals(30.0, midway.accuracyMetres!!, 1e-9)
        // An intermediate step is a way of drawing the target fix, not a
        // third measurement: it carries the target's clock.
        assertEquals(3_000, midway.takenAtMillis)
    }

    @Test
    fun `the glide starts and ends exactly on its two fixes`() {
        val from = PositionFix(Coordinates(50.0, 3.0), 40.0, 1_000)
        val to = PositionFix(Coordinates(50.2, 3.4), 20.0, 3_000)
        assertEquals(from.coordinates, from.interpolatedTowards(to, 0.0).coordinates)
        assertEquals(to.coordinates, from.interpolatedTowards(to, 1.0).coordinates)
        // An animator may overshoot its nominal range; the walk may not.
        assertEquals(from.coordinates, from.interpolatedTowards(to, -0.1).coordinates)
        assertEquals(to.coordinates, from.interpolatedTowards(to, 1.1).coordinates)
    }

    @Test
    fun `a fix is no older than an age up to that age exactly`() {
        val taken = fix(10_000, 12.0)
        assertTrue(taken.isNoOlderAt(130_000, 120_000))
        assertFalse(taken.isNoOlderAt(130_001, 120_000))
        assertTrue(taken.isNoOlderAt(4_000, 120_000))
    }

    @Test
    fun `a fix taken seconds ago answers where one is now`() {
        val taken = fix(10_000, 12.0)
        assertTrue(taken.isCurrentAt(10_000))
        assertTrue(taken.isCurrentAt(20_000))
        assertFalse(taken.isCurrentAt(20_001))
    }

    @Test
    fun `a fix replayed a minute after it was taken does not`() {
        assertFalse(fix(10_000, 12.0).isCurrentAt(70_000))
    }

    @Test
    fun `a fix stamped after the present instant is current`() {
        // A wall-clock time converted after the clock was set back.
        assertTrue(fix(10_000, 12.0).isCurrentAt(4_000))
    }

    @Test
    fun `a fix stops passing for the present position after a minute`() {
        val taken = fix(10_000, 9.0)
        assertFalse(taken.isStaleAt(69_999))
        assertTrue(taken.isStaleAt(70_000))
        assertEquals(70_000, taken.staleAtMillis)
    }

    /** A fix given under the "approximate" permission alone, a kilometre wide. */
    private fun approximate(atMillis: Long) =
        PositionFix(lille, 1_000.0, atMillis, approximate = true)

    @Test
    fun `an approximate fix answers where one is now until its refresh is overdue`() {
        // The system refreshes it every ten minutes: six minutes old, it is
        // the freshest position the application will be given.
        val taken = approximate(10_000)
        assertTrue(taken.isCurrentAt(10_000 + 6 * 60_000))
        assertTrue(taken.isCurrentAt(10_000 + 600_000 + 10_000))
        assertFalse(taken.isCurrentAt(10_000 + 600_000 + 10_001))
    }

    @Test
    fun `an approximate fix stays recent two minutes past its overdue refresh`() {
        val taken = approximate(10_000)
        assertTrue(taken.isNoOlderAt(10_000 + 600_000 + RECENT_AGE_MILLIS, RECENT_AGE_MILLIS))
        assertFalse(taken.isNoOlderAt(10_000 + 600_001 + RECENT_AGE_MILLIS, RECENT_AGE_MILLIS))
    }

    @Test
    fun `an approximate fix greys a minute past its overdue refresh`() {
        // Not a minute after it was taken: nine minutes of every ten grey,
        // circle withdrawn, while nothing fresher could be had.
        val taken = approximate(10_000)
        assertFalse(taken.isStaleAt(10_000 + 6 * 60_000))
        assertFalse(taken.isStaleAt(10_000 + 660_000 - 1))
        assertTrue(taken.isStaleAt(10_000 + 660_000))
        assertEquals(10_000 + 660_000L, taken.staleAtMillis)
    }

    @Test
    fun `a precise fix of the same age is refused, greyed and dropped as before`() {
        val taken = fix(10_000, 1_000.0)
        val sixMinutesLater = 10_000 + 6 * 60_000L
        assertFalse(taken.isCurrentAt(sixMinutesLater))
        assertTrue(taken.isStaleAt(sixMinutesLater))
        assertFalse(taken.isNoOlderAt(sixMinutesLater, RECENT_AGE_MILLIS))
    }

    @Test
    fun `a precise or an approximate fix ends the wait, a wide precise one does not`() {
        // Under the approximate permission alone nothing sharper comes for ten
        // minutes: waiting four seconds more for it was waiting for nothing.
        assertTrue(fix(0, 12.0).endsTheWait)
        assertTrue(approximate(0).endsTheWait)
        assertFalse(fix(0, 1_000.0).endsTheWait)
        assertFalse(fix(0, null).endsTheWait)
    }

    @Test
    fun `a sharper precise fix takes over from an approximate one shown`() {
        // The precise permission granted while the map is up: its first fix
        // must replace the coarse point at once, not wait for it to age.
        val coarse = approximate(10_000)
        assertTrue(fix(12_000, 8.0).improvesOn(coarse))
        assertFalse(coarse.improvesOn(fix(12_000, 8.0)))
    }

    @Test
    fun `the glide carries whether the target fix is approximate`() {
        val from = fix(1_000, 900.0)
        val to = approximate(3_000)
        assertTrue(from.interpolatedTowards(to, 0.5).approximate)
        assertFalse(to.interpolatedTowards(from, 0.5).approximate)
    }

    @Test
    fun `a fix without accuracy hands the circle's width to the other fix`() {
        val from = PositionFix(Coordinates(50.0, 3.0), null, 1_000)
        val to = PositionFix(Coordinates(50.2, 3.4), 20.0, 3_000)
        assertEquals(20.0, from.interpolatedTowards(to, 0.5).accuracyMetres!!, 1e-9)
        assertEquals(null, to.interpolatedTowards(from, 0.5).accuracyMetres)
    }

    @Test
    fun `the bearing turns by the shorter way round`() {
        // From 350° to 10° the short way passes through north: halfway is 0°,
        // where plain averaging would say 180° — due south, the exact
        // opposite of both headings.
        val from = PositionFix(Coordinates(50.0, 3.0), 10.0, 1_000, bearingDegrees = 350.0)
        val to = PositionFix(Coordinates(50.2, 3.4), 10.0, 3_000, bearingDegrees = 10.0)
        assertEquals(0.0, from.interpolatedTowards(to, 0.5).bearingDegrees!!, 1e-9)
        assertEquals(0.0, to.interpolatedTowards(from, 0.5).bearingDegrees!!, 1e-9)
        assertEquals(355.0, from.interpolatedTowards(to, 0.25).bearingDegrees!!, 1e-9)
        assertEquals(10.0, from.interpolatedTowards(to, 1.0).bearingDegrees!!, 1e-9)
    }

    @Test
    fun `a fix without a bearing hands the direction to the other fix`() {
        // A walker who stops loses the cone at once: the glide toward a
        // bearingless fix must not keep pointing the old way.
        val moving = PositionFix(Coordinates(50.0, 3.0), 10.0, 1_000, bearingDegrees = 90.0)
        val standing = PositionFix(Coordinates(50.2, 3.4), 10.0, 3_000)
        assertEquals(null, moving.interpolatedTowards(standing, 0.5).bearingDegrees)
        assertEquals(90.0, standing.interpolatedTowards(moving, 0.5).bearingDegrees!!, 1e-9)
    }
}
