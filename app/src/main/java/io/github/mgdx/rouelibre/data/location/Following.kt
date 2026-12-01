package io.github.mgdx.rouelibre.data.location

import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.RECENT_AGE_MILLIS
import io.github.mgdx.rouelibre.core.geo.improvesOn
import io.github.mgdx.rouelibre.core.geo.isNoOlderAt

/** What a provider subscription reports, as it comes and before any sorting. */
internal sealed interface ProviderEvent {

    /** A provider measured a position. */
    data class Located(val fix: PositionFix) : ProviderEvent

    /** A provider was switched on. */
    data object Enabled : ProviderEvent

    /** A provider was switched off — possibly not the last one. */
    data object Disabled : ProviderEvent
}

/** One step of [Following]: the state after an event, and what to emit, if anything. */
internal data class FollowStep(val state: Following, val emitted: LocationReading?)

/**
 * The state of [DeviceLocation.positions], apart from the system, so that what
 * it emits can be read and tested without an Android runtime (SPEC §14).
 *
 * Its arbitration of fixes only spares the screen the fixes that would change
 * nothing; the one that decides what the map shows is the screen's own, which
 * also sees "locate me" and outlives a restart of this flow.
 *
 * @property shown the last fix emitted, `null` since location went off.
 * @property off whether location off has been emitted and still holds: each
 *   provider reports its own switching off, and the user made one gesture.
 */
internal data class Following(val shown: PositionFix? = null, val off: Boolean = false) {

    /**
     * What [event] changes, location being switched on or not at that instant
     * as [locationOn] says.
     *
     * **A fix older than [RECENT_AGE_MILLIS] is not followed.** The system
     * hands every new listener the last position it holds, whatever its age —
     * six minutes, on a Fairphone 3 — and following took it for news: the map
     * opened on the city, a position that old being refused for the framing,
     * with a grey point standing on it all the same. One age now decides both,
     * the one [DeviceLocation.lastKnown] already applied to the fix following
     * starts from (SPEC §7.1); under the approximate permission alone it
     * counts from the refresh the system owed the fix, as every age does
     * ([PositionFix.approximate]). A fix that passes and then ages still greys
     * on screen: that is the display's rule, not this one.
     *
     * @param nowMillis the present instant, on the forward-only clock the
     *   fixes are stamped with.
     */
    fun next(event: ProviderEvent, locationOn: Boolean, nowMillis: Long): FollowStep =
        when (event) {
            is ProviderEvent.Located ->
                if (isWorthShowing(event.fix, nowMillis)) {
                    FollowStep(Following(shown = event.fix), LocationReading.Fix(event.fix))
                } else {
                    FollowStep(this, null)
                }

            // Nothing to say until a fix does; but the next switching off must be
            // reported again, whether or not a fix came through here in between —
            // "locate me" may have put a point back on the map meanwhile.
            ProviderEvent.Enabled -> FollowStep(copy(off = !locationOn), null)

            // One provider going may leave another: only all of them going is
            // location switched off. What was shown goes with it, so that the first
            // fix after location comes back does not have to beat it.
            ProviderEvent.Disabled ->
                if (locationOn || off) {
                    FollowStep(this, null)
                } else {
                    FollowStep(Following(off = true), LocationReading.LocationOff)
                }
        }

    private fun isWorthShowing(fix: PositionFix, nowMillis: Long): Boolean =
        fix.isNoOlderAt(nowMillis, RECENT_AGE_MILLIS) && fix.improvesOn(shown)

    companion object {
        /**
         * Where following starts: location off is said at once, otherwise the
         * fix the system already holds is served straight away — waiting for
         * the first fix would leave the map without a point for several seconds
         * while one is perfectly well known.
         */
        fun start(locationOn: Boolean, lastKnown: PositionFix?): FollowStep = when {
            !locationOn -> FollowStep(Following(off = true), LocationReading.LocationOff)
            lastKnown != null -> FollowStep(
                Following(shown = lastKnown),
                LocationReading.Fix(lastKnown),
            )
            else -> FollowStep(Following(), null)
        }
    }
}
