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
 * One case reads like the silent refusal and is not: a first dialog dismissed
 * without an answer — a touch outside it — leaves the flag false on both
 * sides. It is accepted: the sentence said is true in that case too, the
 * permission is not granted, and the way to the settings is a button on a
 * banner, not a second dialog.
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
