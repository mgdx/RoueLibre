package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.data.location.LocationReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The user's point on a map screen as news of the position arrives (SPEC §7.1). */
class ShownPointTest {

    /** Every call to the display, in order; `null` is a clearing. */
    private val drawn = mutableListOf<PositionFix?>()
    private val point = ShownPoint { drawn += it }

    @Test
    fun `location switched off clears the point, and a rebuild does not bring it back`() {
        point.receive(LocationReading.Fix(COARSE))
        point.receive(LocationReading.LocationOff)
        point.redraw()

        assertNull(point.fix)
        assertEquals(listOf(COARSE, null, null), drawn)
    }

    @Test
    fun `an approximate point gives way to the first newer precise fix`() {
        // The precise permission granted while the map shows a coarse point.
        val approximate = fix(accuracy = 1_800.0, at = 1_000).copy(approximate = true)
        point.receive(LocationReading.Fix(approximate))
        point.receive(LocationReading.Fix(PRECISE))

        assertEquals(PRECISE, point.fix)
        assertEquals(listOf(approximate, PRECISE), drawn)
    }

    @Test
    fun `a followed fix is handed on only when it takes the point's place`() {
        // What the screen weighs for a reframe: a fix turned down, or the same
        // fix delivered again, did not change the circle on the map.
        assertEquals(COARSE, point.receive(LocationReading.Fix(COARSE)))
        assertNull(point.receive(LocationReading.Fix(COARSE)))
        assertEquals(SHARPER, point.receive(LocationReading.Fix(SHARPER)))
        assertNull(point.receive(LocationReading.Fix(COARSE)))
        assertNull(point.receive(LocationReading.LocationOff))
    }

    @Test
    fun `location switched off with nothing held still clears the display`() {
        point.receive(LocationReading.LocationOff)
        assertEquals(listOf<PositionFix?>(null), drawn)
    }

    @Test
    fun `the permission withdrawn clears the point`() {
        point.receive(LocationReading.Fix(COARSE))
        point.permissionRead(permitted = false)
        point.redraw()

        assertNull(point.fix)
        assertEquals(listOf(COARSE, null, null), drawn)
    }

    @Test
    fun `the permission still granted leaves the point alone`() {
        point.receive(LocationReading.Fix(COARSE))
        point.permissionRead(permitted = true)
        assertEquals(COARSE, point.fix)
        assertEquals(listOf<PositionFix?>(COARSE), drawn)
    }

    @Test
    fun `the following restarting on an older fix does not set the point back`() {
        point.receive(LocationReading.Fix(PRECISE))
        // The restarted flow serves the system's last fix, older than the one shown.
        point.receive(LocationReading.Fix(COARSE))

        assertEquals(PRECISE, point.fix)
        assertEquals(listOf<PositionFix?>(PRECISE), drawn)
    }

    @Test
    fun `a sharper fix on the spot replaces the wider one`() {
        point.receive(LocationReading.Fix(COARSE))
        point.receive(LocationReading.Fix(SHARPER))
        assertEquals(listOf<PositionFix?>(COARSE, SHARPER), drawn)
    }

    @Test
    fun `after location comes back, the first fix is drawn however old`() {
        point.receive(LocationReading.Fix(PRECISE))
        point.receive(LocationReading.LocationOff)
        point.receive(LocationReading.Fix(COARSE))
        assertEquals(COARSE, point.fix)
    }

    @Test
    fun `locate me keeps a better point over an older, wider one, and frames on it`() {
        point.receive(LocationReading.Fix(PRECISE))
        val framed = point.located(COARSE, locationAvailable = true)

        assertEquals(PRECISE, framed)
        assertEquals(listOf<PositionFix?>(PRECISE), drawn)
    }

    @Test
    fun `locate me draws a fresher fix and frames on it`() {
        point.receive(LocationReading.Fix(COARSE))
        assertEquals(SHARPER, point.located(SHARPER, locationAvailable = true))
        assertEquals(SHARPER, point.fix)
    }

    @Test
    fun `locate me finding nothing under a roof keeps the point`() {
        point.receive(LocationReading.Fix(COARSE))
        val framed = point.located(null, locationAvailable = true)

        assertNull(framed)
        assertEquals(COARSE, point.fix)
        assertEquals(listOf<PositionFix?>(COARSE), drawn)
    }

    @Test
    fun `locate me finding nothing with location off clears the point`() {
        point.receive(LocationReading.Fix(COARSE))
        assertNull(point.located(null, locationAvailable = false))
        assertNull(point.fix)
        assertEquals(listOf(COARSE, null), drawn)
    }

    @Test
    fun `remember holds a fix without drawing it, and frames on it`() {
        assertEquals(COARSE, point.remember(COARSE))
        assertEquals(COARSE, point.fix)
        assertEquals(emptyList<PositionFix?>(), drawn)
    }

    @Test
    fun `remember keeps a better fix already held, and frames on that one`() {
        point.receive(LocationReading.Fix(PRECISE))
        assertEquals(PRECISE, point.remember(COARSE))
        assertEquals(PRECISE, point.fix)
    }

    private companion object {
        val COARSE = fix(accuracy = 85.0, at = 1_000)
        val SHARPER = fix(accuracy = 6.0, at = 3_000)
        val PRECISE = fix(accuracy = 8.0, at = 5_000)

        fun fix(accuracy: Double, at: Long) = PositionFix(
            coordinates = Coordinates(50.6371, 3.0630),
            accuracyMetres = accuracy,
            takenAtMillis = at,
        )
    }
}
