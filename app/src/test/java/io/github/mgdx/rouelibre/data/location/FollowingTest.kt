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
            .next(ProviderEvent.Located(fix(accuracy = 8.0, at = 2_000)), locationOn = true, NOW)
        assertNull(step.emitted)
    }

    @Test
    fun `a fix the system replays minutes old is not followed`() {
        // Handed to every new listener whatever its age: six minutes old, it
        // was drawn as a grey point on a map that refused to frame on it.
        val replayed = fix(accuracy = 20.0, at = NOW - 6 * 60_000)
        val step = Following.start(true, null).state
            .next(ProviderEvent.Located(replayed), locationOn = true, NOW)
        assertNull(step.emitted)
        assertNull(step.state.shown)
    }

    @Test
    fun `a fix replayed past two minutes is refused, and one just within is followed`() {
        val start = Following.start(true, null).state
        val tooOld = fix(accuracy = 20.0, at = NOW - 120_001)
        val justWithin = fix(accuracy = 20.0, at = NOW - 120_000)
        assertNull(start.next(ProviderEvent.Located(tooOld), true, NOW).emitted)
        assertEquals(
            LocationReading.Fix(justWithin),
            start.next(ProviderEvent.Located(justWithin), true, NOW).emitted,
        )
    }

    @Test
    fun `a fix replayed seventy seconds old is still followed, to be drawn grey`() {
        val replayed = fix(accuracy = 20.0, at = NOW - 70_000)
        val step = Following.start(true, null).state
            .next(ProviderEvent.Located(replayed), locationOn = true, NOW)
        assertEquals(LocationReading.Fix(replayed), step.emitted)
    }

    @Test
    fun `an approximate fix six minutes old is followed`() {
        // Under the approximate permission alone the system refreshes the
        // position every ten minutes: this is the freshest one there is.
        val coarse = fix(accuracy = 1_500.0, at = NOW - 6 * 60_000).copy(approximate = true)
        val step = Following.start(true, null).state
            .next(ProviderEvent.Located(coarse), locationOn = true, NOW)
        assertEquals(LocationReading.Fix(coarse), step.emitted)
    }

    @Test
    fun `an approximate fix past its overdue refresh by two minutes is not followed`() {
        val coarse = fix(accuracy = 1_500.0, at = NOW - 720_001).copy(approximate = true)
        val step = Following.start(true, null).state
            .next(ProviderEvent.Located(coarse), locationOn = true, NOW)
        assertNull(step.emitted)
    }

    /** Feeds [events] in order, each with whether location is on at that instant. */
    private fun run(
        start: Following,
        vararg events: Pair<ProviderEvent, Boolean>,
    ): List<LocationReading> {
        var state = start
        return events.mapNotNull { (event, locationOn) ->
            val step = state.next(event, locationOn, NOW)
            state = step.state
            step.emitted
        }
    }

    private fun fix(accuracy: Double, at: Long) = PositionFix(
        coordinates = Coordinates(50.6371, 3.0630),
        accuracyMetres = accuracy,
        takenAtMillis = at,
    )

    private companion object {
        /** The present instant: the older tests' fixes are all under two minutes old by it. */
        const val NOW = 100_000L
    }
}
