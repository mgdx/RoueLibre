package io.github.mgdx.rouelibre.core.geo

/**
 * A position as a provider reported it: where, how well, and when.
 *
 * The application listens to every provider the device has at once (SPEC §10),
 * and they do not agree: the satellites answer in a few seconds to within ten
 * metres, the network answers in one to within several hundred. A fix
 * therefore carries what is needed to arbitrate between two of them, and never
 * travels as bare coordinates.
 *
 * @property coordinates where the provider believes the device is.
 * @property accuracyMetres the radius the provider gives itself, when it gives
 *   one at all.
 * @property takenAtMillis when the fix was taken, on a clock that only goes
 *   forward — the device's uptime, never the wall clock, which a time-zone
 *   change or a clock correction can move backwards under our feet.
 * @property bearingDegrees which way the device is moving, in degrees
 *   clockwise from north, when the provider measured it. The satellites
 *   deduce it from the movement itself, so it exists only in motion: standing
 *   still there is none, and `null` says so — a direction nobody measured is
 *   not one to draw, the rule the uncertainty circle already follows.
 * @property approximate whether the fix reached the application under the
 *   "approximate" location permission alone. The system then hands out a
 *   position it refreshes [no more than every ten minutes][APPROXIMATE_REFRESH_MILLIS],
 *   so the fix's age is no news about the device: it is the system's
 *   schedule. Every age rule below reads such a fix from the moment it was
 *   due to be replaced rather than from the moment it was taken — see
 *   [isNoOlderAt].
 */
public data class PositionFix(
    public val coordinates: Coordinates,
    public val accuracyMetres: Double?,
    public val takenAtMillis: Long,
    public val bearingDegrees: Double? = null,
    public val approximate: Boolean = false,
)

/**
 * True when this fix deserves to replace [shown].
 *
 * **The most recent fix is not the best one.** Without this arbitration the
 * displayed point freezes where it does not belong: the network provider
 * answers every couple of seconds with the same position, deduced from the
 * wifi networks in sight, a few hundred metres wide and unchanged from one
 * street to the next — and it lands on top of the satellite fix that was
 * actually following the walker.
 */
public fun PositionFix.improvesOn(shown: PositionFix?): Boolean {
    if (shown == null) return true

    val gain = takenAtMillis - shown.takenAtMillis
    // Not newer than what is displayed: it says nothing about where we are.
    if (gain <= 0) return false
    // Past this, the displayed point has had time to become false — a walker
    // covers some forty metres in half a minute. A coarse fix then beats a
    // precise one that has aged, and this is what unfreezes the point when the
    // satellites go silent under a roof.
    if (gain >= SUPERSEDING_AGE_MILLIS) return true

    val shownAccuracy = shown.accuracyMetres ?: return true
    val accuracy = accuracyMetres ?: return true
    // A fix that follows a movement is never accurate to the very same metre
    // as the one before it: demanding an improvement would pin the point to
    // the best fix of the session. Only a collapse in accuracy is turned down
    // — the kilometre-wide answer landing on top of a ten-metre one.
    return accuracy <= shownAccuracy * TOLERATED_WORSENING + TOLERATED_WORSENING_METRES
}

/**
 * Where the point stands, [fraction] of the way from this fix to [target].
 *
 * What the marker glides along between two fixes: fixes arrive a couple of
 * seconds and a few metres apart, and a point redrawn at each arrival
 * teleports from one to the next instead of walking. The screens draw the
 * intermediate steps this computes, so the point moves the way the person
 * carrying it does.
 *
 * Straight lines in degrees: over the tens of metres separating two fixes
 * they are indistinguishable from the geodesic. The one place they are not —
 * two fixes astride the antimeridian — no served city straddles, and the
 * glide would merely take the long way round for a second.
 *
 * The width of the doubt travels too, so the uncertainty circle shrinks or
 * grows with the point instead of jumping after it, and so does the bearing,
 * turning by the shorter way round — from 350° to 10° through north, never
 * the long way through south; a fix that announces no accuracy or no bearing
 * hands that question to the other one. The timestamp is [target]'s, and so
 * is whether it is [approximate][PositionFix.approximate]: an intermediate
 * step is a way of drawing that fix, not a third measurement.
 */
