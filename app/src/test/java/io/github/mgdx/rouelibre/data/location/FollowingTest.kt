package io.github.mgdx.rouelibre.data.location

import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.geo.PositionFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What following the device emits, event by event (SPEC §7.1). */
class FollowingTest {

    @Test
    fun `following started with location off says so at once`() {
        val step = Following.start(locationOn = false, lastKnown = null)
        assertEquals(LocationReading.LocationOff, step.emitted)
    }

    @Test
    fun `following started with location on serves the fix already known`() {
        val known = fix(accuracy = 80.0, at = 1_000)
        assertEquals(LocationReading.Fix(known), Following.start(true, known).emitted)
    }

    @Test
    fun `location switched off is emitted once, however many providers go`() {
        val emitted = run(
            Following.start(true, fix(accuracy = 85.0, at = 1_000)).state,
            ProviderEvent.Disabled to false,
            ProviderEvent.Disabled to false,
            ProviderEvent.Disabled to false,
        )
        assertEquals(listOf(LocationReading.LocationOff), emitted)
    }

    @Test
    fun `one provider going while another stays emits nothing`() {
        val emitted = run(Following.start(true, null).state, ProviderEvent.Disabled to true)
        assertEquals(emptyList<LocationReading>(), emitted)
    }

    @Test
    fun `switched off again after coming back without any fix, it is said again`() {
        // "Locate me" may have put a point back on the map in between, past
        // this flow: the second switching off must clear it too.
        val emitted = run(
            Following.start(true, fix(accuracy = 85.0, at = 1_000)).state,
            ProviderEvent.Disabled to false,
            ProviderEvent.Enabled to true,
            ProviderEvent.Disabled to false,
        )
        assertEquals(listOf(LocationReading.LocationOff, LocationReading.LocationOff), emitted)
    }

    @Test
    fun `the first fix after location comes back is emitted however old`() {
        val before = fix(accuracy = 8.0, at = 9_000)
        val after = fix(accuracy = 90.0, at = 1_000)
        val emitted = run(
            Following.start(true, before).state,
            ProviderEvent.Disabled to false,
            ProviderEvent.Located(after) to true,
        )
        assertEquals(listOf(LocationReading.LocationOff, LocationReading.Fix(after)), emitted)
    }

    @Test
    fun `a sharper fix on the spot is emitted`() {
        val sharp = fix(accuracy = 6.0, at = 3_000)
        val emitted = run(
            Following.start(true, fix(accuracy = 70.0, at = 1_000)).state,
            ProviderEvent.Located(sharp) to true,
        )
        assertEquals(listOf(LocationReading.Fix(sharp)), emitted)
    }

    @Test
    fun `an older fix is not emitted`() {
        val step = Following.start(true, fix(accuracy = 8.0, at = 5_000)).state
            .next(ProviderEvent.Located(fix(accuracy = 8.0, at = 2_000)), locationOn = true)
        assertNull(step.emitted)
    }

    /** Feeds [events] in order, each with whether location is on at that instant. */
    private fun run(
        start: Following,
        vararg events: Pair<ProviderEvent, Boolean>,
    ): List<LocationReading> {
        var state = start
        return events.mapNotNull { (event, locationOn) ->
            val step = state.next(event, locationOn)
            state = step.state
            step.emitted
        }
    }

    private fun fix(accuracy: Double, at: Long) = PositionFix(
        coordinates = Coordinates(50.6371, 3.0630),
        accuracyMetres = accuracy,
        takenAtMillis = at,
    )
}
