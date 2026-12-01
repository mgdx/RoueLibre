package io.github.mgdx.rouelibre.ui.map

import io.github.mgdx.rouelibre.core.geo.PositionFix
import io.github.mgdx.rouelibre.core.geo.improvesOn
import io.github.mgdx.rouelibre.data.location.LocationReading

/**
 * The user's point on a map screen, and what becomes of it as news of the
 * position arrives (SPEC §7.1) — apart from the screen, so that each decision
 * can be read and tested without an Android runtime (SPEC §14).
 *
 * **This is the arbitration that decides what the map shows.** Every fix is
 * weighed here against the one shown, wherever it comes from: the following,
 * "locate me", the system's last position served again when the following
 * restarts on the way back to the screen. [io.github.mgdx.rouelibre.data.location.DeviceLocation.positions]
 * arbitrates too, but only among its own fixes and only since it last
 * started; taken at its word, it or "locate me" could set the point back on an
 * older, wider fix than the one already drawn.
 *
 * Location switched off, or the permission withdrawn, takes the point away: a
 * point kept there would claim a position the user has just told the device to
 * stop measuring, or the application to stop knowing.
 *
 * @param draw draws a fix, or clears the point and its circle given `null`.
 */
internal class ShownPoint(private val draw: (PositionFix?) -> Unit) {

    /**
     * The fix shown, held in memory for the life of the screen only.
     *
     * It survives a rebuild of the view — going through the list and coming
     * back, or a rotation, must not make the point vanish until the next
     * fix — and nothing else: it is written nowhere (SPEC §2, C3). The fix and
     * not its coordinates alone: the circle of uncertainty has to come back
     * with the point it belongs to.
     */
    var fix: PositionFix? = null
        private set

    /**
     * Applies what the following reported.
     *
     * @return the fix now drawn in place of another, `null` when the point
     *   took none — location off, or a fix no better than the one shown.
     */
    fun receive(reading: LocationReading): PositionFix? = when (reading) {
        LocationReading.LocationOff -> {
            clear()
            null
        }

        is LocationReading.Fix -> reading.fix.takeIf(::offer)
    }

    /**
     * Applies what "locate me" found.
     *
     * Nothing found with location switched off clears the point, which the
     * screen is about to call unavailable. Nothing found with location on — a
     * roof, ten seconds of waiting, a last fix too old to fall back on — keeps
     * it: where the device was last seen is still worth showing, and greyed it
     * already says it is no more than that.
     *
     * @return the fix to frame the map on — the one now shown, which may be
     *   better than [found] — or `null` when nothing was found.
     */
    fun located(found: PositionFix?, locationAvailable: Boolean): PositionFix? {
        if (found == null) {
            if (!locationAvailable) clear()
            return null
        }
        offer(found)
        return fix
    }

    /** Applies the permission, read again: withdrawn, it takes the point along. */
    fun permissionRead(permitted: Boolean) {
        if (!permitted) clear()
    }

    /**
     * Holds a fix without drawing it — the map is about to be framed on it, and
     * the style it will be drawn into is not there yet.
     *
     * @return the fix held, which is the one to frame on: [candidate] unless
     *   the one already held is better.
     */
    fun remember(candidate: PositionFix): PositionFix {
        if (candidate.improvesOn(fix)) fix = candidate
        return fix ?: candidate
    }

    /** Draws the fix held again, after the style it was drawn in went. */
    fun redraw() {
        draw(fix)
    }

    /** Draws [candidate] if it improves on the fix shown; whether it did. */
    private fun offer(candidate: PositionFix): Boolean {
        if (!candidate.improvesOn(fix)) return false
        fix = candidate
        draw(candidate)
        return true
    }

    private fun clear() {
        fix = null
        draw(null)
    }
}