public fun PositionFix.interpolatedTowards(target: PositionFix, fraction: Double): PositionFix {
    val walked = fraction.coerceIn(0.0, 1.0)
    return PositionFix(
        coordinates = Coordinates(
            latitude = coordinates.latitude +
                (target.coordinates.latitude - coordinates.latitude) * walked,
            longitude = coordinates.longitude +
                (target.coordinates.longitude - coordinates.longitude) * walked,
        ),
        accuracyMetres = accuracyMetres?.let { from ->
            target.accuracyMetres?.let { to -> from + (to - from) * walked }
        } ?: target.accuracyMetres,
        takenAtMillis = target.takenAtMillis,
        bearingDegrees = bearingDegrees?.let { from ->
            target.bearingDegrees?.let { to -> interpolatedBearing(from, to, walked) }
        } ?: target.bearingDegrees,
        approximate = target.approximate,
    )
}

/**
 * The bearing [fraction] of the way from [from] to [to], by the shorter arc.
 *
 * Degrees live on a circle: averaging 350° and 10° as plain numbers points
 * south, the exact opposite of the two headings averaged. The turn is
 * therefore measured as a signed angle within a half-turn either way, and
 * the result folded back onto [0°, 360°).
 */
private fun interpolatedBearing(from: Double, to: Double, fraction: Double): Double {
    val turn = (to - from + HALF_TURN_DEGREES).mod(FULL_TURN_DEGREES) - HALF_TURN_DEGREES
    return (from + turn * fraction).mod(FULL_TURN_DEGREES)
}

/**
 * True when the fix no longer says "you are here", only "you were here".
 *
 * A minute without a fresh fix: at a walking pace the device is some eighty
 * metres away by then, often a street over, and a disc still drawn full
 * asserts a position nobody is measuring any more. Past this age the marker
 * turns grey rather than vanish — where the device was last seen is still
 * worth showing, it is the certainty that has expired (SPEC §7.1). Twice the
 * age at which [improvesOn] lets any fresh fix take over: that one arbitrates
 * between two measurements, this one admits there is no second measurement to
 * arbitrate with.
 *
 * An [approximate][PositionFix.approximate] fix starts its minute when the
 * system was due to refresh it, not when it was taken: under that permission
 * nothing fresher comes for ten minutes, and a point grey for nine of every
 * ten — without its circle — said "nobody is measuring" while the system was
 * measuring exactly as often as it lets the application know (SPEC §7.1).
 *
 * @param nowMillis the present instant, on the same forward-only clock the
 *   fix was stamped with.
 */
public fun PositionFix.isStaleAt(nowMillis: Long): Boolean = nowMillis >= staleAtMillis

/** The instant this fix starts being stale, on the fix's own clock. */
public val PositionFix.staleAtMillis: Long
    get() = agesFromMillis + STALE_AGE_MILLIS

/**
 * True when this fix still answers "where am I now?" at [nowMillis].
 *
 * What a press of "locate me" may be given (SPEC §7.1), whether the fix comes
 * from a provider's cache or from a listener: the system hands a new listener
 * the last position it holds, a minute old as readily as a second, and that
 * replay must not pass for the fix the press asked for.
 *
 * Ten seconds: two presses of the button in a row spare the radios a second
 * fix, and nobody has gone anywhere in between. The shortest of the ages the
 * position works with — a third of the [improvesOn] arbitration, a sixth of
 * the [isStaleAt] greying, a twelfth of the two minutes a position already
 * known keeps serving as a fallback — since it is the only one that claims to
 * describe the present rather than the recent past.
 *
 * A fix stamped after [nowMillis] is current: the clock it is read on only
 * goes forward, so such a stamp can only come from a provider converting a
 * wall-clock time the system has since moved back, and it has just been
 * delivered — it says nothing old. An approximate fix is aged from when the
 * system was due to refresh it, for the reason [isNoOlderAt] gives.
 *
 * @param nowMillis the present instant, on the same forward-only clock the
 *   fix was stamped with.
 */
public fun PositionFix.isCurrentAt(nowMillis: Long): Boolean =
    isNoOlderAt(nowMillis, CURRENT_AGE_MILLIS)

