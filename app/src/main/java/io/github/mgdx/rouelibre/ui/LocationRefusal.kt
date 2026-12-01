package io.github.mgdx.rouelibre.ui

/**
 * Says whether a refused location request is the system turning down a press
 * without a word, so that the answer has to point to the application's
 * settings page (SPEC §10).
 *
 * After a "don't ask again", Android answers every request with a refusal at
 * once and puts no dialog up: a press of "locate me" then did nothing visible
 * at all. Nothing in the answer says whether a dialog was shown, so it is read
 * from the rationale flag, taken just before the request and just after:
 *
 * - false before and after: no dialog could move it, the permission is fixed
 *   — this is the silent refusal;
 * - false before, true after: a dialog was shown and refused for the first
 *   time, and the button may still ask next time;
 * - true before: a dialog was shown, the user had already refused once, and
 *   said no again — pointing them at the settings would be the insistence the
 *   section forbids.
 *
 * A few cases read like the silent refusal and are not: a first dialog
 * dismissed without an answer — a touch outside it — leaves the flag false on
 * both sides, a request cancelled on its way comes back as an empty answer,
 * and some manufacturer overlays never raise the flag at all. They are
 * accepted: the sentence said is true in those cases too, the permission is
 * not granted, and the way to the settings is a button on a banner, not a
 * second dialog.
 *
 * Only a press is ever answered this way: the map's unprompted request makes
 * no use of the settings page, and nothing may point the user anywhere they
 * did not ask to go.
 *
 * @param pressed the request answers a press, not the map opening.
 * @param rationaleBefore the rationale flag of any location permission, read
 *   just before the request.
 * @param rationaleAfter the same, read once the answer has come.
 */
internal fun refusalCallsForSettings(
    pressed: Boolean,
    rationaleBefore: Boolean,
    rationaleAfter: Boolean,
): Boolean = pressed && !rationaleBefore && !rationaleAfter

/**
 * Holds, across one round trip to the system, what [refusalCallsForSettings]
 * needs from before the request: whether a press asked for it, and the
 * rationale flag as it stood then. The flag after is read on the answer.
 *
 * **Neither is saved with the screen's state, on purpose.** Should the
 * activity be rebuilt while the dialog is up, the answer comes back to a new
 * instance that holds the defaults, `pressed = false` among them — and
 * [refusalCallsForSettings] never points to the settings without a press. The
 * worst a rebuild can do is say the screen's ordinary sentence where the
 * settings could have been offered: never the other way round.
 *
 * @param showsRationale reads the rationale flag of the location permissions
 *   as it stands at the moment of the call.
 */
internal class RefusalReading(private val showsRationale: () -> Boolean) {

    /** Whether the request on its way answers a press; false after a rebuild. */
    private var pressed = false

    /** The rationale flag as it stood when the request went out. */
    private var rationaleBefore = false

    /**
     * Notes the moment before the request goes out.
     *
     * @param pressed whether a press asked for it.
     */
    fun requestGoingOut(pressed: Boolean) {
        this.pressed = pressed
        rationaleBefore = showsRationale()
    }

    /** Reads the flag again on a refusal, and decides — see [refusalCallsForSettings]. */
    fun refusalCallsForSettings(): Boolean =
        refusalCallsForSettings(pressed, rationaleBefore, showsRationale())
}