/**
 * True when this fix was taken no more than [maximumAgeMillis] before
 * [nowMillis]: the one age rule every reading of the position applies, with
 * the age each of them allows.
 *
 * A fix stamped after [nowMillis] passes, for the reason [isCurrentAt] gives.
 *
 * **An [approximate][PositionFix.approximate] fix is aged from the moment the
 * system was due to replace it**, [APPROXIMATE_REFRESH_MILLIS] after it was
 * taken. Under that permission alone the system refreshes the position it
 * hands out no more than every ten minutes, and stamps it with the time of
 * that refresh: a fix of six minutes is then the freshest one there is, and
 * turning it down for its age — as "locate me", the fallback and the point
 * all did — left the user with no position at all where a coarse one was
 * perfectly well known (SPEC §7.1). Shifting the origin rather than writing
 * a second set of ages keeps every rule's own figure, and every rule keeps
 * its meaning: ten seconds past the refresh that was due, nothing newer is
 * coming soon enough to be worth waiting for, and so on. A precise fix is
 * aged from the moment it was taken, as it always was.
 *
 * @param nowMillis the present instant, on the same forward-only clock the
 *   fix was stamped with.
 */
public fun PositionFix.isNoOlderAt(nowMillis: Long, maximumAgeMillis: Long): Boolean =
    nowMillis - agesFromMillis <= maximumAgeMillis

/**
 * The instant from which this fix's age is counted: when it was taken, or —
 * for an approximate fix — when the system was due to refresh it. See
 * [isNoOlderAt].
 */
private val PositionFix.agesFromMillis: Long
    get() = if (approximate) takenAtMillis + APPROXIMATE_REFRESH_MILLIS else takenAtMillis

/**
 * True when the fix is accurate enough to stop waiting for a better one.
 *
 * Twenty-five metres: the width of a boulevard with its pavements. Below that,
 * the point lands on the right side of the street, which is all "locate me"
 * has to answer (SPEC §7.1); above it, a few more seconds of listening are
 * worth more to the user than an immediate answer.
 */
public val PositionFix.isPreciseEnough: Boolean
    get() = accuracyMetres?.let { it <= PRECISE_ENOUGH_METRES } == true

/**
 * True when waiting for another fix can bring nothing better than this one.
 *
 * A fix to within the width of a boulevard ([isPreciseEnough]) needs no
 * refining. Neither does an [approximate][PositionFix.approximate] one, wide
 * as it is: under that permission alone the system hands out no new position
 * for ten minutes, so the seconds "locate me" would spend waiting for a
 * sharper fix are spent for nothing, the button breathing while nothing can
 * come (SPEC §7.1).
 */
public val PositionFix.endsTheWait: Boolean
    get() = isPreciseEnough || approximate

/** How old a fix may be and still answer "where am I now?". */
public const val CURRENT_AGE_MILLIS: Long = 10_000L

/**
 * How old a fix may be and still say where the device is, though not where it
 * is now: what frames a map as it opens, what "locate me" falls back on, and
 * what following accepts from the system's replay. Past this, a position no
 * longer says where we are — a walker is a hundred and fifty metres further
 * on, a cyclist six hundred.
 */
public const val RECENT_AGE_MILLIS: Long = 120_000L

/**
 * How often at most the system refreshes the position it hands out under the
 * "approximate" permission alone: ten minutes. Android stretches every
 * request such an application makes to that interval — `dumpsys location`
 * read `(COARSE) Request[@+10m0s0ms LOW_POWER …]` for a request of two
 * seconds, on a Fairphone 3 under Android 15 on 1 December 2026. It is the
 * system's figure, not one chosen here.
 */
public const val APPROXIMATE_REFRESH_MILLIS: Long = 600_000L

/** How old the displayed point has to be for any fresh fix to replace it. */
private const val SUPERSEDING_AGE_MILLIS = 30_000L

/** How long a fix keeps passing for "you are here" when nothing follows it. */
private const val STALE_AGE_MILLIS = 60_000L

/** A full turn of the compass, in degrees. */
private const val FULL_TURN_DEGREES = 360.0

/** And half of one: the furthest a shortest turn can be. */
private const val HALF_TURN_DEGREES = 180.0

/** How much worse than the displayed fix a newer one may be, as a factor. */
private const val TOLERATED_WORSENING = 1.5

/** And by how many metres on top, so that precise fixes keep succeeding. */
private const val TOLERATED_WORSENING_METRES = 10.0

/** The accuracy past which waiting longer no longer serves the user. */
private const val PRECISE_ENOUGH_METRES = 25.0
